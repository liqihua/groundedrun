<script setup lang="ts">
import { ref } from 'vue';
import TraceExplorer from './trace-explorer.vue';

defineProps<{ runId: string }>();
const open = ref(false);
</script>

<template>
  <ElButton link type="primary" @click="open = true">查看执行追踪</ElButton>
  <TraceExplorer v-if="open" :key="runId" :initial="runId" @close="open = false" />
</template>
