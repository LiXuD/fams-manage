<script setup lang="ts">
import { computed, shallowRef, watch } from "vue";
import type { RouteLocationRaw } from "vue-router";
import { useSessionStore } from "@/auth/sessionStore";
import { useRequestLiveness } from "@/composables/useRequestLiveness";
import { reportRequest } from "@/features/report/api";

const queues = [
  { value: "PENDING", label: "待确认" },
  { value: "PROCESSING", label: "处理中" },
  { value: "HISTORY", label: "历史" },
] as const;
type Queue = typeof queues[number]["value"];
const labels = {
  INBOUND: "入库", REQUISITION: "领用与借用", TRANSFER: "调拨", LOAN_EXTENSION: "借用延期",
  REQUISITION_EXTENSION: "申请延期", ASSET_RETURN: "归还与退库", REPAIR: "报修",
  REPAIR_FACTORY_SCOPE: "返厂维修范围", LOST_REPORT: "报失", LOSS_RECOVERY: "遗失后找回", SCRAP: "报废",
  SCRAP_CORRECTION: "报废纠正", SCRAP_REVERSAL: "报废冲正", SCRAP_RECOVERY: "报废后找回",
  PROXY_CONFIRMATION: "异常代确认", REQUISITION_TARGET_CHANGE: "领用与借用目标变更",
  TRANSFER_TARGET_CHANGE: "调拨目标变更", REPAIR_TARGET_CHANGE: "维修返还目标变更",
};
type BusinessType = keyof typeof labels;
interface Approval {
  businessType: BusinessType;
  businessId: string;
  parentId: string | null;
  reference: string;
  status: string;
  changedAt: string;
}
interface ApprovalPage { page: number; more: boolean; items: Approval[] }

const states: Record<string, string> = {
  PENDING_ADMIN_DECISION: "待资管决定", PENDING_APPROVAL: "待批准", PENDING: "待决定", SUBMITTED: "已提交待确认",
  APPROVED: "已批准", REJECTED: "已驳回", WITHDRAWN: "已撤回", CANCELLED: "已取消",
  WAITING_WAREHOUSE_CLAIM: "待库管领取", WAREHOUSE_PROCESSING: "库管处理中", PROCESSING: "处理中",
  WAITING_HANDOVER: "待交接", VERIFYING: "核实中", SEARCHING: "查找中", CONFIRMED_LOST: "已确认遗失",
  RECOVERED: "已找回", RESTORE_REQUIRED: "待恢复责任", COMPLETED: "已完成", PARTIALLY_COMPLETED: "部分完成",
  EXECUTED: "已执行", UNFULFILLABLE: "无法满足", TRANSFERRED: "已转后续业务", CORRECTED: "已纠正",
};

const session = useSessionStore();
const identity = computed(() => JSON.stringify([session.user?.id, session.permissions?.authorizationVersion]));
const liveness = useRequestLiveness(() => [identity.value]);
const opened = shallowRef(false);
const busy = shallowRef(false);
const error = shallowRef("");
const queue = shallowRef<Queue>("PENDING");
const businessType = shallowRef<BusinessType | "">("");
const currentPage = shallowRef(1);
const result = shallowRef<ApprovalPage>();
const rows = computed(() => (result.value?.items ?? []).map(row => ({
  ...row, key: `${row.businessType}-${row.businessId}`,
  label: labels[row.businessType] ?? row.businessType,
  statusText: states[row.status] ?? row.status,
  changedText: new Date(row.changedAt).toLocaleString(),
  route: destination(row),
})));

function destination(row: Approval): RouteLocationRaw | undefined {
  const id = row.businessId;
  const parent = row.parentId;
  switch (row.businessType) {
    case "INBOUND": return { name: "inbound-detail", params: { id }, query: { approvalView: "true" } };
    case "REQUISITION": return { name: "requisition-detail", params: { id } };
    case "TRANSFER": return { name: "transfer-detail", params: { id } };
    case "ASSET_RETURN": return { name: "asset-return-detail", params: { id } };
    case "LOAN_EXTENSION": return parent ? { name: "loan-detail", params: { id: parent } } : undefined;
    case "REQUISITION_EXTENSION": return parent ? { name: "requisition-detail", params: { id: parent } } : undefined;
    case "REPAIR": return { name: "repair-detail", params: { id } };
    case "REPAIR_FACTORY_SCOPE":
    case "REPAIR_TARGET_CHANGE": return parent ? { name: "repair-detail", params: { id: parent } } : undefined;
    case "LOST_REPORT": return { name: "loss-reports", params: { id } };
    case "LOSS_RECOVERY": return parent ? { name: "loss-reports", params: { id: parent } } : undefined;
    case "SCRAP": return { name: "scrap-requests", params: { id } };
    case "SCRAP_CORRECTION":
    case "SCRAP_REVERSAL":
    case "SCRAP_RECOVERY": return parent ? { name: "scrap-requests", params: { id: parent } } : undefined;
    case "PROXY_CONFIRMATION": return { name: "proxy-confirmations", query: { id } };
    case "REQUISITION_TARGET_CHANGE": return { name: "requisition-target-changes", query: { approvalId: id, businessId: parent } };
    case "TRANSFER_TARGET_CHANGE": return { name: "transfer-target-changes", query: { approvalId: id, businessId: parent } };
  }
}

async function load(page = 1) {
  const ticket = liveness.begin();
  const params = new URLSearchParams({ queue: queue.value, page: String(page) });
  if (businessType.value) params.set("businessType", businessType.value);
  currentPage.value = page;
  result.value = undefined;
  error.value = "";
  busy.value = true;
  try {
    const response = await reportRequest<ApprovalPage>(`/workbench/approvals?${params}`);
    if (liveness.isCurrent(ticket)) result.value = response;
  } catch {
    if (liveness.isCurrent(ticket)) error.value = "审批池读取失败，请刷新或核对当前角色。";
  } finally {
    if (liveness.isCurrent(ticket)) busy.value = false;
  }
}

function toggle(event: Event) {
  opened.value = event.target instanceof HTMLDetailsElement && event.target.open;
  if (opened.value && !result.value && !busy.value) void load(currentPage.value);
}
watch([queue, businessType], () => { if (opened.value) void load(); });
watch(identity, () => {
  if (opened.value) void load();
}, { flush: "sync" });
</script>

<template>
  <details class="fams-panel fams-stack" @toggle="toggle">
    <summary class="fams-panel-title">共享审批池</summary>
    <div class="fams-inline" aria-label="审批队列">
      <button v-for="item in queues" :key="item.value" class="fams-button" data-kind="secondary" type="button"
        :aria-pressed="queue === item.value" @click="queue = item.value">{{ item.label }}</button>
      <label class="fams-field">
        <span class="fams-field-label">业务类型</span>
        <select class="fams-control" v-model="businessType">
          <option value="">全部类型</option>
          <option v-for="(label, value) in labels" :key="value" :value="value">{{ label }}</option>
        </select>
      </label>
      <button class="fams-button" data-kind="secondary" type="button" :disabled="busy" @click="load(currentPage)">刷新</button>
    </div>
    <p v-if="busy" role="status">正在读取审批池</p>
    <p v-if="error" class="fams-notice" data-state="error" role="alert">{{ error }}</p>
    <p v-if="result && !result.items.length">当前没有符合条件的审批记录。</p>
    <div v-if="rows.length" class="fams-table-scroll">
      <table class="fams-table">
        <thead><tr><th scope="col">类型</th><th scope="col">单号</th><th scope="col">状态</th>
          <th scope="col">最近变更</th><th scope="col">操作</th></tr></thead>
        <tbody><tr v-for="row in rows" :key="row.key">
          <td>{{ row.label }}</td><th scope="row">{{ row.reference }}</th><td>{{ row.statusText }}</td>
          <td><time :datetime="row.changedAt">{{ row.changedText }}</time></td>
          <td><router-link v-if="row.route" class="fams-button" data-kind="link" :to="row.route">查看原单</router-link></td>
        </tr></tbody>
      </table>
    </div>
    <div v-if="result" class="fams-pagination">
      <span>第 {{ result.page }} 页</span>
      <button class="fams-button" data-kind="secondary" type="button" :disabled="result.page <= 1"
        @click="load(result.page - 1)">上一页</button>
      <button class="fams-button" data-kind="secondary" type="button" :disabled="!result.more"
        @click="load(result.page + 1)">下一页</button>
    </div>
  </details>
</template>
