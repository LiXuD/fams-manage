<script setup lang="ts">
import { computed, shallowRef, watch } from "vue";
import type { RouteLocationRaw } from "vue-router";
import { useSessionStore } from "@/auth/sessionStore";
import { useRequestLiveness } from "@/composables/useRequestLiveness";
import { ReportApiError, reportRequest, requestExecutionAssistance } from "@/features/report/api";

const queues = [
  { value: "UNCLAIMED", label: "待领取" },
  { value: "MINE", label: "我处理中" },
  { value: "ALL", label: "全部已批准" },
] as const;
type Queue = typeof queues[number]["value"];

const businessTypes = {
  INBOUND: "入库", REQUISITION: "领用与借用", TRANSFER: "调拨", ASSET_RETURN: "归还与退库", REPAIR: "报修",
  LOST_REPORT: "报失", LOSS_RECOVERY: "遗失后找回", SCRAP: "报废", SCRAP_CORRECTION: "报废纠正",
  SCRAP_REVERSAL: "报废冲正", SCRAP_RECOVERY: "报废后找回", PROXY_CONFIRMATION: "异常代确认",
};
type BusinessType = keyof typeof businessTypes;
const stageLabels = { CLAIM: "待领取", EXECUTION: "实物执行中", HANDOVER: "待交出", RECEIPT: "待实物接收",
  HANDOVER_EXCEPTION: "交接异常待处理", RECOVERY: "待实物收回",
  FACTORY_DISPATCH: "待寄出返厂", FACTORY_RETURN: "待收回返厂原机",
  DISPOSITION: "待处置", CORRECTION: "待责任纠正", PROXY_RECEIPT: "待代确认执行", TERMINAL: "已结束" };
const actionLabels = { CLAIM: "查看待领取单", CONTINUE: "继续处理", VIEW: "只读查看" };

interface Execution {
  businessType: BusinessType;
  businessId: string;
  parentId: string | null;
  reference: string;
  status: string;
  stage: keyof typeof stageLabels;
  action: keyof typeof actionLabels;
  processorAccountId: string | null;
  processorName: string | null;
}
interface ExecutionPage { page: number; more: boolean; items: Execution[] }
interface ScrapCorrection {
  correctionId: string;
  scrapRequestId: string;
  assetCode: string;
  assetName: string;
  targetCode: string;
  targetName: string;
  status: "WAITING_WAREHOUSE_CLAIM" | "PROCESSING" | "COMPLETED";
  processorName: string | null;
  changedAt: string;
}
interface ProxyExecution {
  confirmationId: string;
  businessType: "REQUISITION" | "TRANSFER" | "REPAIR";
  businessId: string;
  itemId: string;
  assetCode: string;
  status: "APPROVED" | "EXECUTED";
  processorName: string | null;
  recordedReceiptAt: string;
  executedAt: string | null;
}
const restrictedDetails = {
  SCRAP_CORRECTION: { path: "scrap-corrections", title: "报废纠正" },
  PROXY_CONFIRMATION: { path: "proxy-confirmations", title: "异常代确认" },
} as const;
type RestrictedType = keyof typeof restrictedDetails;
function restrictedType(item: Execution): RestrictedType | undefined {
  if (item.action === "VIEW" && (item.businessType === "SCRAP_CORRECTION" || item.businessType === "PROXY_CONFIRMATION")) {
    return item.businessType;
  }
}
const correctionStates: Record<ScrapCorrection["status"], string> = {
  WAITING_WAREHOUSE_CLAIM: "待领取", PROCESSING: "待纠正入库", COMPLETED: "已完成",
};

const session = useSessionStore();
const identity = computed(() => JSON.stringify([session.user?.id, session.permissions?.authorizationVersion]));
const liveness = useRequestLiveness(() => [identity.value]);
const opened = shallowRef(false);
const busy = shallowRef(false);
const error = shallowRef("");
const queue = shallowRef<Queue>("UNCLAIMED");
const businessType = shallowRef<BusinessType | "">("");
const page = shallowRef(1);
const result = shallowRef<ExecutionPage>();
const assistance = shallowRef<{ key: string; pending: boolean; text: string; failed: boolean }>();
const readOnly = shallowRef<{ id: string; kind: RestrictedType; detail?: ScrapCorrection | ProxyExecution; error?: string }>();
const rows = computed(() => (result.value?.items ?? []).map(item => ({
  ...item, key: item.businessType + "-" + item.businessId, route: destination(item),
  restrictedType: restrictedType(item),
})));

async function toggleReadOnly(kind: RestrictedType, id: string) {
  if (readOnly.value?.id === id && readOnly.value.kind === kind && !readOnly.value.error) {
    readOnly.value = undefined;
    return;
  }
  const current = { id, kind };
  readOnly.value = current;
  const presentation = restrictedDetails[kind];
  try {
    const detail = await reportRequest<ScrapCorrection | ProxyExecution>(`/workbench/execution/${presentation.path}/${id}`);
    if (readOnly.value === current) readOnly.value = { ...current, detail };
  } catch {
    if (readOnly.value === current) readOnly.value = { ...current, error: `无法读取${presentation.title}，请刷新执行池后重试。` };
  }
}

async function askForAssistance(row: typeof rows.value[number]) {
  if (assistance.value?.pending || !row.processorAccountId) return;
  const current = { key: row.key, pending: true, text: "", failed: false };
  assistance.value = current;
  try {
    await requestExecutionAssistance(row.businessType, row.businessId, row.processorAccountId);
    if (assistance.value === current) {
      assistance.value = { ...current, pending: false, text: "已通知资产管理员。" };
    }
  } catch (failure) {
    if (assistance.value === current) {
      const text = failure instanceof ReportApiError && failure.status === 409
        ? "处理状态已变化，求助未保存。请刷新执行池。"
        : "未能确认求助结果，请重试。";
      assistance.value = { ...current, pending: false, text, failed: true };
    }
  }
}

const assistableStages: ReadonlySet<Execution["stage"]> = new Set([
  "EXECUTION", "HANDOVER", "RECEIPT", "HANDOVER_EXCEPTION", "RECOVERY", "FACTORY_DISPATCH", "FACTORY_RETURN",
  "DISPOSITION", "PROXY_RECEIPT",
]);

function destination(item: Execution): RouteLocationRaw | undefined {
  const id = item.businessId;
  const parent = item.parentId;
  switch (item.businessType) {
    case "INBOUND": return { name: "inbound-detail", params: { id } };
    case "REQUISITION": return { name: "requisition-detail", params: { id } };
    case "TRANSFER": return { name: "transfer-detail", params: { id } };
    case "ASSET_RETURN": return { name: "asset-return-detail", params: { id } };
    case "REPAIR": return { name: "repair-detail", params: { id } };
    case "LOST_REPORT": return { name: "loss-reports", params: { id } };
    case "LOSS_RECOVERY": return parent ? { name: "loss-reports", params: { id: parent } } : undefined;
    case "SCRAP": return { name: "scrap-requests", params: { id } };
    case "SCRAP_CORRECTION":
    case "SCRAP_REVERSAL":
    case "SCRAP_RECOVERY": return parent ? { name: "scrap-requests", params: { id: parent } } : undefined;
    case "PROXY_CONFIRMATION": return { name: "proxy-confirmations", query: { id } };
  }
}

async function load(next = 1) {
  const turn = liveness.begin();
  const query = new URLSearchParams({ queue: queue.value, page: String(next) });
  if (businessType.value) query.set("businessType", businessType.value);
  page.value = next;
  readOnly.value = undefined;
  result.value = undefined;
  error.value = "";
  busy.value = true;
  try {
    const response = await reportRequest<ExecutionPage>(`/workbench/execution?${query}`);
    if (liveness.isCurrent(turn)) result.value = response;
  } catch {
    if (liveness.isCurrent(turn)) error.value = "无法读取执行池，请检查当前库管权限后重试。";
  } finally {
    if (liveness.isCurrent(turn)) busy.value = false;
  }
}
function toggle(event: Event) {
  opened.value = event.target instanceof HTMLDetailsElement && event.target.open;
  if (opened.value && !result.value && !busy.value) void load(page.value);
}
watch([queue, businessType], () => { if (opened.value) void load(); });
watch(identity, () => {
  liveness.invalidate();
  assistance.value = undefined;
  readOnly.value = undefined;
  result.value = undefined;
  page.value = 1;
  busy.value = false;
  if (opened.value) void load();
}, { flush: "sync" });
</script>

<template>
  <details class="fams-panel fams-stack" @toggle="toggle">
    <summary class="fams-panel-title">库管执行池</summary>
    <div class="fams-inline" aria-label="执行队列">
      <button v-for="item in queues" :key="item.value" class="fams-button" data-kind="secondary" type="button"
        :aria-pressed="queue === item.value" @click="queue = item.value">{{ item.label }}</button>
      <label class="fams-field"><span class="fams-field-label">业务类型</span>
        <select class="fams-control" v-model="businessType">
          <option value="">全部类型</option>
          <option v-for="(label, value) in businessTypes" :key="value" :value="value">{{ label }}</option>
        </select>
      </label>
      <button class="fams-button" data-kind="secondary" type="button" :disabled="busy" @click="load(page)">刷新</button>
    </div>
    <p v-if="busy" role="status">正在读取执行池</p>
    <p v-if="error" class="fams-notice" data-state="error" role="alert">{{ error }}</p>
    <div v-if="result && !rows.length">
      <p>{{ businessType ? "该类型没有符合条件的执行单。" : "当前队列没有执行单。" }}</p>
      <button v-if="businessType" class="fams-button" data-kind="secondary" type="button"
        @click="businessType = ''">清除类型筛选</button>
    </div>
    <div v-if="rows.length" class="fams-table-scroll">
      <table class="fams-table">
        <thead><tr><th scope="col">类型</th><th scope="col">单号</th><th scope="col">实物阶段</th>
          <th scope="col">当前处理人</th><th scope="col">操作</th></tr></thead>
        <tbody><tr v-for="row in rows" :key="row.key">
          <td>{{ businessTypes[row.businessType] }}</td><th scope="row">{{ row.reference }}</th>
          <td>{{ stageLabels[row.stage] }}</td>
          <td>{{ row.stage === "TERMINAL" ? "—" : row.processorName ?? "—" }}</td>
          <td>
            <button v-if="row.restrictedType" class="fams-button" data-kind="secondary" type="button"
              aria-controls="workbench-readonly-execution"
              :aria-expanded="readOnly?.id === row.businessId && readOnly?.kind === row.restrictedType"
              @click="toggleReadOnly(row.restrictedType, row.businessId)">只读查看{{ restrictedDetails[row.restrictedType].title }}</button>
            <router-link v-else-if="row.route" class="fams-button" data-kind="link" :to="row.route">{{ actionLabels[row.action] }}</router-link>
            <button v-if="row.action === 'VIEW' && row.processorAccountId && assistableStages.has(row.stage)"
              class="fams-button" data-kind="secondary" type="button" :disabled="assistance?.pending"
              @click="askForAssistance(row)">请求管理员协助</button>
            <p v-if="assistance?.key === row.key && assistance.text" :role="assistance.failed ? 'alert' : 'status'">
              {{ assistance.text }}
            </p>
          </td>
        </tr></tbody>
      </table>
    </div>
    <section v-if="readOnly" id="workbench-readonly-execution" class="fams-panel fams-stack"
      aria-labelledby="workbench-readonly-execution-heading">
      <h3 id="workbench-readonly-execution-heading" class="fams-panel-title">{{ restrictedDetails[readOnly.kind].title }} {{ readOnly.id }}</h3>
      <p v-if="readOnly.error" role="alert">{{ readOnly.error }}</p>
      <template v-else-if="readOnly.detail && 'correctionId' in readOnly.detail">
        <dl>
          <dt>原报废单</dt><dd>{{ readOnly.detail.scrapRequestId }}</dd>
          <dt>资产</dt><dd>{{ readOnly.detail.assetCode }} · {{ readOnly.detail.assetName }}</dd>
          <dt>批准仓位</dt><dd>{{ readOnly.detail.targetCode }} · {{ readOnly.detail.targetName }}</dd>
          <dt>办理状态</dt><dd>{{ correctionStates[readOnly.detail.status] }}</dd>
          <dt>当前处理人</dt><dd>{{ readOnly.detail.processorName ?? "—" }}</dd>
          <dt>最近变更</dt><dd>{{ new Date(readOnly.detail.changedAt).toLocaleString() }}</dd>
        </dl>
      </template>
      <template v-else-if="readOnly.detail">
        <dl>
          <dt>关联业务</dt><dd>{{ businessTypes[readOnly.detail.businessType] }} {{ readOnly.detail.businessId }} · 明细 {{ readOnly.detail.itemId }}</dd>
          <dt>资产编码</dt><dd>{{ readOnly.detail.assetCode }}</dd>
          <dt>办理状态</dt><dd>{{ readOnly.detail.status === "APPROVED" ? "已批准，待代确认执行" : "已执行代确认" }}</dd>
          <dt>{{ readOnly.detail.status === "APPROVED" ? "当前处理人" : "执行人" }}</dt><dd>{{ readOnly.detail.processorName ?? "—" }}</dd>
          <dt>登记签收时间</dt><dd>{{ new Date(readOnly.detail.recordedReceiptAt).toLocaleString() }}</dd>
          <template v-if="readOnly.detail.executedAt">
            <dt>代确认执行时间</dt><dd>{{ new Date(readOnly.detail.executedAt).toLocaleString() }}</dd>
          </template>
        </dl>
      </template>
      <p v-else role="status">正在读取{{ restrictedDetails[readOnly.kind].title }}</p>
    </section>
    <div v-if="result" class="fams-pagination">
      <span>第 {{ result.page }} 页</span>
      <button class="fams-button" data-kind="secondary" type="button" :disabled="result.page <= 1"
        @click="load(result.page - 1)">上一页</button>
      <button class="fams-button" data-kind="secondary" type="button" :disabled="!result.more"
        @click="load(result.page + 1)">下一页</button>
    </div>
  </details>
</template>
