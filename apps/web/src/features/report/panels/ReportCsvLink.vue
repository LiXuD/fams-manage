<script setup lang="ts">
import { useSessionStore } from "@/auth/sessionStore";

defineProps<{ href: string }>();
const session = useSessionStore();
</script>

<template>
  <a v-if="session.user?.roles.includes('ASSET_ADMIN') && session.permissions?.fieldPermissions.includes('BULK_EXPORT')"
    class="fams-button" data-kind="link" :href="href"><slot /></a>
</template>
