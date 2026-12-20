<script setup lang="ts">
import type { Source } from '@/service/api/experience';
import { kinds } from '@/service/api/experience';
import { dateTime, reasons } from '@/service/api/quality';
import { strategies } from '@/service/api/evaluation';

defineProps<{ source: Source }>();
defineEmits<{ trace: [id: string] }>();
</script>

<template>
  <div class="evidence">
    <div class="row">
      <div class="actions">
        <ElTag effect="plain">{{ kinds[source.ref.kind] }}</ElTag>
        <small>{{ dateTime(source.ref.occurredAt) }}</small>
      </div>
      <div class="actions">
        <ElButton type="primary" link @click="$emit('trace', source.ref.runId)">
          {{ source.strategy ? '通过的运行' : '运行追踪' }}
        </ElButton>
        <ElButton v-if="source.ref.comparedId" type="primary" link @click="$emit('trace', source.ref.comparedId)">
          未通过的运行
        </ElButton>
      </div>
    </div>
    <b>{{ source.question }}</b>
    <p v-if="source.queries.length">检索词 · {{ source.queries.join(' → ') }}</p>
    <p v-if="source.reason">
      {{ reasons[source.reason] }} · {{ source.correction || source.heading || '已标注纠错原文' }}
    </p>
    <p v-if="source.strategy && source.comparedStrategy">
      同一评测样例中，「{{ strategies[source.strategy] }}」通过，「{{ strategies[source.comparedStrategy] }}」未通过。
    </p>
    <p v-if="source.ref.kind === 'supplement'">首次核验没有找到有效证据，补充检索后引用了命中的原文。</p>
  </div>
</template>

<style scoped>
.evidence {
  display: grid;
  gap: 8px;
  overflow-wrap: anywhere;
  min-width: 0;
}
.evidence p {
  font-size: 14px;
  color: var(--el-text-color-regular);
  white-space: pre-wrap;
  max-height: 120px;
  overflow: auto;
}
</style>
