<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from "vue";
import { useRoute } from "vue-router";
import AppChrome from "@/components/AppChrome.vue";
import { useSessionStore } from "@/auth/sessionStore";
import { useConfirmedSubmit } from "@/composables/useConfirmedSubmit";
import { useRequestLiveness } from "@/composables/useRequestLiveness";
import { businessMessage, businessRequest, type BusinessMutation } from "@/api/business";
import { loadTargetChangeApproval } from "@/features/transfer/target-change-approval";
import { requisitionRequest } from "@/features/requisition/api";
import { loadCatalogPages, resolveReference } from "@/features/transfer/references";

type Target = { custodyType: string; organizationId: string; organizationVersion: number;
  employeeId: string; employeeVersion: number; locationId: string; locationVersion: number };
type Snapshot = { businessId: string; itemId: string; version: number; assetCode: string;
  itemStatus: string; target: Target; handover: { destinationText: string; deliveredAt: string }[] };
type Proposal = { id: string; business_id: string; item_id: string; version: number; change_status: string;
  source_snapshot_json: Snapshot; proposed_target_json: Target; reason: string; physical_verification: string;
  creator_account_id: string; approver_account_id: string | null; decision_reason: string | null };
type Choice = { id: string; name: string; version: number; organizationId?: string };
const route = useRoute(); const session = useSessionStore();
const admin = computed(() => session.user?.roles.includes("ASSET_ADMIN"));
const warehouse = computed(() => session.user?.roles.includes("WAREHOUSE_OPERATOR"));
const rows = ref<Proposal[]>([]); const selected = ref<Proposal | null>(null); const snapshot = ref<Snapshot | null>(null);
const target = ref<Target | null>(null); const catalogs = ref<Record<string, Choice[]>>({});
const page = shallowRef(1); const total = shallowRef(0); const error = shallowRef(""); const busy = shallowRef(false);
const reason = shallowRef(""); const physicalVerification = shallowRef(""); const physicalChecked = shallowRef(false); const observedCode = shallowRef("");
const decisionReason = shallowRef("");
/** 确认式幂等提交：在途意图槽与幂等键簿记归底座；busy/locked、URL、confirmKind 两页确认流与文案留在本视图。 */
const { pending, prepare: draft, confirm: adopt, settle } = useConfirmedSubmit<Omit<BusinessMutation, "key">>();
type Confirm = "propose" | "APPROVED" | "REJECTED";
const confirmKind = ref<Confirm | null>(null);
const decisionConfirm = computed(() => confirmKind.value === "APPROVED" || confirmKind.value === "REJECTED"
  ? confirmKind.value : null);
const confirmLabels: Record<Confirm, string> = { propose: "确认提交目标变更", APPROVED: "确认批准目标变更",
  REJECTED: "确认驳回目标变更" };
const confirmHints: Record<Confirm, string> = { propose: "提交目标变更供管理员确认？批准前仍以原目标为准。",
  APPROVED: "确认批准此目标变更？责任仍在实际接收后转移。", REJECTED: "确认驳回此目标变更？" };
const locked = computed(() => busy.value || !!pending.value);
const isProposeConfirmOpen = computed<boolean>(() => confirmKind.value === "propose");
const canDecidePending = computed<boolean>(() => admin.value === true && selected.value?.change_status === "PENDING");
const prevPageDisabled = computed<boolean>(() => locked.value || page.value === 1);
const nextPageDisabled = computed<boolean>(() => locked.value || page.value * 20 >= total.value);
const decisionReasonMissing = computed<boolean>(() => !decisionReason.value.trim());
const labels: Record<string, string> = { PENDING: "待管理员批准", APPROVED: "已批准", REJECTED: "已驳回" };
function name(kind: string, id: string) { return resolveReference(catalogs.value[kind], id)?.name ?? id; }
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / 20)));
const employeeChoices = computed(() => catalogs.value.employee?.filter(c => c.organizationId === target.value?.organizationId) ?? []);
const snapshotTargetText = computed(() => { const t = snapshot.value?.target;
  return t ? `${name("organization", t.organizationId)} / ${name("employee", t.employeeId)} / ${name("location", t.locationId)}` : ""; });
const selectedSourceText = computed(() => { const t = selected.value?.source_snapshot_json.target;
  return t ? `${name("organization", t.organizationId)} / ${name("employee", t.employeeId)} / ${name("location", t.locationId)}` : ""; });
const selectedProposedText = computed(() => { const t = selected.value?.proposed_target_json;
  return t ? `${t.custodyType === "PERSONAL" ? "个人使用" : "部门公用"} · ${name("organization", t.organizationId)} / ${name("employee", t.employeeId)} / ${name("location", t.locationId)}` : ""; });
const liveness = useRequestLiveness(() => [page.value]);
async function list() {
  const turn = liveness.begin();
  const result = await businessRequest<{ items: Proposal[]; total: number }>(`/requisition-target-changes?page=${page.value}&pageSize=20`);
  if (liveness.isCurrent(turn)) {
    rows.value = result.items; total.value = result.total;
    if (selected.value) selected.value = rows.value.find(row => row.id === selected.value?.id) ?? selected.value;
  }
}
async function refresh() {
  if (busy.value) return;
  busy.value = true; error.value = "";
  try { await list(); } catch (e) { error.value = businessMessage(e); } finally { busy.value = false; }
}
function setReference(kind: "organization" | "employee" | "location", event: Event) {
  if (!target.value) return;
  const id = (event.target as HTMLSelectElement).value;
  const choice = resolveReference(catalogs.value[kind], id);
  if (!choice) return;
  target.value[`${kind}Id`] = choice.id; target.value[`${kind}Version`] = choice.version;
  if (kind === "organization") { target.value.employeeId = ""; target.value.employeeVersion = 0; }
}
async function send(path: string, body: unknown, version: number) {
  if (busy.value) return;
  let operation = pending.value;
  if (operation && operation.payload.path !== path) return;
  if (!operation) { draft(() => ({ path, version, body: JSON.parse(JSON.stringify(body)) as unknown })); operation = adopt(); }
  if (!operation) return;
  busy.value = true; error.value = "";
  try {
    const result = await businessRequest<Proposal>(operation.payload.path, { ...operation.payload, key: operation.key });
    await list(); selected.value = result; snapshot.value = null; settle();
  } catch (e) { error.value = businessMessage(e); } finally { busy.value = false; }
}
function openConfirm(kind: Confirm): void {
  if (locked.value) return;
  if (kind === "propose") { if (!snapshot.value || !target.value || !physicalChecked.value) return; }
  else if (!selected.value) return;
  confirmKind.value = kind;
}
function runConfirm(): void {
  const kind = confirmKind.value;
  if (!kind || busy.value) return;
  confirmKind.value = null;
  if (kind === "propose") {
    const source = snapshot.value, next = target.value;
    if (!source || !next) return;
    void send("/requisition-target-changes", { businessId: source.businessId, itemId: source.itemId,
      snapshot: source, target: next, reason: reason.value, observedAssetCode: observedCode.value,
      physicalVerification: physicalVerification.value, physicalChecked: physicalChecked.value }, source.version);
    return;
  }
  const proposal = selected.value;
  if (!proposal) return;
  void send(`/requisition-target-changes/${proposal.id}/decision`, { result: kind, reason: decisionReason.value },
    proposal.version);
}
onMounted(async () => {
  busy.value = true;
  const turn = liveness.begin();
  try {
    for (const kind of ["organization", "employee", "location"]) {
      const choices = await loadCatalogPages<Choice>(requisitionRequest, "/catalog", kind);
      if (liveness.isCurrent(turn)) catalogs.value[kind] = choices;
    }
    await list();
    if (admin.value && route.query.approvalId) {
      const approvalTurn = liveness.begin();
      const approval = await loadTargetChangeApproval<Proposal>("REQUISITION", route.query.businessId, route.query.approvalId);
      if (liveness.isCurrent(approvalTurn)) {
        selected.value = approval;
        if (!approval) error.value = "当前账号无法打开指定目标变更。";
      }
      return;
    }
    if (warehouse.value && route.query.businessId && route.query.itemId) {
      const contextTurn = liveness.begin();
      const context = await businessRequest<Snapshot>(`/requisition-target-changes/context?businessId=${encodeURIComponent(String(route.query.businessId))}&itemId=${encodeURIComponent(String(route.query.itemId))}`);
      if (liveness.isCurrent(contextTurn)) {
        snapshot.value = context;
        target.value = { ...snapshot.value.target };
      }
    }
  } catch (e) { error.value = businessMessage(e); } finally { busy.value = false; }
});
</script>

<template>
  <AppChrome>
    <template #actions>
      <button class="fams-button" data-kind="secondary" type="button" :disabled="busy" @click="refresh">刷新</button>
    </template>
    <section class="fams-panel fams-stack" aria-label="领用与借用目标变更">
      <p v-if="error" class="fams-notice" data-state="error" role="alert"><strong>{{ error }}</strong></p>
      <button v-if="pending" class="fams-button" data-kind="secondary" type="button" :disabled="busy" @click="send(pending.payload.path, pending.payload.body, pending.payload.version)">重试原操作</button>
      <form v-if="snapshot && target && warehouse" class="fams-card fams-stack" @submit.prevent="openConfirm('propose')">
        <div class="fams-panel-head">
          <div>
            <h3 class="fams-panel-title">提请目标变更 · {{ snapshot.assetCode }}</h3>
            <p class="fams-panel-subtitle">原目标：{{ snapshotTargetText }}</p>
          </div>
        </div>
        <ul v-if="snapshot.handover.length" class="fams-timeline">
          <li v-for="handover in snapshot.handover" :key="handover.deliveredAt">已交出地点：{{ handover.destinationText }}<small>{{ handover.deliveredAt }}</small></li>
        </ul>
        <fieldset class="fams-stack" :disabled="locked">
          <div class="fams-field-grid">
            <label class="fams-field"><span class="fams-field-label">使用方式</span><select class="fams-control" v-model="target.custodyType"><option value="PERSONAL">个人使用</option><option value="SHARED">部门公用（借用不适用）</option></select></label>
            <label class="fams-field"><span class="fams-field-label">新使用组织</span><select class="fams-control" :value="target.organizationId" @change="setReference('organization', $event)"><option v-for="c in catalogs.organization" :key="c.id" :value="c.id">{{ c.name }}</option></select></label>
            <label class="fams-field"><span class="fams-field-label">新责任人员</span><select class="fams-control" required :value="target.employeeId" @change="setReference('employee', $event)"><option value="" disabled>请选择</option><option v-for="c in employeeChoices" :key="c.id" :value="c.id">{{ c.name }}</option></select></label>
            <label class="fams-field"><span class="fams-field-label">新固定位置</span><select class="fams-control" :value="target.locationId" @change="setReference('location', $event)"><option v-for="c in catalogs.location" :key="c.id" :value="c.id">{{ c.name }}</option></select></label>
            <label class="fams-field fams-field-wide"><span class="fams-field-label">变更原因</span><textarea class="fams-control" v-model="reason" required maxlength="1000" /></label>
            <label class="fams-field"><span class="fams-field-label">实物资产编码</span><input class="fams-control" v-model="observedCode" required maxlength="128"></label>
            <label class="fams-field fams-field-wide"><span class="fams-field-label">实物去向与核对记录</span><textarea class="fams-control" v-model="physicalVerification" required maxlength="1000" /></label>
          </div>
          <label class="fams-selection"><input v-model="physicalChecked" type="checkbox" required>已核对实物及去向，未将已交出资产自动退回库存</label>
          <div class="fams-form-actions"><button class="fams-button" data-kind="primary" type="submit">提交目标变更</button></div>
        </fieldset>
        <div v-if="isProposeConfirmOpen" class="fams-card fams-stack" role="group" :aria-label="confirmLabels.propose">
          <p>{{ confirmHints.propose }}</p>
          <div class="fams-panel-actions">
            <button class="fams-button" data-kind="primary" type="button" :disabled="busy" @click="runConfirm">{{ confirmLabels.propose }}</button>
            <button class="fams-button" data-kind="secondary" type="button" :disabled="busy" @click="confirmKind = null">返回修改</button>
          </div>
        </div>
      </form>
      <div class="fams-panel-head"><h3 class="fams-panel-title">变更记录</h3></div>
      <ul class="fams-timeline">
        <li v-for="row in rows" :key="row.id"><button class="fams-button" data-size="sm" type="button" :disabled="locked" @click="selected = row">{{ row.source_snapshot_json.assetCode }} · {{ labels[row.change_status] }}</button></li>
      </ul>
      <div class="fams-pagination">
        <span class="fams-pagination-page">{{ page }} / {{ pageCount }}</span>
        <div class="fams-pagination-actions">
          <button class="fams-button" data-kind="secondary" data-size="sm" type="button" :disabled="prevPageDisabled" @click="page--; refresh()">上一页</button>
          <button class="fams-button" data-kind="secondary" data-size="sm" type="button" :disabled="nextPageDisabled" @click="page++; refresh()">下一页</button>
        </div>
      </div>
      <section v-if="selected" class="fams-card fams-stack">
        <div class="fams-panel-head"><h3 class="fams-panel-title">目标变更 #{{ selected.id }} · {{ labels[selected.change_status] }}</h3></div>
        <p>原目标：{{ selectedSourceText }}</p>
        <p>新目标：{{ selectedProposedText }}</p>
        <p>原因：{{ selected.reason }}</p><p>实物核对：{{ selected.physical_verification }}</p>
        <ul v-if="selected.source_snapshot_json.handover.length" class="fams-timeline">
          <li v-for="h in selected.source_snapshot_json.handover" :key="h.deliveredAt">原交出地点：{{ h.destinationText }}</li>
        </ul>
        <p v-if="selected.decision_reason">管理员意见：{{ selected.decision_reason }}</p>
        <router-link class="fams-button" data-kind="link" :to="`/requisitions/${selected.business_id}`">查看原申请</router-link>
        <fieldset v-if="canDecidePending" class="fams-stack" :disabled="locked">
          <label class="fams-field fams-field-wide"><span class="fams-field-label">核验意见</span><textarea class="fams-control" v-model="decisionReason" maxlength="1000" /></label>
          <div class="fams-inline">
            <button class="fams-button" data-kind="primary" type="button" :disabled="decisionReasonMissing" @click="openConfirm('APPROVED')">批准目标变更</button>
            <button class="fams-button" data-kind="danger" type="button" :disabled="decisionReasonMissing" @click="openConfirm('REJECTED')">驳回</button>
          </div>
          <div v-if="decisionConfirm" class="fams-card fams-stack" role="group" :aria-label="confirmLabels[decisionConfirm]">
            <p>{{ confirmHints[decisionConfirm] }}</p>
            <div class="fams-panel-actions">
              <button class="fams-button" data-kind="primary" type="button" :disabled="busy" @click="runConfirm">{{ confirmLabels[decisionConfirm] }}</button>
              <button class="fams-button" data-kind="secondary" type="button" :disabled="busy" @click="confirmKind = null">返回修改</button>
            </div>
          </div>
        </fieldset>
      </section>
    </section>
  </AppChrome>
</template>
