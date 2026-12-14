<script setup lang="ts">
import ExecutionAssistance from "@/components/ExecutionAssistance.vue";
import { computed, onMounted, ref, shallowRef } from "vue";
import AppChrome from "@/components/AppChrome.vue";
import InboundReassignment from "@/features/inbound/panels/InboundReassignment.vue";
import InboundUnavailability from "@/features/inbound/panels/InboundUnavailability.vue";
import AttachmentPanel from "@/features/inbound/panels/AttachmentPanel.vue";
import { useSessionStore } from "@/auth/sessionStore";
import { useRequestLiveness } from "@/composables/useRequestLiveness";
import { getAsset } from "@/features/asset/api";
import {
  acceptItem, cancelReceipt, claimReceipt, decideReceipt, getReceipt, submitReceipt,
  inboundDecisionLabels, inboundItemLabels, inboundStatusLabels,
  type InboundItem, type InboundReceipt,
} from "@/features/inbound/api";

type Decision = "cancel" | "reject";
const props = defineProps<{ id: string; approvalView?: boolean }>();
const session = useSessionStore();
const liveness = useRequestLiveness(() => [props.id]);
const selected = ref<InboundReceipt | null>(null);
const error = shallowRef("");
const notice = shallowRef("");
const busy = shallowRef(false);
const decision = ref<Decision | null>(null);
const reason = shallowRef("");
const accepting = ref<InboundItem | null>(null);
const observed = shallowRef("");
const warehouseRole = session.user?.roles.includes("WAREHOUSE_OPERATOR") ?? false;
const adminRole = session.user?.roles.includes("ASSET_ADMIN") ?? false;
const locked = computed(() => busy.value || decision.value !== null || accepting.value !== null);
const cancellableStatuses = ["DRAFT", "PENDING_ADMIN_DECISION"];
const canEditDraft = computed(() => warehouseRole && !!selected.value
  && selected.value.status === "DRAFT"
  && selected.value.createdBy.id === session.user?.id);
const canSubmit = computed(() => warehouseRole && selected.value?.status === "DRAFT");
const canCancel = computed(() => warehouseRole && !!selected.value && cancellableStatuses.includes(selected.value.status));
const canApprove = computed(() => adminRole && selected.value?.status === "PENDING_ADMIN_DECISION");
const canReject = computed(() => adminRole && selected.value?.status === "PENDING_ADMIN_DECISION");
const canClaim = computed(() => warehouseRole && selected.value?.status === "WAITING_WAREHOUSE_CLAIM");
const canReceiveGoods = computed(() => warehouseRole && !!selected.value
  && selected.value.status === "WAREHOUSE_PROCESSING"
  && selected.value.currentProcessor?.processor.id === session.user?.id);
const canReassign = computed(() => adminRole && selected.value?.status === "WAREHOUSE_PROCESSING");
const unavailabilityTarget = computed(() => canReceiveGoods.value && selected.value
  && selected.value.currentProcessor?.ownershipVersion !== undefined
  ? { id: selected.value.id, version: selected.value.version,
      ownershipVersion: selected.value.currentProcessor.ownershipVersion } : undefined);
const itemRows = computed(() => (selected.value?.items ?? []).map((source) => ({
  ...source,
  source,
  acceptable: canReceiveGoods.value && source.executionStatus === "PENDING",
})));
const decisionLabels: Record<Decision, string> = { cancel: "确认取消", reject: "确认驳回" };
const reasonLabels: Record<Decision, string> = { cancel: "取消原因", reject: "驳回原因" };

async function open(): Promise<void> {
  if (!/^[1-9][0-9]{0,18}$/.test(props.id)) { error.value = "详情加载失败"; return; }
  const turn = liveness.begin();
  try {
    const receipt = await (props.approvalView ? getReceipt(props.id, true) : getReceipt(props.id));
    if (!liveness.isCurrent(turn)) return;
    selected.value = receipt; error.value = "";
  }
  catch (cause) { error.value = cause instanceof Error ? cause.message : "详情加载失败"; }
}

async function act(action: "submit" | "approve" | "claim"): Promise<void> {
  if (!selected.value || locked.value) return;
  const current = selected.value;
  await execute(async () => {
    if (action === "submit") selected.value = await submitReceipt(current);
    if (action === "approve") selected.value = await decideReceipt(current, true);
    if (action === "claim") selected.value = await claimReceipt(current);
    notice.value = "入库单状态已更新";
  });
}

function openDecision(action: Decision): void {
  if (!selected.value || locked.value) return;
  reason.value = "";
  decision.value = action;
}

async function confirmDecision(): Promise<void> {
  if (!selected.value || busy.value || !decision.value) return;
  const trimmed = reason.value.trim();
  if (!trimmed) return;
  const current = selected.value;
  const action = decision.value;
  await execute(async () => {
    if (action === "cancel") selected.value = await cancelReceipt(current, trimmed);
    else selected.value = await decideReceipt(current, false, trimmed);
    decision.value = null;
    notice.value = "入库单状态已更新";
  });
}

function openAccept(item: InboundItem): void {
  if (!selected.value || locked.value) return;
  observed.value = "";
  accepting.value = item;
}

async function confirmAccept(): Promise<void> {
  if (!selected.value || busy.value || !accepting.value) return;
  const value = observed.value.trim();
  if (!value) return;
  const item = accepting.value;
  await execute(async () => {
    const asset = await getAsset(item.asset.id);
    const result = await acceptItem(selected.value!, item, asset.version, value);
    selected.value = result.receipt;
    accepting.value = null;
    notice.value = `${item.assetSnapshot.assetCode} 已验收入库`;
  });
}

async function execute(operation: () => Promise<void>): Promise<void> {
  busy.value = true; error.value = ""; notice.value = "";
  try { await operation(); }
  catch (cause) { error.value = cause instanceof Error ? cause.message : "操作失败"; }
  finally { busy.value = false; }
}

onMounted(async () => {
  await open();
  if (selected.value && new URLSearchParams(window.location.search).get("saved")) {
    notice.value = `入库草稿 ${selected.value.receiptNumber} 已保存`;
    window.history.replaceState(null, "", window.location.pathname);
  }
});
</script>

<template>
  <AppChrome>
    <template #actions>
      <router-link class="fams-button" data-kind="secondary" data-size="sm" to="/inbound">返回入库单列表</router-link>
    </template>
    <p v-if="error" class="fams-notice" data-state="error" role="alert"><strong>{{ error }}</strong></p>
    <p v-if="notice" class="fams-notice" data-state="success" role="status"><strong>{{ notice }}</strong></p>
    <section v-if="selected" class="fams-panel fams-stack" aria-label="入库单详情">
      <div class="fams-panel-head">
        <div>
          <h2 class="fams-panel-title">{{ selected.receiptNumber }} · {{ inboundStatusLabels[selected.status] }}</h2>
        </div>
      </div>
      <p v-if="selected.factoryReplacement" class="fams-panel-subtitle">
        换机来源入库 · 原机资产 {{ selected.factoryReplacement.originalAssetId }} · 返厂轮次 {{ selected.factoryReplacement.roundId }}。新机独立验收入库；旧机责任及原机实际收回另行办理。
      </p>
      <ExecutionAssistance v-if="selected.currentProcessor && selected.status === 'WAREHOUSE_PROCESSING'"
        business-type="INBOUND" :business-id="selected.id" :processor="selected.currentProcessor.processor.id" />
      <p v-if="selected.currentProcessor">当前处理人：{{ selected.currentProcessor.processor.username }}</p>
      <p v-if="selected.decision">管理员决定：{{ inboundDecisionLabels[selected.decision.result] }}</p>
      <div class="fams-panel-actions">
        <router-link v-if="canEditDraft" class="fams-button" data-kind="secondary" :to="`/inbound/${selected.id}/edit`">修订草稿</router-link>
        <button v-if="canSubmit" class="fams-button" data-kind="primary" type="button" :disabled="locked" @click="act('submit')">提交审批</button>
        <button v-if="canCancel" class="fams-button" data-kind="secondary" type="button" :disabled="locked" @click="openDecision('cancel')">取消</button>
        <button v-if="canApprove" class="fams-button" data-kind="primary" type="button" :disabled="locked" @click="act('approve')">批准</button>
        <button v-if="canReject" class="fams-button" data-kind="secondary" type="button" :disabled="locked" @click="openDecision('reject')">驳回</button>
        <button v-if="canClaim" class="fams-button" data-kind="primary" type="button" :disabled="locked" @click="act('claim')">认领整单</button>
      </div>
      <div v-if="decision" class="fams-card fams-stack" role="group" :aria-label="decisionLabels[decision]">
        <label class="fams-field"><span class="fams-field-label">{{ reasonLabels[decision] }}</span>
          <input class="fams-control" v-model="reason" />
        </label>
        <div class="fams-panel-actions">
          <button class="fams-button" data-kind="primary" type="button" :disabled="busy" @click="confirmDecision">{{ decisionLabels[decision] }}</button>
          <button class="fams-button" data-kind="secondary" type="button" :disabled="busy" @click="decision = null">返回修改</button>
        </div>
      </div>
      <div v-if="accepting" class="fams-card fams-stack" role="group" aria-label="确认验收入库">
        <label class="fams-field"><span class="fams-field-label">核对实物编码：{{ accepting.assetSnapshot.assetCode }}</span>
          <input class="fams-control" v-model="observed" />
        </label>
        <div class="fams-panel-actions">
          <button class="fams-button" data-kind="primary" type="button" :disabled="busy" @click="confirmAccept">确认验收入库</button>
          <button class="fams-button" data-kind="secondary" type="button" :disabled="busy" @click="accepting = null">返回修改</button>
        </div>
      </div>
      <div class="fams-table-scroll"><table class="fams-table">
        <thead><tr><th scope="col" data-column-kind="identity">资产编码</th><th scope="col">资产名称</th><th scope="col">执行状态</th>
          <th scope="col" data-column-kind="action">操作</th></tr></thead>
        <tbody><tr v-for="item in itemRows" :key="item.id">
          <th scope="row" data-column-kind="identity">{{ item.assetSnapshot.assetCode }}</th><td>{{ item.assetSnapshot.assetName }}</td>
          <td><span class="fams-status">{{ inboundItemLabels[item.executionStatus] }}</span></td>
          <td data-column-kind="action"><button v-if="item.acceptable" class="fams-button" data-kind="link" data-size="sm" type="button" :disabled="locked" @click="openAccept(item.source)">验收入库</button></td>
        </tr></tbody>
      </table></div>
      <InboundUnavailability v-if="unavailabilityTarget" :key="unavailabilityTarget.id + ':' + unavailabilityTarget.version"
        :id="unavailabilityTarget.id" :version="unavailabilityTarget.version"
        :ownership-version="unavailabilityTarget.ownershipVersion" :disabled="busy" />
      <InboundReassignment v-if="canReassign"
        :id="selected.id" :version="selected.version" @saved="open()" />
      <AttachmentPanel :key="selected.id" :receipt="selected" :disabled="busy"
        @busy="busy = $event" @uploaded="selected.version = $event" />
    </section>
  </AppChrome>
</template>
