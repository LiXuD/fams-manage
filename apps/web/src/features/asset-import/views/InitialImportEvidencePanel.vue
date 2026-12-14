<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from "vue";
import { newIdempotencyKey } from "@/api/http";
import { useRequestLiveness } from "@/composables/useRequestLiveness";
import {
  appendInitialImportEvidence, listInitialImportEvidence, type InitialImportEvidence, type InitialImportIssue,
} from "@/features/asset-import/api";

const props = defineProps<{ issue: InitialImportIssue; mine: boolean }>();
defineEmits<{ close: [] }>();
const fields = computed(() => [...new Set(props.issue.problems.map(({ column }) => column))].filter(Boolean));
const fieldName = ref(fields.value[0] ?? "");
const detail = ref("");
const entries = shallowRef<InitialImportEvidence[]>([]);
const nextBeforeId = ref<string | null>(null);
const pending = shallowRef<{ fieldName: string; detail: string; key: string }>();
const busy = ref(false);
const error = ref("");
const liveness = useRequestLiveness();

async function load(beforeId?: string): Promise<void> {
  const turn = liveness.begin();
  busy.value = true;
  error.value = "";
  try {
    const history = await listInitialImportEvidence(props.issue.id, props.mine, beforeId);
    if (liveness.isCurrent(turn)) {
      entries.value = beforeId ? [...entries.value, ...history.items] : history.items;
      nextBeforeId.value = history.nextBeforeId;
    }
  } catch (cause) {
    if (liveness.isCurrent(turn)) error.value = cause instanceof Error ? cause.message : "核对依据读取失败。";
  } finally {
    if (liveness.isCurrent(turn)) busy.value = false;
  }
}

async function save(): Promise<void> {
  if (busy.value || !fieldName.value || !detail.value.trim()) return;
  const text = detail.value.trim();
  if (pending.value?.fieldName !== fieldName.value || pending.value.detail !== text) {
    pending.value = { fieldName: fieldName.value, detail: text, key: newIdempotencyKey() };
  }
  const { key, fieldName: field } = pending.value;
  const turn = liveness.begin();
  busy.value = true;
  error.value = "";
  try {
    await appendInitialImportEvidence(props.issue.id, { fieldName: field, detail: text }, key);
    if (liveness.isCurrent(turn)) {
      detail.value = "";
      pending.value = undefined;
      await load();
    }
  } catch (cause) {
    if (liveness.isCurrent(turn)) error.value = cause instanceof Error ? cause.message : "核对依据保存失败。";
  } finally {
    if (liveness.isCurrent(turn)) busy.value = false;
  }
}

onMounted(() => load());
</script>

<template>
  <section class="fams-stack" aria-label="缺项核对依据">
    <div class="fams-panel-head">
      <h3>第 {{ issue.sheetRow }} 行核对依据</h3>
      <button type="button" class="fams-button" data-kind="secondary" @click="$emit('close')">关闭核对依据</button>
    </div>
    <p v-if="error" class="fams-notice" data-state="error" role="alert">{{ error }}</p>
    <p v-if="busy" role="status">正在处理…</p>
    <dl v-for="entry in entries" :key="entry.id">
      <dt>{{ entry.fieldName }} · {{ new Date(entry.recordedAt).toLocaleString("zh-CN") }}</dt>
      <dd style="white-space: pre-wrap">{{ entry.detail }}</dd>
    </dl>
    <p v-if="!entries.length && !busy && !error">暂无核对依据。</p>
    <button v-if="nextBeforeId" type="button" class="fams-button" data-kind="secondary" :disabled="busy"
      @click="load(nextBeforeId)">更早的核对依据</button>
    <form v-if="mine && fields.length" class="fams-stack" @submit.prevent="save">
      <label>核对字段
        <select v-model="fieldName" class="fams-input" :disabled="busy">
          <option v-for="field in fields" :key="field" :value="field">{{ field }}</option>
        </select>
      </label>
      <label>现场核对结果和依据
        <textarea v-model="detail" class="fams-input" maxlength="2000" required :disabled="busy"></textarea>
      </label>
      <button class="fams-button" type="submit" :disabled="busy || !detail.trim()">保存核对依据</button>
    </form>
  </section>
</template>
