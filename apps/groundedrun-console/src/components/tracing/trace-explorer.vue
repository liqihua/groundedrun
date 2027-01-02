<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue';
import { routeLabels, runLabels } from '@/service/api/agent';
import { dateTime } from '@/service/api/quality';
import { getTrace, listTraces } from '@/service/api/traces';
import type { Call, TraceDetail, TracePage, TraceRun } from '@/service/api/traces';
import { flags, money, purposeLabel, spend, stageLabel, statusText, timeText } from './format';

const props = defineProps<{ initial?: string }>();
const emit = defineEmits<{ close: [] }>();
const result = shallowRef<TracePage>();
const detail = shallowRef<TraceDetail>();
const run = computed(() => detail.value?.run);
const page = ref(1);
const kind = ref('');
const status = ref('');
const id = ref('');
const alertsOnly = ref(false);
const busy = ref(false);
const error = ref('');
const choices = { ...runLabels, insufficient: '资料不足' };
const reasons: Record<string, string> = {
  model_calls: '调用次数',
  input_tokens: '输入 Token',
  total_tokens: '总 Token',
  missing_usage: '用量缺失',
  timeout: '运行超时'
};
const categories: Record<string, string> = {
  TOOL: '工具',
  SKILL: 'Skills',
  CHAT: '模型',
  EMBEDDING: '向量',
  AGENT: 'Agent'
};
let active: AbortController | undefined;
function title(r: TraceRun) {
  if (r.kind === 'RAG') return 'RAG 问答';
  if (r.appId) return `${r.appDebug ? '草稿调试' : '自定义 Agent'} · v${r.appVersion}`;
  return r.mode === 'manual' ? '手动工具' : '诊断 Agent';
}
async function load(runId?: string, next = 1) {
  active?.abort();
  active = new AbortController();
  const { signal } = active;
  error.value = '';
  busy.value = true;
  detail.value = undefined;
  try {
    if (runId) {
      const data = await getTrace(runId, signal);
      if (!signal.aborted) detail.value = data;
    } else {
      const params = new URLSearchParams({
        kind: kind.value,
        status: status.value,
        page: String(next),
        alertsOnly: String(alertsOnly.value)
      });
      if (id.value.trim()) {
        if (!/^[a-f\d]{8}(?:-[a-f\d]{4}){3}-[a-f\d]{12}$/i.test(id.value.trim()))
          throw new Error('请输入完整的运行 ID');
        params.set('runId', id.value.trim());
      }
      const data = await listTraces(params, signal);
      if (signal.aborted) return;
      result.value = data;
      page.value = next;
    }
  } catch (e) {
    if (!signal.aborted) {
      error.value = e instanceof Error ? e.message : '查询追踪失败';
      result.value = undefined;
    }
  } finally {
    if (!signal.aborted) busy.value = false;
  }
}
function reset() {
  kind.value = '';
  status.value = '';
  id.value = '';
  alertsOnly.value = false;
  load();
}
interface Row {
  key: string;
  category: string;
  title: string;
  offset: number | null;
  duration: number | null;
  state: string;
  note: string;
  call?: Call;
}
const timeline = computed<Row[]>(() => {
  const data = detail.value;
  if (!data) return [];
  const rows: Row[] = data.stages.map(s => {
    const t = s.retrieval;
    const notes: string[] = [];
    if (s.corrective) notes.push('纠错调用');
    if (s.count !== null) notes.push(`${s.count} 条结果`);
    if (t)
      notes.push(
        t.backend,
        `向量化 ${timeText(t.embeddingMs)}`,
        `向量查询 ${timeText(t.vectorMs)}`,
        `BM25 ${timeText(t.bm25Ms)}`,
        `融合 ${timeText(t.fusionMs)}`,
        `重排 ${timeText(t.rerankMs)}`
      );
    return {
      key: s.key,
      category: s.category,
      title: stageLabel(s),
      offset: s.offsetMs,
      duration: s.durationMs,
      state: s.status,
      note: notes.join(' · ')
    };
  });
  for (const c of data.calls) {
    const parent = rows.find(s => s.key === c.parentKey);
    const note = parent ? `所属阶段 ${parent.title} · ${parent.key}` : purposeLabel(c.purpose);
    rows.push({
      key: c.id,
      category: c.kind,
      title: `${c.provider} / ${c.model}`,
      offset: c.offsetMs,
      duration: c.durationMs,
      state: c.status,
      note,
      call: c
    });
  }
  return rows.sort((a, b) => (a.offset ?? Infinity) - (b.offset ?? Infinity));
});
const extent = computed(() =>
  Math.max(1, run.value?.durationMs || 0, ...timeline.value.map(e => (e.offset || 0) + (e.duration || 0)))
);
onMounted(() => load(props.initial));
onBeforeUnmount(() => active?.abort());
</script>

<template>
  <ElDrawer :model-value="true" title="执行追踪" size="min(1180px, 100vw)" append-to-body @close="emit('close')">
    <section class="trace-panel trace-explorer">
      <ElAlert v-if="error" type="error" :title="error" :closable="false" />
      <p v-if="busy" class="empty-note">正在读取运行记录…</p>
      <template v-else-if="detail && run">
        <header>
          <ElButton v-if="!initial" @click="load(undefined, page)">返回列表</ElButton>
          <h3>{{ title(run) }}</h3>
          <ElTag>{{ statusText(run.status) }}</ElTag>
          <span>{{ dateTime(run.startedAt) }}</span>
          <ElButton class="end" @click="load(run.runId)">刷新详情</ElButton>
        </header>
        <p>
          Run ID
          <code>{{ run.runId }}</code>
        </p>
        <small v-if="run.appId">Agent {{ run.appId }}</small>
        <ElButton v-if="run.parentRunId" link type="primary" @click="load(run.parentRunId)">
          查看上一次任务 {{ run.parentRunId }}
        </ElButton>
        <p v-if="run.routeReason">{{ routeLabels[run.routeReason] || run.routeReason }}</p>
        <p v-if="run.clarificationReason">澄清原因 {{ run.clarificationReason }}</p>
        <p v-if="run.budgetReason" class="warn">预算中止 · {{ reasons[run.budgetReason] || run.budgetReason }}</p>
        <span v-for="flag in run.alerts" :key="flag" class="pill">{{ flags[flag] }}</span>
        <div class="cards">
          <div>
            总耗时
            <strong>{{ timeText(run.durationMs) }}</strong>
            <small v-if="run.kind === 'RAG'">首字 {{ timeText(run.firstTokenMs) }}</small>
          </div>
          <div>
            聊天模型调用
            <strong v-if="run.alerts.includes('NO_LEDGER')">未采集</strong>
            <strong v-else>{{ run.usage.calls }} 次</strong>
            <small>拦截 {{ run.usage.blocked }} · 待结算 {{ run.usage.pending }}</small>
          </div>
          <div>
            已知输入 / 输出 Token
            <strong v-if="run.alerts.includes('NO_LEDGER')">未采集</strong>
            <strong v-else>{{ run.usage.inputTokens }} / {{ run.usage.outputTokens }}</strong>
            <small>缺失用量 {{ run.usage.missing }} 次</small>
          </div>
          <div>
            本地 Embedding
            <strong>{{ run.usage.embeddings }} 次</strong>
            <small>已知 {{ run.usage.embeddingTokens }} Token · 缺失 {{ run.usage.embeddingMissing }} 次</small>
          </div>
          <div>
            模型估算费用
            <strong>{{ spend(run.usage, run.alerts) }}</strong>
            <small>按请求发生时单价</small>
          </div>
        </div>
        <h4>阶段时间线</h4>
        <small>
          时间从任务启动算起。阶段可能重叠，Token 和费用只在模型调用行列出。展开调用可查看 ID
          和单价。未采集或不适用的值显示为 —。
        </small>
        <div class="table-wrap">
          <table>
            <thead>
              <tr>
                <th>类型</th>
                <th>阶段或调用</th>
                <th>起点 / 耗时</th>
                <th>状态</th>
                <th>输入 / 输出 Token</th>
                <th>估算费用</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in timeline" :key="item.key">
                <td>
                  <ElTag effect="plain" size="small">{{ categories[item.category] || item.category }}</ElTag>
                </td>
                <td class="wrap">
                  <details v-if="item.call">
                    <summary>{{ item.title }}</summary>
                    <small>调用 ID {{ item.call.id }}</small>
                    <small>
                      {{ item.call.purpose }} · 每百万 Token 输入 ¥{{ item.call.inputPrice }} / 输出 ¥{{
                        item.call.outputPrice
                      }}
                    </small>
                  </details>
                  <strong v-else>{{ item.title }}</strong>
                  <small v-if="!item.call && (item.category === 'RAG' || item.key.startsWith('tool:'))">
                    {{ item.key }}
                  </small>
                  <small>{{ item.note }}</small>
                </td>
                <td>
                  <small>+ {{ timeText(item.offset) }} / {{ timeText(item.duration) }}</small>
                  <svg
                    v-if="item.offset !== null && item.duration !== null"
                    width="153"
                    height="9"
                    viewBox="0 0 153 9"
                    aria-hidden="true"
                  >
                    <rect width="153" height="7" y="1" rx="3" fill="var(--el-fill-color)" />
                    <rect
                      :x="Math.min(151, (item.offset / extent) * 153)"
                      :width="Math.max(2, (item.duration / extent) * 153)"
                      y="1"
                      height="7"
                      rx="3"
                      :fill="item.call ? 'var(--el-color-primary)' : 'var(--el-color-success)'"
                    />
                  </svg>
                </td>
                <td :class="{ warn: !['ok', 'COMPLETED', 'skipped'].includes(item.state) }">
                  {{ statusText(item.state) }}
                  <small v-if="item.call?.reason" class="wrap">{{ item.call.reason }}</small>
                  <small
                    v-if="
                      item.call &&
                      !['BLOCKED', 'RUNNING'].includes(item.state) &&
                      (item.call.inputTokens === null || item.call.cost === null)
                    "
                    class="warn"
                  >
                    用量缺失
                  </small>
                  <small v-if="item.call && item.state === 'RUNNING'">待结算</small>
                </td>
                <td>
                  {{ item.call ? (item.call.inputTokens ?? '—') + ' / ' + (item.call.outputTokens ?? '—') : '—' }}
                </td>
                <td>{{ item.call ? money(item.call.cost) : '—' }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-if="!timeline.length" class="empty-note">暂无可用阶段记录</p>
        <small>本地向量化按零费用记录。MCP 供应商可能另行收费，当前不含第三方工具账单。</small>
      </template>
      <template v-else-if="!initial">
        <header>
          <h3>本库 · 我的运行</h3>
          <ElButton class="end" @click="load(undefined, page)">刷新</ElButton>
        </header>
        <div class="trace-bar">
          <ElSelect v-model="kind" aria-label="运行类型" class="w-130px" @change="load()">
            <ElOption label="全部类型" value="" />
            <ElOption label="RAG 问答" value="RAG" />
            <ElOption label="Agent" value="AGENT" />
          </ElSelect>
          <ElSelect v-model="status" aria-label="运行状态" class="w-130px" @change="load()">
            <ElOption label="全部状态" value="" />
            <ElOption v-for="(label, key) in choices" :key="key" :value="key" :label="label" />
          </ElSelect>
          <ElInput
            v-model="id"
            clearable
            placeholder="完整 Run ID"
            class="w-280px"
            @keyup.enter="load()"
            @clear="load()"
          />
          <ElCheckbox v-model="alertsOnly" @change="load()">仅看告警</ElCheckbox>
          <ElButton type="primary" @click="load()">查询追踪</ElButton>
          <ElButton @click="reset">重置</ElButton>
        </div>
        <template v-if="result">
          <small>
            慢请求 ≥ {{ timeText(result.thresholds.slowMs) }} · 高费用 ≥ ¥{{ result.thresholds.highCost }} /
            次。仅汇总已上报的用量。
          </small>
          <div class="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>运行与开始时间</th>
                  <th>状态</th>
                  <th>耗时</th>
                  <th>模型调用</th>
                  <th>输入 / 输出 Token</th>
                  <th>估算费用</th>
                  <th>告警</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="r in result.items" :key="r.runId">
                  <td>
                    <ElButton link type="primary" @click="load(r.runId)">
                      {{ title(r) }} · {{ r.runId.slice(0, 8) }}
                    </ElButton>
                    <small>{{ dateTime(r.startedAt) }}</small>
                  </td>
                  <td>{{ statusText(r.status) }}</td>
                  <td>{{ timeText(r.durationMs) }}</td>
                  <td>{{ r.alerts.includes('NO_LEDGER') ? '—' : r.usage.calls }}</td>
                  <td v-if="r.alerts.includes('NO_LEDGER')">未采集</td>
                  <td v-else>{{ r.usage.inputTokens }} / {{ r.usage.outputTokens }}</td>
                  <td>{{ spend(r.usage, r.alerts) }}</td>
                  <td class="wrap">
                    <span v-for="flag in r.alerts" :key="flag" class="pill">{{ flags[flag] }}</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <p v-if="!result.items.length" class="empty-note">当前筛选条件下没有运行记录</p>
          <div class="trace-bar">
            <ElButton :disabled="page === 1" @click="load(undefined, page - 1)">上一页</ElButton>
            第 {{ page }} 页
            <ElButton :disabled="!result.more" @click="load(undefined, page + 1)">下一页</ElButton>
          </div>
        </template>
      </template>
      <ElButton v-else @click="load(initial)">重新加载</ElButton>
    </section>
  </ElDrawer>
</template>

<style scoped src="./trace.css"></style>

<style scoped>
summary {
  cursor: pointer;
  color: var(--el-color-primary);
}
svg {
  margin-top: 5px;
}
</style>
