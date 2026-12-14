<script setup lang="ts">
import { nextTick, onBeforeUnmount, shallowRef } from "vue";
import QRCode from "qrcode";
import { AssetApiError, createAssetTagBatch, type AssetTag, type AssetTagPrintSelection } from "@/features/asset/api";
import { useConfirmedSubmit } from "@/composables/useConfirmedSubmit";
import { useRequestLiveness } from "@/composables/useRequestLiveness";

const props = defineProps<{ assets: AssetTagPrintSelection[] }>();
const emit = defineEmits<{ clear: [] }>();
const size = shallowRef<"compact" | "standard">("standard");
const preview = shallowRef<{ jobId: string; labels: { tag: AssetTag; image: string }[] } | null>(null);
const printing = shallowRef(false);
const busy = shallowRef(false);
const error = shallowRef("");
const liveness = useRequestLiveness();
const submit = useConfirmedSubmit<AssetTagPrintSelection[]>({
  failure: (cause) => cause instanceof AssetApiError && [400, 401, 403, 404, 409, 422].includes(cause.status),
});
const { pending } = submit;

async function preparePreview() {
  if (busy.value || (!pending.value && !props.assets.length)) return;
  if (!pending.value) {
    submit.prepare(() => [...props.assets]);
    submit.confirm();
  }
  const operation = pending.value;
  if (!operation) return;
  const turn = liveness.begin();
  busy.value = true;
  error.value = "";
  preview.value = null;
  try {
    const job = await createAssetTagBatch(operation.payload, operation.key);
    if (job.status !== "COMPLETED" || job.items.length !== operation.payload.length) {
      throw new Error("打印任务暂未生成完整结果，可以重试。");
    }
    const labels = await Promise.all(job.items.map(async ({ tag }) => {
      if (!tag) throw new Error("打印任务缺少标签，可以重试。");
      return { tag, image: await QRCode.toDataURL(tag.qrCode, { width: 200, margin: 4 }) };
    }));
    if (!liveness.isCurrent(turn)) return;
    preview.value = { jobId: job.jobId, labels };
    submit.settle();
  } catch (cause) {
    if (!liveness.isCurrent(turn)) return;
    submit.fail(cause);
    error.value = cause instanceof AssetApiError && cause.status === 409
      ? "资产信息已变化，请清空选择、重新查询并勾选。"
      : cause instanceof Error ? cause.message : "标签预览生成失败，请重试。";
  } finally {
    if (liveness.isCurrent(turn)) busy.value = false;
  }
}

function finishPrint() {
  printing.value = false;
  window.removeEventListener("afterprint", finishPrint);
}

async function printLabels() {
  if (!preview.value || printing.value) return;
  window.addEventListener("afterprint", finishPrint, { once: true });
  printing.value = true;
  await nextTick();
  try { window.print(); }
  catch {
    finishPrint();
    error.value = "无法打开打印窗口，请重试。";
  }
}

onBeforeUnmount(finishPrint);
</script>

<template>
  <section class="fams-stack" aria-label="批量打印标签">
    <div class="fams-inline">
      <span aria-live="polite">已选 {{ assets.length }} 张标签（最多 100 张）</span>
      <button class="fams-button" data-kind="secondary" type="button" :disabled="!assets.length || busy || !!pending"
        @click="emit('clear')">清空选择</button>
      <button class="fams-button" data-kind="secondary" type="button" :disabled="busy || (!assets.length && !pending)"
        @click="preparePreview">{{ pending ? "重试生成标签预览" : "生成标签预览" }}</button>
    </div>
    <p v-if="error" class="fams-notice" data-state="error" role="alert">{{ error }}</p>
    <div v-if="preview" class="fams-stack">
      <div class="fams-inline">
        <label class="fams-field">标签尺寸
          <select class="fams-control" v-model="size">
            <option value="standard">70 × 40 mm</option>
            <option value="compact">50 × 30 mm</option>
          </select>
        </label>
        <span role="status">打印任务 {{ preview.jobId }} · {{ preview.labels.length }} 张</span>
        <button class="fams-button" data-kind="primary" type="button" :disabled="printing" @click="printLabels">打印预览标签</button>
      </div>
      <Teleport to="body" :disabled="!printing">
        <div class="fams-batch-label-sheet" :data-size="size" :data-printing="printing" aria-label="标签预览">
          <article v-for="{ tag, image } in preview.labels" :key="tag.assetCode" class="fams-batch-label">
            <div>
              <span>{{ tag.enterpriseName }}</span>
              <strong>{{ tag.assetName }}</strong>
              <code>{{ tag.assetCode }}</code>
            </div>
            <img :src="image" :alt="`${tag.assetCode} 二维码`" width="200" height="200" />
          </article>
        </div>
      </Teleport>
    </div>
  </section>
</template>
