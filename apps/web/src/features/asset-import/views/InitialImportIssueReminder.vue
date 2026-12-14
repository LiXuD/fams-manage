<script setup lang="ts">
import { onMounted, ref } from "vue";
import { useRequestLiveness } from "@/composables/useRequestLiveness";
import { listInitialImportIssues } from "@/features/asset-import/api";

const total = ref(0);
const failed = ref(false);
const liveness = useRequestLiveness();

async function load(): Promise<void> {
  const turn = liveness.begin();
  try {
    const result = await listInitialImportIssues("admin", new URLSearchParams({ overdue: "true" }));
    if (liveness.isCurrent(turn)) {
      total.value = result.total;
      failed.value = false;
    }
  } catch {
    if (liveness.isCurrent(turn)) failed.value = true;
  }
}

onMounted(load);
</script>

<template>
  <section v-if="total || failed" class="fams-panel fams-stack" aria-labelledby="initial-import-reminder-title">
    <h2 id="initial-import-reminder-title" class="fams-panel-title">期初待核验提醒</h2>
    <p v-if="failed" role="alert">到期缺项加载失败。 <button class="fams-button" type="button" @click="load">重试</button></p>
    <router-link v-else :to="{ name: 'asset-import-review', query: { overdue: 'true' }, hash: '#initial-import-issues' }">
      查看 {{ total }} 条已到期缺项
    </router-link>
  </section>
</template>
