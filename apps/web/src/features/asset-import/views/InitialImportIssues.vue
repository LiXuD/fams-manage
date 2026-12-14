<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef, watch } from "vue";
import { useSessionStore } from "@/auth/sessionStore";
import { useRequestLiveness } from "@/composables/useRequestLiveness";
import InitialImportEvidencePanel from "./InitialImportEvidencePanel.vue";
import {
  downloadPreflightReport, listInitialImportIssues, saveInitialImportFollowUp,
  type InitialImportIssue, type InitialImportIssuePage,
} from "@/features/asset-import/api";

const props = defineProps<{ scope: "admin" | "mine"; initialOverdue?: boolean }>();
const session = useSessionStore();
const liveness = useRequestLiveness(() => [session.user?.id, session.permissions?.authorizationVersion]);
const filters = reactive({
  batchId: "", sheetRow: "", missingColumn: "", operatorId: "",
  firstSeenFrom: "", firstSeenBefore: "", minimumAgeDays: "", overdue: props.initialOverdue ?? false,
});
const applied = shallowRef(new URLSearchParams());
const result = shallowRef<InitialImportIssuePage>();
const selected = shallowRef<InitialImportIssue>();
const evidenceIssue = shallowRef<InitialImportIssue>();
const reason = ref("");
const nextDate = ref("");
const error = ref("");
const busy = ref(false);
const page = computed(() => result.value?.page ?? 1);
const canAdvance = computed(() => Boolean(result.value && page.value * result.value.pageSize < result.value.total));

function apply(): Promise<void> {
  const query = new URLSearchParams();
  for (const key of ["batchId", "sheetRow", "missingColumn", "operatorId", "minimumAgeDays"] as const) {
    const value = String(filters[key]).trim();
    if (value) query.set(key, value);
  }
  for (const key of ["firstSeenFrom", "firstSeenBefore"] as const) {
    if (filters[key]) query.set(key, new Date(filters[key]).toISOString());
  }
  if (filters.overdue) query.set("overdue", "true");
  applied.value = query;
  return load(1);
}

async function load(targetPage: number): Promise<void> {
  const turn = liveness.begin();
  const query = new URLSearchParams(applied.value);
  query.set("page", String(targetPage));
  selected.value = undefined;
  evidenceIssue.value = undefined;
  busy.value = true;
  error.value = "";
  try {
    const next = await listInitialImportIssues(props.scope, query);
    if (liveness.isCurrent(turn)) result.value = next;
  } catch (cause) {
    if (liveness.isCurrent(turn)) {
      error.value = cause instanceof Error ? cause.message : "待核验清单加载失败。";
      result.value = undefined;
    }
  } finally {
    if (liveness.isCurrent(turn)) busy.value = false;
  }
}

function edit(issue: InitialImportIssue): void {
  selected.value = issue;
  reason.value = issue.reason ?? "";
  nextDate.value = issue.nextDate ?? "";
}

async function followUp(): Promise<void> {
  const issue = selected.value;
  if (!issue || busy.value) return;
  const turn = liveness.begin();
  busy.value = true;
  error.value = "";
  try {
    await saveInitialImportFollowUp(issue, reason.value.trim(), nextDate.value);
    if (liveness.isCurrent(turn)) await load(page.value);
  } catch (cause) {
    if (liveness.isCurrent(turn)) {
      error.value = cause instanceof Error ? cause.message : "核实记录保存失败。";
    }
  } finally {
    if (liveness.isCurrent(turn)) busy.value = false;
  }
}

async function download(issue: InitialImportIssue): Promise<void> {
  try {
    await downloadPreflightReport(issue.batchId);
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : "错误清单下载失败。";
  }
}

function time(value: string | null): string {
  return value ? new Date(value).toLocaleString("zh-CN", { hour12: false }) : "—";
}

watch(() => props.initialOverdue, (overdue) => { filters.overdue = overdue ?? false; void apply(); });
watch(() => [session.user?.id, session.permissions?.authorizationVersion], () => {
  result.value = undefined;
  void apply();
});
onMounted(apply);
</script>

<template>
  <section id="initial-import-issues" class="fams-panel fams-stack" aria-labelledby="initial-import-issues-title">
    <div class="fams-panel-head">
      <h2 id="initial-import-issues-title" class="fams-panel-title">期初待核验缺项</h2>
    </div>
    <form class="fams-inline" @submit.prevent="apply">
      <label>批次 <input v-model="filters.batchId" class="fams-input" maxlength="36"></label>
      <label>原始行号 <input v-model="filters.sheetRow" class="fams-input" type="number" min="2" max="20001"></label>
      <label>缺失字段 <input v-model="filters.missingColumn" class="fams-input" maxlength="512"></label>
      <label v-if="scope === 'admin'">负责库管账号编号
        <input v-model="filters.operatorId" class="fams-input" inputmode="numeric" pattern="[0-9]+">
      </label>
      <label>首次发现起始 <input v-model="filters.firstSeenFrom" class="fams-input" type="datetime-local"></label>
      <label>首次发现截止（不含） <input v-model="filters.firstSeenBefore" class="fams-input" type="datetime-local"></label>
      <label>至少待核验天数
        <input v-model="filters.minimumAgeDays" class="fams-input" type="number" min="0" max="365000">
      </label>
      <label><input v-model="filters.overdue" type="checkbox"> 仅看已到期</label>
      <button class="fams-button" type="submit" :disabled="busy">查询</button>
    </form>
    <p v-if="error" class="fams-notice" data-state="error" role="alert">{{ error }}</p>
    <p v-if="busy" role="status">正在处理…</p>
    <div v-if="result" class="fams-table-scroll">
      <table class="fams-table">
        <thead><tr>
          <th scope="col">批次 / 原始行</th><th scope="col">负责库管</th><th scope="col">预检问题</th>
          <th scope="col">首次发现 / 账龄</th><th scope="col">跟进截止</th><th scope="col">操作</th>
        </tr></thead>
        <tbody>
          <tr v-for="issue in result.items" :key="issue.id">
            <th scope="row">{{ issue.batchId }} / {{ issue.sheetRow }}</th>
            <td>{{ issue.operatorName }}（{{ issue.operatorId }}）</td>
            <td>
              <div v-for="(problem, index) in issue.problems" :key="index">
                {{ problem.column }} · {{ problem.reason === "REQUIRED" ? "缺失" : problem.reason }}
              </div>
            </td>
            <td>{{ time(issue.firstSeenAt) }} / {{ issue.ageDays }} 天</td>
            <td>
              {{ issue.overdue ? "已到期 · " : "" }}{{ issue.nextDate ?? time(issue.dueAt) }}
              <div v-if="issue.reason">核实原因：{{ issue.reason }}</div>
            </td>
            <td>
              <button v-if="scope === 'admin'" class="fams-button" data-kind="secondary" type="button"
                :disabled="busy" @click="edit(issue)">登记核实</button>
              <button v-else class="fams-button" data-kind="secondary" type="button"
                @click="download(issue)">下载错误清单</button>
              <button class="fams-button" data-kind="secondary" type="button"
                :disabled="busy" @click="evidenceIssue = issue">核对依据</button>
            </td>
          </tr>
          <tr v-if="!result.total"><td colspan="6">暂无符合条件的待核验缺项。</td></tr>
        </tbody>
      </table>
    </div>
    <div v-if="result" class="fams-pagination">
      <span>共 {{ result.total }} 条 · 第 {{ page }} 页</span>
      <div class="fams-pagination-actions">
        <button class="fams-button" data-kind="secondary" type="button" :disabled="busy || page === 1"
          @click="load(page - 1)">上一页</button>
        <button class="fams-button" data-kind="secondary" type="button" :disabled="busy || !canAdvance"
          @click="load(page + 1)">下一页</button>
      </div>
    </div>
    <InitialImportEvidencePanel v-if="evidenceIssue" :key="evidenceIssue.id"
      :issue="evidenceIssue" :mine="scope === 'mine'" @close="evidenceIssue = undefined" />
    <form v-if="selected" class="fams-stack" aria-label="登记下次核实" @submit.prevent="followUp">
      <h3>登记第 {{ selected.sheetRow }} 行核实安排</h3>
      <label>核实原因
        <textarea v-model="reason" class="fams-input" maxlength="1000" required></textarea>
      </label>
      <label>下次核实日 <input v-model="nextDate" class="fams-input" type="date" required></label>
      <div class="fams-inline">
        <button class="fams-button" type="submit" :disabled="busy || !reason.trim()">保存核实安排</button>
        <button class="fams-button" data-kind="secondary" type="button" :disabled="busy"
          @click="selected = undefined">取消</button>
      </div>
    </form>
  </section>
</template>
