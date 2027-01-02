<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue';
import { budgetLabels, cancelRun, inspectRun, recentRuns, runLabels, toolLabels } from '@/service/api/agent';
import type { RecentRun, RunAudit } from '@/service/api/agent';
import { dateTime, duration } from '@/service/api/quality';
import AgentDecision from './agent-decision.vue';
import AgentTrace from './agent-trace.vue';
import IconHistory from '~icons/lucide/history';
import IconRefreshCw from '~icons/lucide/refresh-cw';

const props = defineProps<{ active: string }>();
const runs = ref<RecentRun[]>([]);
const detail = ref<RunAudit>();
const selected = ref('');
const loading = ref(false);
const stopping = ref(false);
const error = ref('');
let poll: ReturnType<typeof setTimeout>;
let generation = 0;
let mounted = true;

async function refresh() {
  if (!mounted) return;
  generation += 1;
  const ticket = generation;
  clearTimeout(poll);
  loading.value = true;
  error.value = '';
  try {
    const [recent, audit] = await Promise.all([recentRuns(), selected.value ? inspectRun(selected.value) : undefined]);
    if (ticket !== generation) return;
    runs.value = recent;
    detail.value = audit;
    if (audit?.run.status === 'running' || recent.some(r => r.status === 'running')) {
      poll = setTimeout(refresh, 2500);
    }
  } catch (e) {
    if (ticket === generation) {
      error.value = e instanceof Error ? e.message : '记录读取失败';
      runs.value = [];
      detail.value = undefined;
    }
  } finally {
    if (ticket === generation) loading.value = false;
  }
}

function select(id: string) {
  selected.value = id;
  detail.value = undefined;
  refresh();
}

async function stop() {
  stopping.value = true;
  try {
    await cancelRun(selected.value);
    await refresh();
  } catch (e) {
    error.value = e instanceof Error ? e.message : '停止任务失败';
  } finally {
    stopping.value = false;
  }
}

function tokenLabel(run: RunAudit['run']) {
  if (run.modelCalls === 0) return '尚无已完成的模型调用';
  if (run.inputTokens === null || run.outputTokens === null) {
    return `用量不完整（${run.meteredCalls}/${run.modelCalls} 次）`;
  }
  return `${(run.inputTokens + run.outputTokens).toLocaleString()} Token（输入 ${run.inputTokens.toLocaleString()}，输出 ${run.outputTokens.toLocaleString()}）`;
}

defineExpose({ refresh, select });
onMounted(refresh);
onUnmounted(() => {
  mounted = false;
  generation += 1;
  clearTimeout(poll);
});
</script>

<template>
  <aside>
    <header>
      <h2>最近任务</h2>
      <ElButton text circle aria-label="刷新任务" title="刷新任务" :loading="loading" @click="refresh">
        <IconRefreshCw />
      </ElButton>
    </header>
    <p v-if="error && !selected" role="alert">{{ error }}</p>
    <div v-else-if="!runs.length" class="empty">
      <IconHistory />
      <p>{{ loading ? '正在读取记录…' : '暂无任务记录' }}</p>
      <small>这里只展示你在当前知识库的任务</small>
    </div>
    <div v-else class="history-list">
      <button
        v-for="run in runs"
        :key="run.runId"
        type="button"
        :disabled="run.runId === props.active"
        @click="select(run.runId)"
      >
        <span class="line">
          <strong>
            {{ run.firstTool ? toolLabels[run.firstTool] : '知识库排查' }}
            <span v-if="run.appId">· {{ run.appDebug ? '调试' : '线上' }} v{{ run.appVersion }}</span>
            <code>#{{ run.runId.slice(0, 6) }}</code>
          </strong>
          <span class="badge" :class="run.status">{{ run.resumed ? '已继续' : runLabels[run.status] }}</span>
        </span>
        <span class="line">
          <span>{{ dateTime(run.startedAt) }}</span>
          <span>{{ run.stepCount }} 步</span>
        </span>
      </button>
    </div>
    <ElDrawer
      :model-value="Boolean(selected)"
      title="任务记录"
      size="min(520px, 100%)"
      append-to-body
      @close="select('')"
    >
      <p v-if="error" role="alert">
        {{ error }}
        <ElButton link @click="refresh">重试</ElButton>
      </p>
      <template v-if="detail">
        <h2>
          {{ detail.run.resumedBy ? '已继续' : runLabels[detail.run.status] }}
          <span v-if="detail.run.durationMs !== null">· {{ duration(detail.run.durationMs) }}</span>
        </h2>
        <p class="info">
          {{ dateTime(detail.run.startedAt) }}
          <br />
          运行 ID
          <code>{{ detail.run.runId }}</code>
        </p>
        <AgentDecision :detail="detail" />
        <ElButton
          v-if="detail.run.parentRunId"
          link
          type="primary"
          class="mb-3"
          @click="select(detail.run.parentRunId)"
        >
          查看原任务 #{{ detail.run.parentRunId.slice(0, 6) }}
        </ElButton>
        <ElButton v-if="detail.run.resumedBy" link type="primary" class="mb-3" @click="select(detail.run.resumedBy)">
          查看继续执行记录 #{{ detail.run.resumedBy.slice(0, 6) }}
        </ElButton>
        <div v-if="detail.run.executionMode === 'direct'" class="metrics">
          <strong>直接执行</strong>
          <p>工具执行 {{ detail.steps.length }} 次</p>
        </div>
        <div v-else-if="detail.run.executionMode === 'clarify'" class="metrics">
          {{ detail.run.resumedBy ? '已确认并继续排查' : '等待补充信息' }}
        </div>
        <div v-else-if="detail.run.model" class="metrics">
          <strong>{{ detail.run.model }}</strong>
          <template v-if="detail.run.executionMode === 'planned'">
            <p>模型规划 {{ detail.run.planningCalls }} 次 · {{ duration(detail.run.planningMs) }}</p>
            <p>服务端执行工具 {{ detail.steps.length }} 次</p>
          </template>
          <p v-else>模型完成 {{ detail.run.modelCalls }} 次调用 · 请求工具 {{ detail.run.requestedCalls }} 次</p>
          <p>{{ tokenLabel(detail.run) }}</p>
          <small v-if="['running', 'failed', 'cancelled', 'blocked'].includes(detail.run.status)">
            仅统计已完成的模型调用。
          </small>
        </div>
        <ElAlert
          v-if="detail.run.budgetReason"
          type="warning"
          :closable="false"
          :title="budgetLabels[detail.run.budgetReason]"
        />
        <ElAlert type="info" :closable="false" title="历史记录仅保留执行信息，不保存任务正文和原文片段。" />
        <h3>执行过程</h3>
        <AgentTrace v-if="detail.steps.length" :steps="detail.steps" />
        <p v-else>暂无工具调用记录</p>
        <ElButton
          v-if="detail.run.status === 'running'"
          class="mt-4"
          type="danger"
          plain
          :loading="stopping"
          @click="stop"
        >
          停止任务
        </ElButton>
      </template>
      <ElSkeleton v-else-if="loading" :rows="4" animated />
    </ElDrawer>
  </aside>
</template>

<style scoped>
header,
.line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
header {
  padding: 12px 16px 12px 20px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
h2,
h3 {
  font-size: 16px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}
h3 {
  margin: 22px 0 10px;
}
.empty {
  text-align: center;
  padding: 54px 8px;
  color: var(--el-text-color-regular);
}
.empty svg {
  font-size: 28px;
  color: var(--el-text-color-placeholder);
  margin-bottom: 10px;
}
small {
  display: block;
  margin-top: 6px;
  font-size: 12px;
}
.history-list {
  max-height: 536px;
  overflow-y: auto;
  padding: 6px 8px;
}
.history-list button {
  cursor: pointer;
  background: transparent;
  border: 0;
  display: block;
  width: 100%;
  padding: 13px 12px;
  border-radius: 8px;
  font-size: 12px;
  color: var(--el-text-color-regular);
}
.history-list button:hover,
.history-list button:disabled {
  background: var(--el-fill-color-light);
}
strong {
  font-size: 14px;
  color: var(--el-text-color-primary);
  font-weight: 500;
}
.line + .line {
  margin-top: 6px;
  font-variant-numeric: tabular-nums;
}
.badge {
  display: flex;
  align-items: center;
  gap: 5px;
}
.badge::before {
  content: '';
  border-radius: 50%;
  width: 6px;
  height: 6px;
  background: var(--el-color-info);
}
.completed::before {
  background: var(--el-color-success);
}
.running::before {
  background: var(--el-color-primary);
}
.failed::before,
.blocked::before {
  background: var(--el-color-danger);
}
.partial::before {
  background: var(--el-color-warning);
}
.metrics {
  padding: 12px 16px;
  background: var(--el-fill-color-light);
  border-radius: 8px;
  font-variant-numeric: tabular-nums;
  line-height: 1.9;
  overflow-wrap: anywhere;
  margin-bottom: 16px;
}
.info {
  line-height: 2;
  color: var(--el-text-color-regular);
  margin: 10px 0 16px;
}
.line code {
  font-size: 11px;
  font-weight: 400;
  margin-left: 4px;
  color: var(--el-text-color-secondary);
}
.info code {
  user-select: all;
  overflow-wrap: anywhere;
  font-size: 12px;
}
[role='alert'] {
  padding: 16px;
}
</style>
