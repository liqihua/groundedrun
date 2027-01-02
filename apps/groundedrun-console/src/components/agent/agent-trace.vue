<script setup lang="ts">
import { ref } from 'vue';
import { dateTime, duration, sourceLink } from '@/service/api/quality';
import { stepLabels, toolLabel } from '@/service/api/agent';
import type { TraceStep } from '@/service/api/agent';
import IconCheck from '~icons/lucide/check';
import IconLoaderCircle from '~icons/lucide/loader-circle';
import IconMinus from '~icons/lucide/minus';
import IconChevronDown from '~icons/lucide/chevron-down';
import IconChevronUp from '~icons/lucide/chevron-up';
import IconArrowUpRight from '~icons/lucide/arrow-up-right';

defineProps<{ steps: TraceStep[] }>();
const toggled = ref<number[]>([]);
const state: Record<string, string> = {
  ready: '就绪',
  legacy: '旧版',
  pending: '待处理',
  failed: '失败',
  success: '成功',
  never: '尚未同步',
  running: '同步中',
  queued: '排队中'
};

function expanded(step: TraceStep) {
  return (
    Boolean(step.items?.length) &&
    toggled.value.includes(step.sequence) !== (step.tool === 'searchKnowledge' || step.tool.startsWith('mcp_'))
  );
}
function toggle(id: number) {
  toggled.value = toggled.value.includes(id) ? toggled.value.filter(n => n !== id) : [...toggled.value, id];
}
</script>

<template>
  <ol class="trace">
    <li v-for="step in steps" :key="step.sequence">
      <span class="marker" :class="step.status">
        <IconCheck v-if="step.status === 'ok'" />
        <IconLoaderCircle v-else-if="step.status === 'running'" class="animate-spin" />
        <IconMinus v-else />
      </span>
      <button
        type="button"
        :disabled="!step.items?.length"
        :aria-expanded="expanded(step)"
        @click="toggle(step.sequence)"
      >
        <span class="label">
          {{ toolLabel(step.tool) }}
          <span v-if="step.corrective" class="warning">补执行</span>
          <code>{{ step.tool }}</code>
        </span>
        <span class="stats">
          <span v-if="step.status === 'ok'">{{ step.resultCount }} 条结果</span>
          <span v-else class="warning">{{ stepLabels[step.status] || step.status }}</span>
          <span v-if="step.status !== 'running'">{{ duration(step.durationMs) }}</span>
          <template v-if="step.items?.length">
            <IconChevronUp v-if="expanded(step)" />
            <IconChevronDown v-else />
          </template>
        </span>
      </button>
      <p v-if="step.summary && step.status !== 'ok'" class="warning">{{ step.summary }}</p>
      <div v-if="expanded(step)" class="details">
        <div v-for="(item, index) in step.items" :key="index" class="entry">
          <template v-if="'mcpText' in item">
            <strong>外部工具返回</strong>
            <pre>{{ item.mcpText }}</pre>
          </template>
          <template v-else-if="'chunkId' in item">
            <RouterLink :to="sourceLink(item)" target="_blank" rel="noopener">
              {{ item.name }} · V{{ item.version }} · 查看原文
              <IconArrowUpRight />
            </RouterLink>
            <p>{{ item.excerpt }}</p>
          </template>
          <template v-else-if="'file' in item">
            <strong>{{ item.file.name }} · V{{ item.latestVersion }}</strong>
            <p v-if="item.file.withdrawn">文档已下架</p>
            <p v-else>
              可检索版本 {{ item.searchableVersion ? 'V' + item.searchableVersion : '无' }} · 解析{{
                state[item.parseState]
              }}
              · 索引{{ state[item.indexState] }} · {{ item.indexedCount }}/{{ item.totalChunks }} 个片段
            </p>
          </template>
          <template v-else-if="'versionId' in item">
            V{{ item.number }} · 解析{{ state[item.parseState] }} · {{ dateTime(item.createdAt) }}
          </template>
          <template v-else-if="'lastRunAt' in item">
            <strong>{{ item.name }}{{ item.enabled ? '' : '（已停用）' }} · {{ state[item.status] }}</strong>
            <p v-if="item.lastRunAt">
              {{ dateTime(item.lastRunAt) }} · 新增 {{ item.added }} · 更新 {{ item.updated }} · 跳过
              {{ item.skipped }} · 隐藏 {{ item.hidden }} · 失败 {{ item.failures }}
            </p>
          </template>
          <template v-else>
            {{ item.name }} · {{ item.sourceName || '本地上传' }}{{ item.withdrawn ? ' · 已下架' : '' }}
            <code>{{ item.documentId }}</code>
          </template>
        </div>
      </div>
    </li>
  </ol>
</template>

<style scoped>
pre {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  margin-top: 6px;
}
.trace {
  list-style: none;
  padding: 0;
  margin: 0;
}
li {
  position: relative;
  padding: 0 0 10px 34px;
  overflow-wrap: anywhere;
  line-height: 1.7;
}
li:last-child {
  padding-bottom: 0;
}
li:not(:last-child)::before {
  content: '';
  position: absolute;
  left: 10px;
  top: 28px;
  bottom: -6px;
  width: 1px;
  background: var(--el-border-color);
}
.marker {
  position: absolute;
  top: 6px;
  left: 0;
  display: grid;
  place-items: center;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  color: var(--el-color-warning);
  background: var(--el-color-warning-light-9);
  font-size: 15px;
}
.marker.ok {
  color: var(--el-color-success-dark-2);
  background: var(--el-color-success-light-9);
}
.marker.running {
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
button,
.stats,
.label {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 12px;
}
button {
  background: transparent;
  border: 0;
  cursor: pointer;
  width: 100%;
  text-align: left;
  min-height: 34px;
  justify-content: space-between;
  padding: 4px 0;
  color: var(--el-text-color-primary);
}
button:disabled {
  cursor: default;
}
button:enabled:hover,
a {
  color: var(--el-color-primary);
}
a:hover {
  text-decoration: underline;
}
.label {
  font-weight: 600;
}
.stats,
code {
  font-size: 12px;
  font-weight: 400;
  color: var(--el-text-color-regular);
  font-variant-numeric: tabular-nums;
}
.warning {
  color: var(--el-color-warning-dark-2);
}
.details {
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
  margin: 4px 0 8px;
  font-size: 13px;
  color: var(--el-text-color-regular);
}
.entry {
  padding: 10px 14px;
}
.entry + .entry {
  border-top: 1px solid var(--el-border-color-lighter);
}
.entry code {
  display: block;
  user-select: all;
}
p {
  margin-top: 3px;
  white-space: pre-line;
}
</style>
