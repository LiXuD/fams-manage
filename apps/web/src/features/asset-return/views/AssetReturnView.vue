<script setup lang="ts">
import { computed } from "vue";
import AppChrome from "@/components/AppChrome.vue";
import { usePagedResourceList } from "@/composables/usePagedResourceList";
import { businessMessage, businessRequest } from "@/api/business";
import { loanLabels as labels } from "@/features/loan/api";
import type { AssetReturn, BusinessPage } from "@fams/api-types/loan";

const { rows: returns, busy, error, page, total, refresh, pages } = usePagedResourceList<AssetReturn>(
  (page) => businessRequest<BusinessPage<AssetReturn>>(`/asset-returns?page=${page}&pageSize=20`),
  { problem: businessMessage });
/** 缺失转报失的申请态读法与退还详情页同词典。 */
const missingLossStates: Record<string, string> = { PENDING_ADMIN_DECISION: "待审批", WAITING_WAREHOUSE_CLAIM: "待认领",
  VERIFYING: "待核实", SEARCHING: "查找中", CONFIRMED_LOST: "已确认遗失", RECOVERED: "已找回",
  REJECTED: "已驳回", CANCELLED: "已撤回" };
const returnRows = computed(() => returns.value.map((row) => ({ ...row,
  recoveryText: row.recoveryReturnStatus ? labels[row.recoveryReturnStatus] : "",
  lossText: row.returnLossReport
    ? row.returnLossReport.recovered ? "实物已找回" : missingLossStates[row.returnLossReport.status] ?? row.returnLossReport.status : "",
})));
const prevDisabled = computed(() => busy.value || page.value === 1);
const nextDisabled = computed(() => busy.value || page.value * 20 >= total.value);
</script>

<template>
  <AppChrome>
    <template #actions>
      <router-link class="fams-button" data-kind="primary" to="/asset-returns/new">提请退库</router-link>
    </template>

    <section v-if="error" class="fams-notice" data-state="error" role="alert"><strong>{{ error }}</strong></section>

    <section class="fams-panel fams-stack" aria-label="退还与退库">
      <div class="fams-panel-actions">
        <button class="fams-button" data-kind="secondary" data-size="sm" type="button" :disabled="busy" @click="refresh">刷新</button>
      </div>

      <div class="fams-table-scroll">
        <table class="fams-table">
          <thead><tr><th scope="col" data-column-kind="identity">退还单</th><th scope="col">状态</th><th scope="col" data-column-kind="action">操作</th></tr></thead>
          <tbody>
            <tr v-for="row in returnRows" :key="row.id">
              <th scope="row" data-column-kind="identity">{{ row.id }}</th>
              <td><span class="fams-status">{{ labels[row.returnStatus] }}</span><span v-if="row.lossText"> · {{ row.lossText }}</span>
                <span v-if="row.recoveryText"> · 找回关联退库：{{ row.recoveryText }}</span></td>
              <td data-column-kind="action"><router-link class="fams-button" data-kind="link" data-size="sm"
                :to="`/asset-returns/${row.id}`">查看 / 审批 / 验收</router-link></td>
            </tr>
            <tr v-if="!returns.length" class="fams-table-empty"><td colspan="3"><strong>当前没有退还单</strong>借用归还或在用资产退库提交后会出现在这里。</td></tr>
          </tbody>
        </table>
      </div>

      <div class="fams-pagination">
        <span class="fams-pagination-summary">共 {{ total }} 条</span>
        <div class="fams-pagination-actions">
          <button class="fams-button" data-kind="secondary" data-size="sm" type="button" :disabled="prevDisabled"
            @click="pages(-1)">上一页</button>
          <span class="fams-pagination-page">第 {{ page }} 页</span>
          <button class="fams-button" data-kind="secondary" data-size="sm" type="button" :disabled="nextDisabled"
            @click="pages(1)">下一页</button>
        </div>
      </div>
    </section>
  </AppChrome>
</template>
