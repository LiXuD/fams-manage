<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from "vue";
import { useRoute } from "vue-router";
import AppChrome from "@/components/AppChrome.vue";
import { useSessionStore } from "@/auth/sessionStore";
import { useConfirmedSubmit } from "@/composables/useConfirmedSubmit";
import { useRequestLiveness } from "@/composables/useRequestLiveness";
import { businessMessage, businessRequest, type BusinessMutation } from "@/api/business";
import { loadTargetChangeApproval } from "@/features/transfer/target-change-approval";
import { buildTransferTarget, loadCatalogPages, resolveReference } from "@/features/transfer/references";

type Choice = { id: string; name: string; version: number; locationType?: string; warehouseId?: string; sharedEligible?: boolean };
type Target = { owningOrganizationId: string | null; custodyType: string; usingOrganizationId: string | null;
  employeeId: string | null; warehouseId: string | null; locationId: string; referenceVersions: Record<string, number> };
type Snapshot = { businessId: string; itemId: string; version: number; assetCode: string; itemStatus: string;
  target: Target; source: { lifecycleStatus: string }; physical: { destination?: string; deliveryEvidence?: string; deliveredAt?: string } };
type Change = { id: string; business_id: string; item_id: string; change_status: string; version: number;
  source_snapshot_json: Snapshot; proposed_target_json: Target; reason: string; physical_verification: string; decision_reason?: string };
const route = useRoute(); const session = useSessionStore();
const admin = computed(() => session.user?.roles.includes("ASSET_ADMIN"));
const operator = computed(() => session.user?.roles.includes("WAREHOUSE_OPERATOR"));
const rows = ref<Change[]>([]); const selected = ref<Change | null>(null); const snapshot = ref<Snapshot | null>(null);
const target = ref<Target | null>(null); const catalogs = ref<Record<string, Choice[]>>({}); const employees = ref<Choice[]>([]);
const page = shallowRef(1); const total = shallowRef(0); const busy = shallowRef(false); const error = shallowRef("");
/** 确认式幂等提交：在途意图槽与幂等键簿记归底座；busy/locked、URL、confirmKind 两页确认流与文案留在本视图。 */
const { pending, prepare: draft, confirm: adopt, settle } = useConfirmedSubmit<Omit<BusinessMutation, "key">>();
const reason = shallowRef(""); const code = shallowRef(""); const physical = shallowRef(""); const checked = shallowRef(false); const decision = shallowRef("");
const locked = computed(() => busy.value || !!pending.value); const stock = computed(() => snapshot.value?.source.lifecycleStatus === "IN_STOCK");
const places = computed(() => catalogs.value.location?.filter(row => stock.value
  ? row.locationType === "BIN" && row.warehouseId === target.value?.warehouseId : row.locationType !== "BIN") ?? []);
const eligibleEmployees = computed(() => employees.value.filter(row => target.value?.custodyType !== "SHARED" || row.sharedEligible));
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / 20)));
const snapshotTargetText = computed(() => snapshot.value ? targetText(snapshot.value.target) : "");
const selectedSourceText = computed(() => selected.value ? targetText(selected.value.source_snapshot_json.target) : "");
const selectedProposedText = computed(() => selected.value ? targetText(selected.value.proposed_target_json) : "");
const labels: Record<string, string> = { PENDING: "待管理员批准", APPROVED: "已批准", REJECTED: "已驳回" };
type Confirm = "propose" | "APPROVED" | "REJECTED";
const confirmKind = ref<Confirm | null>(null);
const decisionConfirm = computed(() => confirmKind.value === "APPROVED" || confirmKind.value === "REJECTED"
  ? confirmKind.value : null);
const proposeConfirmShown = computed(() => confirmKind.value === "propose");
const decisionMissing = computed(() => !decision.value.trim());
const canDecideTargetChange = computed(() => !!admin.value && selected.value?.change_status === "PENDING");
const prevDisabled = computed(() => locked.value || page.value === 1);
const nextDisabled = computed(() => locked.value || page.value * 20 >= total.value);
const confirmLabels: Record<Confirm, string> = { propose: "确认提交调拨目标变更", APPROVED: "确认批准调拨目标变更",
  REJECTED: "确认驳回调拨目标变更" };
const confirmHints: Record<Confirm, string> = { propose: "提请调拨目标变更？已交出实物和原责任保持，批准后新目标仍需按原业务实际接收。",
  APPROVED: "批准本次新目标？这不会完成接收或解除实物锁。", REJECTED: "驳回此目标变更？" };
const base = "/item-target-changes";
const liveness = useRequestLiveness(() => [page.value]);
async function catalog(kind: string, organization?: string) {
  return loadCatalogPages<Choice>(businessRequest, "/transfers/catalog", kind, organization);
}
function name(kind: string, id: string | null) { return id ? resolveReference(catalogs.value[kind], id)?.name ?? id : "未指定"; }
function targetText(value: Target) {
  return `${value.custodyType === "STORAGE" ? "仓库保管" : value.custodyType === "SHARED" ? "部门公用" : "个人使用"} / ${name("organization", value.usingOrganizationId)} / ${value.employeeId ?? name("warehouse", value.warehouseId)} / ${name("location", value.locationId)}`;
}
async function list() {
  const turn = liveness.begin();
  const value = await businessRequest<{ items: Change[]; total: number }>(`${base}?businessType=TRANSFER&page=${page.value}&pageSize=20`);
  if (liveness.isCurrent(turn)) {
    rows.value = value.items; total.value = value.total;
    if (selected.value) selected.value = rows.value.find(row => row.id === selected.value?.id) ?? null;
  }
}
async function refresh() {
  if (busy.value) return; busy.value = true; error.value = "";
  try { await list(); } catch (e) { error.value = businessMessage(e); } finally { busy.value = false; }
}
async function chooseOrganization() {
  if (!target.value || locked.value) return;
  target.value.employeeId = null; busy.value = true; error.value = "";
  const turn = liveness.begin();
  try {
    const result = target.value.usingOrganizationId ? await catalog("employee", target.value.usingOrganizationId) : [];
    if (liveness.isCurrent(turn)) employees.value = result;
  }
  catch (e) { error.value = businessMessage(e); } finally { busy.value = false; }
}
function captureTarget(): Target | null {
  const value = target.value; if (!value) return null;
  const location = resolveReference(places.value, value.locationId);
  const owner = resolveReference(catalogs.value.organization, value.owningOrganizationId);
  const organization = resolveReference(catalogs.value.organization, value.usingOrganizationId);
  const employee = resolveReference(employees.value, value.employeeId);
  const warehouse = resolveReference(catalogs.value.warehouse, value.warehouseId);
  if (!location || value.owningOrganizationId && !owner || stock.value && !warehouse
    || !stock.value && (!organization || !employee || value.custodyType === "SHARED" && !employee.sharedEligible)) {
    error.value = "请选择有效目标组织、责任人或仓库及位置；部门公用责任人须为有效部门资产员。"; return null;
  }
  return buildTransferTarget({ stock: stock.value, custodyType: value.custodyType, location, owner, warehouse, usingOrganization: organization, employee });
}
async function send(path: string, body?: unknown, version = selected.value?.version ?? 0) {
  if (busy.value) return;
  let operation = pending.value;
  if (operation && operation.payload.path !== path) return;
  if (!operation) { draft(() => ({ path, version, body: body === undefined ? undefined : JSON.parse(JSON.stringify(body)) as unknown })); operation = adopt(); }
  if (!operation) return;
  busy.value = true; error.value = "";
  try { const result = await businessRequest<Change>(operation.payload.path, { ...operation.payload, key: operation.key }); await list(); selected.value = result; settle(); snapshot.value = null; }
  catch (e) { error.value = businessMessage(e); } finally { busy.value = false; }
}
function openConfirm(kind: Confirm): void {
  if (locked.value) return;
  if (kind === "propose") {
    const proposed = captureTarget();
    if (!snapshot.value || !proposed || !checked.value || !reason.value.trim() || !code.value.trim() || !physical.value.trim()) return;
  } else if (!selected.value || !decision.value.trim()) return;
  confirmKind.value = kind;
}
function runConfirm(): void {
  const kind = confirmKind.value;
  if (!kind || busy.value) return;
  confirmKind.value = null;
  if (kind === "propose") {
    const proposed = captureTarget(); const source = snapshot.value;
    if (!source || !proposed) return;
    void send(`${base}?businessType=TRANSFER`, { businessId: source.businessId, itemId: source.itemId,
      snapshot: source, target: proposed, reason: reason.value.trim(), observedAssetCode: code.value.trim(),
      physicalVerification: physical.value.trim(), physicalChecked: true }, source.version);
    return;
  }
  const change = selected.value;
  if (!change) return;
  void send(`${base}/${change.id}/decision?businessType=TRANSFER`, { result: kind, reason: decision.value.trim() }, change.version);
}
async function paginate(delta: number) { if (!locked.value) { page.value += delta; selected.value = null; await refresh(); } }
onMounted(async () => {
  busy.value = true;
  const turn = liveness.begin();
  try {
    for (const kind of ["organization", "warehouse", "location"]) {
      const result = await catalog(kind);
      if (liveness.isCurrent(turn)) catalogs.value[kind] = result;
    }
    await list();
    if (admin.value && route.query.approvalId) {
      const approvalTurn = liveness.begin();
      const approval = await loadTargetChangeApproval<Change>("TRANSFER", route.query.businessId, route.query.approvalId);
      if (liveness.isCurrent(approvalTurn)) {
        selected.value = approval;
        if (!approval) error.value = "当前账号无法打开指定目标变更。";
      }
      return;
    }
    if (operator.value && route.query.businessId && route.query.itemId) {
      const contextTurn = liveness.begin();
      const context = await businessRequest<Snapshot>(`${base}/context?businessType=TRANSFER&businessId=${encodeURIComponent(String(route.query.businessId))}&itemId=${encodeURIComponent(String(route.query.itemId))}`);
      if (liveness.isCurrent(contextTurn)) {
        snapshot.value = context;
        target.value = { ...snapshot.value.target, referenceVersions: { ...snapshot.value.target.referenceVersions } };
        if (target.value.usingOrganizationId) employees.value = await catalog("employee", target.value.usingOrganizationId);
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
    <section class="fams-panel fams-stack" aria-label="调拨目标变更">
      <p v-if="error" class="fams-notice" data-state="error" role="alert"><strong>{{ error }}</strong></p>
      <button v-if="pending" class="fams-button" data-kind="secondary" type="button" :disabled="busy" @click="send(pending.payload.path)">重试原操作</button>
      <form v-if="snapshot && target && operator" class="fams-card fams-stack" @submit.prevent="openConfirm('propose')">
        <div class="fams-panel-head">
          <div>
            <h3 class="fams-panel-title">提请目标变更 · {{ snapshot.assetCode }}</h3>
            <p class="fams-panel-subtitle">原批准目标：{{ snapshotTargetText }}</p>
          </div>
        </div>
        <p v-if="snapshot.physical.destination">原交出地点：{{ snapshot.physical.destination }} · {{ snapshot.physical.deliveryEvidence }}</p>
        <fieldset class="fams-stack" :disabled="locked">
          <div class="fams-field-grid">
            <label class="fams-field"><span class="fams-field-label">新所属组织</span><select class="fams-control" v-model="target.owningOrganizationId"><option :value="null">未指定</option><option v-for="c in catalogs.organization" :key="c.id" :value="c.id">{{ c.name }}</option></select></label>
            <template v-if="!stock">
              <label class="fams-field"><span class="fams-field-label">新使用组织</span><select class="fams-control" v-model="target.usingOrganizationId" @change="chooseOrganization"><option :value="null">请选择</option><option v-for="c in catalogs.organization" :key="c.id" :value="c.id">{{ c.name }}</option></select></label>
              <label class="fams-field"><span class="fams-field-label">新责任模式</span><select class="fams-control" v-model="target.custodyType"><option value="PERSONAL">个人使用</option><option value="SHARED">部门公用</option></select></label>
              <label class="fams-field"><span class="fams-field-label">新责任人员</span><select class="fams-control" v-model="target.employeeId"><option :value="null">请选择</option><option v-for="c in eligibleEmployees" :key="c.id" :value="c.id">{{ c.name }}</option></select></label>
            </template>
            <label v-else class="fams-field"><span class="fams-field-label">新目标仓库</span><select class="fams-control" v-model="target.warehouseId" @change="target.locationId = ''"><option :value="null">请选择</option><option v-for="c in catalogs.warehouse" :key="c.id" :value="c.id">{{ c.name }}</option></select></label>
            <label class="fams-field"><span class="fams-field-label">新固定位置</span><select class="fams-control" v-model="target.locationId"><option value="">请选择</option><option v-for="c in places" :key="c.id" :value="c.id">{{ c.name }}</option></select></label>
            <label class="fams-field fams-field-wide"><span class="fams-field-label">变更原因</span><textarea class="fams-control" v-model="reason" required maxlength="1000" /></label>
            <label class="fams-field"><span class="fams-field-label">实物资产编码</span><input class="fams-control" v-model="code" required maxlength="128"></label>
            <label class="fams-field fams-field-wide"><span class="fams-field-label">实物去向与核对记录</span><textarea class="fams-control" v-model="physical" required maxlength="1000" /></label>
          </div>
          <label class="fams-selection"><input v-model="checked" type="checkbox" required>已核对实物及去向，未自动收回或解除业务锁</label>
          <div class="fams-form-actions"><button class="fams-button" data-kind="primary" type="submit">提交调拨目标变更</button></div>
        </fieldset>
        <div v-if="proposeConfirmShown" class="fams-card fams-stack" role="group" :aria-label="confirmLabels.propose">
          <p>{{ confirmHints.propose }}</p>
          <div class="fams-panel-actions">
            <button class="fams-button" data-kind="primary" type="button" :disabled="busy" @click="runConfirm">{{ confirmLabels.propose }}</button>
            <button class="fams-button" data-kind="secondary" type="button" :disabled="busy" @click="confirmKind = null">返回修改</button>
          </div>
        </div>
      </form>
      <div class="fams-panel-head"><h3 class="fams-panel-title">调拨目标变更记录</h3></div>
      <ul class="fams-timeline">
        <li v-for="row in rows" :key="row.id"><button class="fams-button" data-size="sm" type="button" :disabled="locked" @click="selected = row; decision = ''">{{ row.source_snapshot_json.assetCode }} · {{ labels[row.change_status] }}</button></li>
      </ul>
      <section v-if="selected" class="fams-card fams-stack">
        <div class="fams-panel-head"><h3 class="fams-panel-title">目标变更 #{{ selected.id }} · {{ labels[selected.change_status] }}</h3></div>
        <p>原目标：{{ selectedSourceText }}</p><p>新目标：{{ selectedProposedText }}</p>
        <p>原因：{{ selected.reason }}</p><p>实物核对：{{ selected.physical_verification }}</p><p v-if="selected.source_snapshot_json.physical.destination">原交出地点：{{ selected.source_snapshot_json.physical.destination }}</p>
        <p v-if="selected.decision_reason">决定意见：{{ selected.decision_reason }}</p><router-link class="fams-button" data-kind="link" :to="{ path: '/transfers/' + selected.business_id }">查看原调拨单</router-link>
        <fieldset v-if="canDecideTargetChange" class="fams-stack" :disabled="locked">
          <label class="fams-field fams-field-wide"><span class="fams-field-label">核验意见</span><textarea class="fams-control" v-model="decision" maxlength="1000" /></label>
          <div class="fams-inline">
            <button class="fams-button" data-kind="primary" type="button" :disabled="decisionMissing" @click="openConfirm('APPROVED')">批准调拨目标变更</button>
            <button class="fams-button" data-kind="danger" type="button" :disabled="decisionMissing" @click="openConfirm('REJECTED')">驳回</button>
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
      <div class="fams-pagination">
        <span class="fams-pagination-page">{{ page }} / {{ pageCount }}</span>
        <div class="fams-pagination-actions">
          <button class="fams-button" data-kind="secondary" data-size="sm" type="button" :disabled="prevDisabled" @click="paginate(-1)">上一页</button>
          <button class="fams-button" data-kind="secondary" data-size="sm" type="button" :disabled="nextDisabled" @click="paginate(1)">下一页</button>
        </div>
      </div>
    </section>
  </AppChrome>
</template>
