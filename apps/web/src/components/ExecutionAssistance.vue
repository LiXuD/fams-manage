<script setup lang="ts">
import { shallowRef, watch } from "vue";
import { useSessionStore } from "@/auth/sessionStore";
import { ReportApiError, requestExecutionAssistance } from "@/features/report/api";

const props = defineProps<{ businessType: string; businessId: string; processor: string }>();
const session = useSessionStore();
const state = shallowRef<"ready" | "pending" | "sent" | "stale" | "failed">("ready");
let generation = 0;
watch(() => [props.businessType, props.businessId, props.processor, session.user?.id], () => {
  generation++;
  state.value = "ready";
});
async function assist() {
  if (state.value !== "ready" && state.value !== "failed") return;
  const turn = generation;
  state.value = "pending";
  try {
    await requestExecutionAssistance(props.businessType, props.businessId, props.processor);
    if (generation === turn) state.value = "sent";
  } catch (error) {
    if (generation === turn) state.value = error instanceof ReportApiError && error.status === 409 ? "stale" : "failed";
  }
}
</script>

<template>
  <div v-if="session.user?.roles.includes('WAREHOUSE_OPERATOR')" class="fams-field-row">
    <span v-if="session.user.id === processor">由我处理</span>
    <template v-else>
      <span>其他库管正在处理，执行明细只读。</span>
      <button class="fams-button" type="button" data-kind="secondary" :disabled="state !== 'ready' && state !== 'failed'"
        @click="assist">请求管理员协助</button>
      <span v-if="state === 'sent'" role="status">已通知资产管理员。</span>
      <span v-if="state === 'stale'" role="alert">处理状态已变化，求助未保存。请刷新详情。</span>
      <span v-if="state === 'failed'" role="alert">未能确认求助结果，请重试。</span>
    </template>
  </div>
</template>
