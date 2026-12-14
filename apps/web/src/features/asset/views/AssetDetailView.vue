<script setup lang="ts">
import { computed, nextTick, ref, shallowRef, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import AppChrome from "@/components/AppChrome.vue";
import AssetFactoryReplacementTrace from "@/components/AssetFactoryReplacementTrace.vue";
import AssetAttachmentPanel from "@/features/asset/panels/AssetAttachmentPanel.vue";
import AssetDetailHistory from "@/features/asset/panels/AssetDetailHistory.vue";
import AssetTagPlacement from "@/features/asset/panels/AssetTagPlacement.vue";
import QRCode from "qrcode";
import { useSessionStore } from "@/auth/sessionStore";
import { useRequestLiveness, type LivenessToken } from "@/composables/useRequestLiveness";
import {
  AssetApiError, cancelAsset, cardStageLabels, copyAsset, custodyLabel, destinationLabels, getAsset, getTag,
  reprintTag, updateAsset, type AssetCard, type AssetTag,
} from "@/features/asset/api";

type Action = "notes" | "copy" | "cancel";
const props = defineProps<{ id: string }>();
const route = useRoute();
const router = useRouter();
const session = useSessionStore();
const selected = ref<AssetCard | null>(null);
const tag = ref<AssetTag | null>(null);
const tagError = shallowRef("");
const tabs = [
  { key: "basic", label: "基本信息" },
  { key: "custody", label: "当前保管" },
  { key: "tag", label: "标签与附件" },
  { key: "transactions", label: "领用、借还与调拨", section: "CUSTODY" },
  { key: "inventory", label: "盘点记录", section: "INVENTORY" },
  { key: "repair", label: "报修与返厂", section: "REPAIR" },
  { key: "loss", label: "报失与找回", section: "LOSS" },
  { key: "scrap", label: "报废信息", section: "SCRAP" },
  { key: "history", label: "操作日志" },
] as const;
type DetailTab = typeof tabs[number]["key"];
const activeTab = shallowRef<DetailTab>("basic");
const attachmentTabOpened = shallowRef(false);
watch(activeTab, (tab) => {
  if (tab === "tag") attachmentTabOpened.value = true;
});

async function moveTab(event: KeyboardEvent, index: number): Promise<void> {
  const targets: Record<string, number> = {
    ArrowLeft: (index + tabs.length - 1) % tabs.length,
    ArrowRight: (index + 1) % tabs.length,
    Home: 0,
    End: tabs.length - 1,
  };
  if (!Object.hasOwn(targets, event.key)) return;
  event.preventDefault();
  activeTab.value = tabs[targets[event.key]!]!.key;
  await nextTick();
  document.getElementById(`asset-tab-${activeTab.value}`)?.focus();
}
const qrImage = shallowRef("");
const error = shallowRef("");
const notice = shallowRef("");
const busy = shallowRef(false);
const pending = ref<Action | null>(null);
const notes = shallowRef("");
const quantity = shallowRef("1");
const reason = shallowRef("");

const canWrite = session.user?.roles.includes("WAREHOUSE_OPERATOR") ?? false;
const locked = computed(() => busy.value || pending.value !== null);
const fieldLabels: Record<Action, string> = { notes: "备注修正", copy: "复制建卡数量（1–100）", cancel: "取消原因" };
const confirmLabels: Record<Action, string> = { notes: "确认修正备注", copy: "确认复制建卡", cancel: "确认取消草稿" };
const custodyText = computed(() => (selected.value ? custodyLabel(selected.value) : ""));
const canCorrectNotes = computed(() => canWrite && selected.value !== null
  && selected.value.cardStage !== "PENDING_INBOUND" && selected.value.cardStage !== "CANCELLED");
const canCancelDraft = computed(() => canWrite && selected.value?.cardStage === "DRAFT");
const canPrintTag = computed(() => canWrite && selected.value?.cardStage === "ACTIVE");
const canPlaceTag = computed(() => canPrintTag.value && !!selected.value
  && !["WAITING_INBOUND", "SCRAPPED"].includes(selected.value.lifecycle));
const pendingIsNotes = computed(() => pending.value === "notes");
const pendingIsCopy = computed(() => pending.value === "copy");
const identity = computed(() => JSON.stringify([props.id, session.user?.id, session.user?.roles, session.csrfToken]));
const liveness = useRequestLiveness(() => [identity.value]);

async function open(turn: LivenessToken): Promise<AssetCard | undefined> {
  tag.value = null;
  qrImage.value = "";
  tagError.value = "";
  try {
    const asset = await getAsset(props.id);
    if (!liveness.isCurrent(turn)) return;
    selected.value = asset;
  } catch (cause) {
    if (liveness.isCurrent(turn)) error.value = cause instanceof Error ? cause.message : "资产详情加载失败";
    return;
  }
  try {
    const nextTag = await getTag(props.id);
    if (!liveness.isCurrent(turn)) return;
    tag.value = nextTag;
    const image = await QRCode.toDataURL(nextTag.qrCode, { width: 160, margin: 1 });
    if (liveness.isCurrent(turn)) qrImage.value = image;
  } catch (cause) {
    if (liveness.isCurrent(turn)) {
      tagError.value = cause instanceof AssetApiError && cause.status === 404
        ? "该资产暂无可用标签。"
        : "无法读取资产标签。";
    }
  }
  return selected.value ?? undefined;
}

function openAction(action: Action): void {
  if (locked.value) return;
  error.value = "";
  notes.value = "";
  quantity.value = "1";
  reason.value = "";
  pending.value = action;
}

/** 换机追溯里的「打开资产卡」在本视图就是换一张卡看：路由是唯一入口，不复用行内选中态。 */
async function openCard(assetId: string): Promise<void> {
  await router.push(`/assets/${assetId}`);
}

async function correctNotes(): Promise<void> {
  if (!selected.value) return;
  busy.value = true;
  try {
    selected.value = await updateAsset(selected.value.id, selected.value.version, { notes: notes.value });
    pending.value = null;
    notice.value = "备注已更新";
  } catch (cause) { error.value = cause instanceof Error ? cause.message : "更新失败"; }
  finally { busy.value = false; }
}

async function copyCurrent(count: number): Promise<void> {
  if (!selected.value) return;
  busy.value = true;
  try {
    const result = await copyAsset(selected.value.id, selected.value.version, count);
    pending.value = null;
    notice.value = `已创建 ${result.assets.length} 张独立草稿`;
  } catch (cause) { error.value = cause instanceof Error ? cause.message : "复制失败"; }
  finally { busy.value = false; }
}

async function cancelCurrent(trimmed: string): Promise<void> {
  if (!selected.value) return;
  busy.value = true;
  try {
    selected.value = await cancelAsset(selected.value.id, selected.value.version, trimmed);
    pending.value = null;
    notice.value = "草稿已取消，编码永久保留";
  } catch (cause) { error.value = cause instanceof Error ? cause.message : "取消失败"; }
  finally { busy.value = false; }
}

async function confirm(): Promise<void> {
  if (!selected.value || busy.value || !pending.value) return;
  if (pending.value === "copy") {
    const count = Number(quantity.value);
    if (!Number.isInteger(count) || count < 1 || count > 100) return;
    await copyCurrent(count);
    return;
  }
  if (pending.value === "cancel") {
    const trimmed = reason.value.trim();
    if (!trimmed) return;
    await cancelCurrent(trimmed);
    return;
  }
  await correctNotes();
}

async function printCurrent(): Promise<void> {
  if (!selected.value) return;
  busy.value = true;
  const turn = liveness.begin();
  try {
    const result = await reprintTag(selected.value.id, selected.value.version);
    if (!liveness.isCurrent(turn)) return;
    const image = await QRCode.toDataURL(result.tag.qrCode, { width: 160, margin: 1 });
    if (!liveness.isCurrent(turn)) return;
    tag.value = result.tag;
    qrImage.value = image;
    notice.value = `打印任务 ${result.jobId} 已完成；标签身份保持不变`;
    tagError.value = "";
    activeTab.value = "tag";
    await nextTick();
    if (liveness.isCurrent(turn)) window.print();
  } catch (cause) {
    if (liveness.isCurrent(turn)) error.value = cause instanceof Error ? cause.message : "标签打印失败";
  } finally { busy.value = false; }
}

// 同一路由记录内换 params 不会重挂载，换机追溯的「打开资产卡」因此必须靠 identity 重载。
watch(identity, async () => {
  const turn = liveness.begin();
  selected.value = null;
  pending.value = null;
  activeTab.value = "basic";
  attachmentTabOpened.value = false;
  notice.value = "";
  error.value = "";
  if (!/^[1-9][0-9]{0,18}$/.test(props.id)) { error.value = "资产详情加载失败"; return; }
  const asset = await open(turn);
  if (liveness.isCurrent(turn) && asset && route.query.saved) {
    notice.value = `草稿 ${asset.assetCode} 已保存`;
    window.history.replaceState({}, "", window.location.pathname);
  }
}, { immediate: true });
</script>

<template>
  <AppChrome>
    <template #actions>
      <router-link class="fams-button" data-kind="secondary" data-size="sm" to="/assets">返回台账列表</router-link>
    </template>

    <section v-if="error" class="fams-notice" data-state="error" role="alert"><strong>{{ error }}</strong></section>
    <section v-if="notice" class="fams-notice" data-state="success" role="status"><strong>{{ notice }}</strong></section>

    <section v-if="selected" class="fams-panel fams-stack" aria-labelledby="detail-title">
      <div class="fams-panel-head">
        <div>
          <h2 id="detail-title" class="fams-panel-title">{{ selected.name }}</h2>
          <p class="fams-panel-subtitle">{{ selected.assetCode }} · {{ cardStageLabels[selected.cardStage] }} · 版本 {{ selected.version }}</p>
        </div>
      </div>
      <p v-if="selected.physicalDestination" class="fams-panel-subtitle">
        实物去向：{{ selected.physicalDestination.destination }} · {{ destinationLabels[selected.physicalDestination.status] }}；正式保管仍以上方资产事实为准。
      </p>
      <AssetFactoryReplacementTrace :asset-id="selected.id" @open-card="openCard" />
      <p class="fams-panel-subtitle">当前保管：{{ custodyText }}</p>
      <div class="fams-panel-actions">
        <button v-if="canWrite" class="fams-button" data-kind="secondary" :disabled="locked" type="button" @click="openAction('copy')">复制建卡</button>
        <button v-if="canCorrectNotes"
          class="fams-button" data-kind="secondary" :disabled="locked" type="button" @click="openAction('notes')">修正备注</button>
        <button v-if="canCancelDraft" class="fams-button" data-kind="danger" :disabled="locked"
          type="button" @click="openAction('cancel')">取消草稿</button>
        <button v-if="canPrintTag" class="fams-button" data-kind="secondary" :disabled="locked"
          type="button" @click="printCurrent">打印标签</button>
        <AssetTagPlacement v-if="canPlaceTag"
          :key="selected.id + ':' + selected.version" :asset-id="selected.id" :version="selected.version" />
      </div>
      <div v-if="pending" class="fams-card fams-stack" role="group" :aria-label="confirmLabels[pending]">
        <label class="fams-field"><span class="fams-field-label">{{ fieldLabels[pending] }}</span>
          <input v-if="pendingIsNotes" class="fams-control" v-model="notes" />
          <input v-else-if="pendingIsCopy" class="fams-control" v-model="quantity" type="number" min="1" max="100" />
          <input v-else class="fams-control" v-model="reason" />
        </label>
        <div class="fams-panel-actions">
          <button class="fams-button" data-kind="primary" type="button" :disabled="busy" @click="confirm">{{ confirmLabels[pending] }}</button>
          <button class="fams-button" data-kind="secondary" type="button" :disabled="busy" @click="pending = null">返回修改</button>
        </div>
      </div>
      <div class="fams-panel-actions" role="tablist" aria-label="资产详情">
        <button v-for="(tab, index) in tabs" :id="`asset-tab-${tab.key}`" :key="tab.key"
          class="fams-button" :data-kind="activeTab === tab.key ? 'primary' : 'secondary'" type="button"
          role="tab" :aria-selected="activeTab === tab.key" :tabindex="activeTab === tab.key ? 0 : -1"
          :aria-controls="`asset-panel-${tab.key}`" @keydown="moveTab($event, index)" @click="activeTab = tab.key">
          {{ tab.label }}
        </button>
      </div>
      <section v-for="tab in tabs" v-show="activeTab === tab.key" :id="`asset-panel-${tab.key}`"
        :key="tab.key" class="fams-stack" role="tabpanel" :aria-labelledby="`asset-tab-${tab.key}`" tabindex="0">
        <dl v-if="tab.key === 'basic'" class="fams-facts">
          <div><dt>分类</dt><dd>{{ selected.category?.name ?? selected.category?.id ?? "—" }}</dd></div>
          <div><dt>型号</dt><dd class="u-break">{{ selected.model ?? "—" }}</dd></div>
          <div><dt>单位</dt><dd>{{ selected.unit ?? "—" }}</dd></div>
          <div><dt>所属组织</dt><dd>{{ selected.organization?.name ?? selected.organization?.id ?? "—" }}</dd></div>
          <div><dt>品牌</dt><dd>{{ selected.brand?.name ?? selected.brand?.id ?? "—" }}</dd></div>
          <div><dt>厂商</dt><dd>{{ selected.manufacturer?.name ?? selected.manufacturer?.id ?? "—" }}</dd></div>
          <div><dt>序列号</dt><dd class="u-break">{{ selected.serialNumber ?? "—" }}</dd></div>
          <div><dt>购置日期</dt><dd>{{ selected.acquisitionDate ?? "—" }}</dd></div>
          <div><dt>保修到期日</dt><dd>{{ selected.warrantyExpiryDate ?? "—" }}</dd></div>
          <div><dt>备注</dt><dd class="u-break">{{ selected.notes || "—" }}</dd></div>
        </dl>
        <div v-else-if="tab.key === 'custody'" class="fams-stack">
          <dl class="fams-facts">
            <div><dt>正式保管</dt><dd>{{ custodyText }}</dd></div>
            <div v-if="selected.physicalDestination"><dt>临时实物去向</dt>
              <dd>{{ selected.physicalDestination.destination }} · {{ destinationLabels[selected.physicalDestination.status] }}</dd></div>
            <div v-if="selected.plannedInboundWarehouse && selected.cardStage !== 'ACTIVE'"><dt>计划入库仓库</dt>
              <dd>{{ selected.plannedInboundWarehouse.name ?? selected.plannedInboundWarehouse.id }}</dd></div>
            <div v-if="selected.plannedInboundLocation && selected.cardStage !== 'ACTIVE'"><dt>计划入库位置</dt>
              <dd>{{ selected.plannedInboundLocation.name ?? selected.plannedInboundLocation.id }}</dd></div>
          </dl>
        </div>
        <template v-else-if="tab.key === 'tag'">
          <p v-if="tagError" role="status">{{ tagError }}</p>
          <div v-if="tag" class="fams-tag-preview">
            <span>{{ tag.enterpriseName }}</span>
            <strong>{{ tag.assetName }}</strong>
            <code>{{ tag.assetCode }}</code>
            <img v-if="qrImage" :src="qrImage" alt="资产二维码" width="160" height="160" />
            <small>扫码标识仅用于定位，权限由当前会话决定</small>
          </div>
          <AssetAttachmentPanel v-if="attachmentTabOpened" :key="identity" :asset-id="selected.id"
            :version="selected.version" :can-upload="canWrite && ['DRAFT', 'ACTIVE'].includes(selected.cardStage)"
            :disabled="locked" @updated="selected = { ...selected, version: $event }" />
        </template>
        <AssetDetailHistory v-else-if="activeTab === tab.key" :key="identity"
          :asset-id="selected.id" :section="'section' in tab ? tab.section : undefined" />
      </section>
    </section>
  </AppChrome>
</template>
