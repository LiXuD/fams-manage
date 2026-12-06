<script setup lang="ts">
import type { TransferChoice, TransferLocationGroup } from "@fams/api-types/transfer";

const props = defineProps<{
  source: TransferLocationGroup[];
  target: TransferLocationGroup[];
  locations: TransferChoice[];
  warehouses: TransferChoice[];
}>();

function label(group: TransferLocationGroup) {
  const location = props.locations.find(choice => choice.id === group.locationId);
  const place = location?.name ?? (group.locationId ? `位置 ${group.locationId}` : "未登记位置");
  if (!group.warehouseId) return place;
  const warehouse = props.warehouses.find(choice => choice.id === group.warehouseId);
  return `${warehouse?.name ?? `仓库 ${group.warehouseId}`} / ${place}`;
}
</script>

<template>
  <div class="fams-field-grid" aria-label="调拨分组明细">
    <section v-for="section in [{ title: '来源分组', groups: source }, { title: '目标分组', groups: target }]"
      :key="section.title" :aria-label="section.title">
      <h3 class="fams-panel-title">{{ section.title }}</h3>
      <ul>
        <li v-for="group in section.groups" :key="JSON.stringify([group.warehouseId, group.locationId])">
          {{ label(group) }} · {{ group.quantity }} 项
        </li>
      </ul>
    </section>
  </div>
</template>
