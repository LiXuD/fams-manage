<script setup lang="ts">
import { computed, nextTick, reactive, shallowRef, useId, useTemplateRef } from "vue";

const props = defineProps<{ from: string; toExclusive: string }>();
const sample = reactive({
  from: props.from,
  toExclusive: props.toExclusive,
  scope: "",
  businessTypes: "",
  method: "",
  limitations: "",
  evidenceReference: "",
  total: undefined as number | undefined,
  missing: undefined as number | undefined,
  pending: 0,
});
const form = useTemplateRef<HTMLFormElement>("form");
const errorId = useId();
const error = shallowRef<{ field: keyof typeof sample; message: string }>();
function fieldAttributes(field: keyof typeof sample) {
  return error.value?.field === field
    ? { name: field, "aria-invalid": true, "aria-describedby": errorId }
    : { name: field };
}
function invalid(field: keyof typeof sample, message: string) {
  error.value = { field, message };
  void nextTick(() => {
    const control = form.value?.elements.namedItem(field);
    if (control instanceof HTMLElement) control.focus();
  });
}
const counts = computed(() => {
  const { total, missing, pending } = sample;
  if (total === undefined || missing === undefined
      || ![total, missing, pending].every(value => Number.isSafeInteger(value) && value >= 0)
      || missing > total) return null;
  return { total, missing, pending, matched: total - missing };
});
const rate = computed(() => counts.value?.total
  ? ((counts.value.matched / counts.value.total) * 100).toFixed(1) + "%" : "");
const evidenceRequired = computed(() => (counts.value?.total ?? 0) > 0);
const showSmallSampleHint = computed(() => !!counts.value && counts.value.total > 0 && counts.value.total < 30);

function csvCell(value: string | number) {
  const raw = String(value);
  const safe = typeof value === "string" && /^[=+\-@]/.test(raw.trimStart()) ? "'" + raw : raw;
  return `"${safe.replaceAll('"', '""')}"`;
}

function download(filename: string, rows: (string | number)[][]) {
  const csv = rows.map(row => row.map(csvCell).join(",")).join("\r\n") + "\r\n";
  const url = URL.createObjectURL(new Blob(["\uFEFF", csv], { type: "text/csv;charset=utf-8" }));
  const link = document.createElement("a");
  link.href = url;
  link.download = filename;
  link.click();
  window.setTimeout(() => URL.revokeObjectURL(url), 0);
}

function downloadEvidenceSheet() {
  download("核心业务抽样明细空表.csv", [[
    "样本编号", "业务类型", "资产编码或交接对象", "实际发生时间及其时区", "发现来源与凭据编号",
    "核实结果（已匹配、漏记、待核实）", "匹配单号", "漏记或待核实原因",
  ]]);
}

function exportResult() {
  error.value = undefined;
  const current = counts.value;
  if (!current) {
    const invalidCount = (["total", "missing", "pending"] as const).find(field => {
      const value = sample[field];
      return value === undefined || !Number.isSafeInteger(value) || value < 0;
    });
    if (invalidCount) return invalid(invalidCount, "请输入非负整数。");
    return invalid("missing", "原样本漏记数不能超过核实样本数。");
  }
  if (!sample.from || !sample.toExclusive || sample.from >= sample.toExclusive) {
    return invalid(sample.from ? "toExclusive" : "from", "结束日期必须晚于开始日期。");
  }
  const blank = (["scope", "businessTypes", "method", "limitations"] as const).find(field => !sample[field].trim());
  if (blank) return invalid(blank, "请填写此项抽样口径。");
  if (current.total > 0 && !sample.evidenceReference.trim()) {
    return invalid("evidenceReference", "请为已核实的样本填写明细档案编号。");
  }
  download(`核心业务抽样留痕率-${sample.from}.csv`, [
    ["报告", "开始日期（UTC）", "结束日期（UTC，不含当日）", "抽查部门或位置", "业务类型", "选样方法",
      "覆盖限制", "明细档案编号", "核实样本数", "匹配单据数", "原样本漏记数", "待核实线索数", "留痕率", "计算时间（UTC）"],
    [current.total ? "本次样本观察结果" : "样本不足／无法评价", sample.from, sample.toExclusive, sample.scope.trim(),
      sample.businessTypes.trim(), sample.method.trim(), sample.limitations.trim(), sample.evidenceReference.trim(),
      current.total, current.matched, current.missing, current.pending, rate.value, new Date().toISOString()],
  ]);
}
</script>

<template>
  <details class="fams-card fams-stack">
    <summary class="fams-panel-title">抽样留痕率核算</summary>
    <p>从线下凭据核实实际业务。同一笔业务只计一次，待核实线索另列，补录后保留原样本结果。</p>
    <div class="fams-inline">
      <button class="fams-button" data-kind="secondary" data-size="sm" type="button" @click="downloadEvidenceSheet">下载抽样明细空表</button>
    </div>
    <form ref="form" @input="error = undefined" @submit.prevent="exportResult">
      <div class="fams-field-grid">
        <label class="fams-field"><span class="fams-field-label">抽样开始日期（UTC）</span>
          <input class="fams-control" v-model="sample.from" v-bind="fieldAttributes('from')" required type="date"></label>
        <label class="fams-field"><span class="fams-field-label">抽样结束日期（UTC，不含当日）</span>
          <input class="fams-control" v-model="sample.toExclusive" v-bind="fieldAttributes('toExclusive')" required type="date"></label>
        <label class="fams-field"><span class="fams-field-label">抽查部门或位置</span>
          <input class="fams-control" v-model="sample.scope" v-bind="fieldAttributes('scope')" maxlength="500" required></label>
        <label class="fams-field"><span class="fams-field-label">业务类型</span>
          <input class="fams-control" v-model="sample.businessTypes" v-bind="fieldAttributes('businessTypes')" maxlength="500" required></label>
        <label class="fams-field fams-field-wide"><span class="fams-field-label">选样方法</span>
          <textarea class="fams-control" v-model="sample.method" v-bind="fieldAttributes('method')" maxlength="1000" required></textarea></label>
        <label class="fams-field fams-field-wide"><span class="fams-field-label">覆盖限制</span>
          <textarea class="fams-control" v-model="sample.limitations" v-bind="fieldAttributes('limitations')" maxlength="1000" required></textarea></label>
        <label class="fams-field"><span class="fams-field-label">明细档案编号</span>
          <input class="fams-control" v-model="sample.evidenceReference" v-bind="fieldAttributes('evidenceReference')" maxlength="500" :required="evidenceRequired"></label>
        <label class="fams-field"><span class="fams-field-label">核实样本数</span>
          <input class="fams-control" v-model.number="sample.total" v-bind="fieldAttributes('total')" required type="number" min="0" step="1"></label>
        <label class="fams-field"><span class="fams-field-label">原样本漏记数</span>
          <input class="fams-control" v-model.number="sample.missing" v-bind="fieldAttributes('missing')" required type="number" min="0" step="1"></label>
        <label class="fams-field"><span class="fams-field-label">待核实线索数</span>
          <input class="fams-control" v-model.number="sample.pending" v-bind="fieldAttributes('pending')" required type="number" min="0" step="1"></label>
      </div>
      <p v-if="rate && counts">本次样本观察结果 <output>{{ counts.matched }}/{{ counts.total }} = {{ rate }}</output></p>
      <p v-else>样本不足或数量无效，无法评价。</p>
      <p v-if="showSmallSampleHint">样本少于 30 笔，请在覆盖限制中说明核实范围。</p>
      <p v-if="error" :id="errorId" class="fams-notice" data-state="error" role="alert"><strong>{{ error.message }}</strong></p>
      <div class="fams-form-actions">
        <button class="fams-button" data-kind="secondary" data-size="sm" type="submit">下载本次抽样结果 CSV</button>
      </div>
    </form>
  </details>
</template>
