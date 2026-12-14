<script setup lang="ts">
import { ref, shallowRef, watch } from "vue";
import { useRequestLiveness } from "@/composables/useRequestLiveness";
import {
  listAssetRelatedRecords, listAssetTimeline, type AssetRecordKind, type AssetRelatedSection, type Page,
} from "@/features/asset/api";
import { inventoryTaskStatusLabels } from "@/features/inventory/api";
import { loanLabels } from "@/features/loan/api";
import { lossStates } from "@/features/loss/api";
import { repairStates } from "@/features/repair/api";
import { requisitionLabels } from "@/features/requisition/api";
import { scrapStates } from "@/features/scrap/api";
import { transferLabels } from "@/features/transfer/api";

interface DisplayRow {
  key: string;
  occurredAt: string;
  title: string;
  detail: string;
  path?: string;
}

const recordViews: Record<AssetRecordKind, { title: string; path: string; statuses: Record<string, string> }> = {
  REQUISITION: { title: "领用或借用申请", path: "/requisitions", statuses: requisitionLabels },
  LOAN: { title: "借用记录", path: "/loans", statuses: loanLabels },
  ASSET_RETURN: { title: "退库或归还", path: "/asset-returns", statuses: loanLabels },
  TRANSFER: { title: "调拨", path: "/transfers", statuses: transferLabels },
  INVENTORY_TASK: { title: "盘点任务", path: "/inventory-tasks", statuses: inventoryTaskStatusLabels },
  REPAIR: { title: "报修与返厂", path: "/repairs", statuses: repairStates },
  LOSS: { title: "报失与找回", path: "/loss-reports", statuses: lossStates },
  SCRAP: { title: "报废与处置", path: "/scrap-requests", statuses: scrapStates },
};

const props = defineProps<{ assetId: string; section?: AssetRelatedSection }>();
const history = ref<Page<DisplayRow> | null>(null);
const loading = shallowRef(false);
const error = shallowRef("");
const liveness = useRequestLiveness(() => [props.assetId, props.section]);
const eventLabels: Record<string, string> = {
  ASSET_DRAFT_CREATED: "创建资产草稿",
  ASSET_DRAFT_CANCELLED: "取消草稿",
  ASSET_INITIAL_IMPORTED: "期初承接",
  BORROW_RECEIVED: "借用接收",
  RETURN_ACCEPTED: "归还验收",
  SCRAP_EXECUTED: "完成报废",
};
const dateFormat = new Intl.DateTimeFormat("zh-CN", { dateStyle: "short", timeStyle: "medium" });

async function load(page: number): Promise<void> {
  const turn = liveness.begin();
  error.value = "";
  loading.value = true;
  try {
    const result = await readRows(page);
    if (liveness.isCurrent(turn)) history.value = result;
  } catch {
    if (liveness.isCurrent(turn)) error.value = "资产记录加载失败，请重试。";
  } finally {
    if (liveness.isCurrent(turn)) loading.value = false;
  }
}

async function readRows(page: number): Promise<Page<DisplayRow>> {
  if (props.section) {
    const result = await listAssetRelatedRecords(props.assetId, props.section, page);
    return { ...result, items: result.items.map(record => {
      const definition = recordViews[record.kind];
      return {
        key: `${record.kind}:${record.id}`, occurredAt: record.occurredAt,
        title: `${definition.title} #${record.id}`,
        detail: definition.statuses[record.status] ?? record.status,
        path: /^[1-9][0-9]{0,18}$/.test(record.id) ? `${definition.path}/${record.id}` : undefined,
      };
    }) };
  }
  const result = await listAssetTimeline(props.assetId, page);
  return { ...result, items: result.items.map(event => ({
    key: event.id, occurredAt: event.occurredAt,
    title: eventLabels[event.eventType] ?? event.eventType, detail: event.summary || "—",
  })) };
}

watch(() => [props.assetId, props.section], () => {
  history.value = null;
  void load(1);
}, { immediate: true });
</script>

<template>
  <div class="fams-stack" :aria-busy="loading">
    <p v-if="error" role="alert">{{ error }}</p>
    <button v-if="error" class="fams-button" data-kind="secondary" type="button" :disabled="loading"
      @click="load(history?.page ?? 1)">重试</button>
    <p v-if="loading && !history" role="status">正在读取资产记录…</p>
    <p v-if="history && !history.items.length">暂无该资产的可见记录。</p>
    <div v-if="history?.items.length" class="fams-table-scroll">
      <table class="fams-table">
        <thead><tr><th scope="col">时间</th>
          <th scope="col">{{ section ? "业务单据" : "操作" }}</th>
          <th scope="col">{{ section ? "状态" : "摘要" }}</th>
        </tr></thead>
        <tbody>
          <tr v-for="row in history.items" :key="row.key">
            <td><time :datetime="row.occurredAt">{{ dateFormat.format(new Date(row.occurredAt)) }}</time></td>
            <td><router-link v-if="row.path" :to="row.path">{{ row.title }}</router-link><span v-else>{{ row.title }}</span></td>
            <td>{{ row.detail }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <div v-if="history && history.total > history.pageSize" class="fams-panel-actions">
      <button class="fams-button" data-kind="secondary" type="button" :disabled="loading || history.page <= 1"
        @click="load(history.page - 1)">上一页</button>
      <span>第 {{ history.page }} 页</span>
      <button class="fams-button" data-kind="secondary" type="button"
        :disabled="loading || history.page * history.pageSize >= history.total" @click="load(history.page + 1)">下一页</button>
    </div>
  </div>
</template>
