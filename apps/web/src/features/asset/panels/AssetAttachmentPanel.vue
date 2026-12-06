<script setup lang="ts">
import { onMounted, ref, shallowRef } from "vue";
import { downloadAttachment, scanStatusLabels, type Attachment } from "@/api/attachment";
import { useRequestLiveness } from "@/composables/useRequestLiveness";
import { AssetApiError, listAssetAttachments, uploadAssetAttachment } from "@/features/asset/api";

const props = defineProps<{ assetId: string; version: number; canUpload: boolean; disabled: boolean }>();
const emit = defineEmits<{ updated: [version: number] }>();
const rows = ref<Attachment[]>([]);
const pending = shallowRef<{ file: File; version: number; key: string } | null>(null);
const busy = shallowRef(false);
const available = shallowRef(false);
const error = shallowRef("");
const fileInput = ref<HTMLInputElement | null>(null);
const liveness = useRequestLiveness(() => [props.assetId]);

async function load(turn = liveness.begin()): Promise<void> {
  try {
    const result = await listAssetAttachments(props.assetId);
    if (!liveness.isCurrent(turn)) return;
    rows.value = result.items;
    available.value = true;
  } catch (cause) {
    if (liveness.isCurrent(turn)) {
      error.value = cause instanceof AssetApiError && cause.status === 404
        ? "当前无法读取资产附件。"
        : "资产附件加载失败，请重试。";
    }
  }
}

function choose(event: Event): void {
  const file = (event.target as HTMLInputElement).files?.[0];
  pending.value = file ? { file, version: props.version, key: crypto.randomUUID() } : null;
  error.value = "";
}

async function upload(): Promise<void> {
  const request = pending.value;
  if (!request || busy.value || props.disabled || !props.canUpload) return;
  const turn = liveness.begin();
  busy.value = true;
  error.value = "";
  try {
    const result = await uploadAssetAttachment(props.assetId, request.version, request.file, request.key);
    if (!liveness.isCurrent(turn)) return;
    emit("updated", result.assetVersion);
    pending.value = null;
    if (fileInput.value) fileInput.value.value = "";
    await load(turn);
  } catch (cause) {
    if (liveness.isCurrent(turn)) {
      error.value = cause instanceof AssetApiError && cause.code === "ASSET_VERSION_CONFLICT"
        ? "资产已更新，请刷新详情后重新选择文件。"
        : "附件未上传，请重试或重新选择文件。";
    }
  } finally {
    if (liveness.isCurrent(turn)) busy.value = false;
  }
}

async function download(row: Attachment): Promise<void> {
  const turn = liveness.begin();
  busy.value = true;
  error.value = "";
  try {
    await downloadAttachment(row, () => liveness.isCurrent(turn));
  } catch (cause) {
    if (liveness.isCurrent(turn)) error.value = cause instanceof Error ? cause.message : "附件下载失败。";
  } finally {
    if (liveness.isCurrent(turn)) busy.value = false;
  }
}

onMounted(() => { void load(); });
</script>

<template>
  <section class="fams-stack" aria-labelledby="asset-attachments-heading">
    <h3 id="asset-attachments-heading">资产附件</h3>
    <p v-if="error" role="status">{{ error }}</p>
    <button v-if="error && !available" class="fams-button" data-kind="secondary" type="button"
      @click="error = ''; load()">重新读取附件</button>
    <p v-if="available && !rows.length">暂无可见的资产附件。</p>
    <ul v-if="rows.length">
      <li v-for="row in rows" :key="row.objectId" class="fams-panel-actions">
        <span class="u-break">{{ row.filename }}</span>
        <span>{{ scanStatusLabels[row.scanStatus] }}</span>
        <button v-if="row.scanStatus === 'CLEAN'" class="fams-button" data-kind="secondary" type="button"
          :disabled="busy" :aria-label="`下载 ${row.filename}`" @click="download(row)">下载</button>
      </li>
    </ul>
    <form v-if="available && canUpload" class="fams-stack" @submit.prevent="upload">
      <label class="fams-field">
        <span class="fams-field-label">选择附件</span>
        <input ref="fileInput" class="fams-control" type="file" accept="image/jpeg,image/png,image/webp,application/pdf"
          :disabled="busy || disabled" @change="choose" />
      </label>
      <div class="fams-panel-actions">
        <button class="fams-button" type="submit" :disabled="!pending || busy || disabled">上传附件</button>
      </div>
    </form>
  </section>
</template>
