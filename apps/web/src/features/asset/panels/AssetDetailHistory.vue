<script setup lang="ts">
import { ref, shallowRef, watch } from "vue";
import { useRequestLiveness } from "@/composables/useRequestLiveness";
import { listAssetTimeline, type AssetTimelineEntry, type Page } from "@/features/asset/api";

const props = defineProps<{ assetId: string }>();
const history = ref<Page<AssetTimelineEntry> | null>(null);
const loading = shallowRef(false);
const error = shallowRef("");
const liveness = useRequestLiveness(() => [props.assetId]);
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
    const result = await listAssetTimeline(props.assetId, page);
    if (liveness.isCurrent(turn)) history.value = result;
  } catch {
    if (liveness.isCurrent(turn)) error.value = "资产操作日志加载失败，请重试。";
  } finally {
    if (liveness.isCurrent(turn)) loading.value = false;
  }
}

watch(() => props.assetId, () => {
  history.value = null;
  void load(1);
}, { immediate: true });
</script>

<template>
  <div class="fams-stack" :aria-busy="loading">
    <p v-if="error" role="alert">{{ error }}</p>
    <button v-if="error" class="fams-button" data-kind="secondary" type="button" :disabled="loading"
      @click="load(history?.page ?? 1)">重试日志</button>
    <p v-if="loading && !history" role="status">正在读取资产操作日志…</p>
    <p v-if="history && !history.items.length">暂无该资产的操作记录。</p>
    <div v-if="history?.items.length" class="fams-table-scroll">
      <table class="fams-table">
        <thead><tr><th scope="col">时间</th><th scope="col">操作</th><th scope="col">摘要</th></tr></thead>
        <tbody>
          <tr v-for="event in history.items" :key="event.id">
            <td><time :datetime="event.occurredAt">{{ dateFormat.format(new Date(event.occurredAt)) }}</time></td>
            <td>{{ eventLabels[event.eventType] ?? event.eventType }}</td>
            <td>{{ event.summary || "—" }}</td>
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
