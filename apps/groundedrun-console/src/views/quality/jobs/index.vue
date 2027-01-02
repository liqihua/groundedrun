<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue';
import { useRoute } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import {
  cancelJob,
  issues,
  jobStates,
  listDatasets,
  listJobs,
  percent,
  problem,
  report,
  startJob,
  strategies,
  targets
} from '@/service/api/evaluation';
import type { Dataset, Issue, Job, Report, Result, Strategy } from '@/service/api/evaluation';
import { dateTime, duration, sourceLabel, sourceLink, statuses } from '@/service/api/quality';
import { scopeQuery } from '@/service/api/local';
import type { Task } from '@/service/api/benchmark';
import EvaluationCenter from '@/components/quality/evaluation-center.vue';
import AgentBenchmark from '@/components/quality/agent-benchmark.vue';
import ExperienceComparison from '@/components/quality/experience-comparison.vue';
import RunDrawer from '@/components/quality/run-drawer.vue';
import '@/components/quality/evaluation.css';

const route = useRoute();
const agentTasks = shallowRef<Task[]>();
const data = shallowRef<Report>();
const isAgent = computed(() => data.value?.job.strategies.includes('auto'));
function started(id: string) {
  agentTasks.value = undefined;
  refresh(id);
}
const jobs = ref<Job[]>([]);
const current = ref('');
const drawer = ref<InstanceType<typeof RunDrawer>>();
const error = ref('');
const submitting = ref(false);
const show = ref(false);
const datasets = ref<Dataset[]>([]);
const selection = ref('');
const modes = ref<Strategy[]>(['hybrid', 'rerank', 'rewrite_rerank']);
const compare = ref(false);
const selectedStrategy = ref<Strategy>();
const comparison = computed(
  () => data.value?.comparisons.find(c => c.strategy === selectedStrategy.value) ?? data.value?.comparisons[0]
);
const count = computed(() => datasets.value.find(d => d.id === selection.value)?.count || 0);
const active = (job: Job) => job.status === 'queued' || job.status === 'running';
const onlyProblems = ref(false);
const page = ref(1);
const size = 20;
const issue = ref<Issue | 'risk' | 'regression' | ''>('');
const scopedRows = computed(() => {
  const all = data.value?.results ?? [];
  const mode = comparison.value?.strategy;
  return mode ? all.filter(item => item.strategy === mode) : all;
});
function stage(row: Result): Issue | undefined {
  if (row.score.passed && !row.score.fallback) return undefined;
  return row.score.diagnosis?.stage ?? 'manual';
}
function issueName(row: Result) {
  const key = stage(row);
  return key ? issues[key] : '';
}
// Only complete, visible, non-fallback pairs of the same strategy are comparable.
const regressions = computed(() => {
  const controls = new Set(
    scopedRows.value.filter(r => !r.assisted && r.score.passed && !r.score.fallback).map(r => r.caseId)
  );
  return new Set(
    scopedRows.value
      .filter(
        r => r.assisted && !r.score.passed && !r.score.fallback && r.score.status !== 'failed' && controls.has(r.caseId)
      )
      .map(r => r.position)
  );
});
const risks = computed(
  () =>
    new Set(scopedRows.value.filter(r => r.experienceHits && regressions.value.has(r.position)).map(r => r.position))
);
const breakdown = computed(() =>
  (Object.keys(issues) as Issue[])
    .map(key => ({ key, count: scopedRows.value.filter(row => stage(row) === key).length }))
    .filter(group => group.count)
);
function filterIssue(key: typeof issue.value) {
  issue.value = issue.value === key ? '' : key;
  page.value = 1;
}
const rows = computed(() => {
  const items = scopedRows.value;
  if (!onlyProblems.value && !issue.value) return items;
  const problems = items.filter(r => {
    if (issue.value === 'regression') return regressions.value.has(r.position);
    if (issue.value === 'risk') return risks.value.has(r.position);
    return issue.value ? stage(r) === issue.value : Boolean(stage(r));
  });
  if (!comparison.value) return problems;
  const cases = new Set(problems.map(r => r.caseId));
  return items.filter(r => cases.has(r.caseId));
});
const sources = ref<Record<string, Awaited<ReturnType<typeof targets>>[number]>>({});
let timer: number | undefined;
let serial = 0;
async function refresh(id = current.value) {
  serial += 1;
  const token = serial;
  window.clearTimeout(timer);
  if (id !== current.value) {
    data.value = undefined;
    page.value = 1;
    current.value = id;
    issue.value = '';
    onlyProblems.value = false;
    selectedStrategy.value = undefined;
  }
  error.value = '';
  try {
    const list = await listJobs();
    if (token !== serial) return;
    jobs.value = list;
    current.value = id || list[0]?.id || '';
    const detail = current.value ? await report(current.value) : undefined;
    if (token !== serial) return;
    data.value = detail;
    if (detail && active(detail.job)) timer = window.setTimeout(() => refresh(), 2500);
  } catch (e) {
    if (token === serial) {
      error.value = problem(e);
      data.value = undefined;
    }
  }
}
async function configure(id = '') {
  try {
    datasets.value = await listDatasets();
    if (id && !datasets.value.some(d => d.id === id)) {
      ElMessage.warning('原数据集已归档或不可访问，请新建任务并重新选择数据集');
      return;
    }
    selection.value = id || datasets.value[0]?.id || '';
    compare.value = false;
    if (id === data.value?.job.datasetId) {
      modes.value = data.value.job.strategies.filter((s): s is Strategy => s in strategies);
      compare.value = data.value.job.experienceThreshold !== null;
    }
    show.value = true;
  } catch (e) {
    ElMessage.error(problem(e));
  }
}
async function submit() {
  if (submitting.value) return;
  submitting.value = true;
  try {
    const job = await startJob(selection.value, modes.value, compare.value);
    show.value = false;
    await refresh(job.id);
  } catch (e) {
    ElMessage.error(problem(e));
  } finally {
    submitting.value = false;
  }
}
async function cancel(id: string) {
  try {
    await ElMessageBox.confirm('将停止后续问答，保留已保存的结果。正在执行的模型调用可能仍会完成。', '取消任务', {
      type: 'warning'
    });
    await cancelJob(id);
    await refresh();
  } catch (e) {
    if (e instanceof Error) ElMessage.error(e.message);
  }
}
async function expand(row: Result, expanded: Result[]) {
  if (!expanded.includes(row) || !row.example.expectedChunkIds.length) return;
  try {
    const labels = await targets(row.example.expectedChunkIds);
    for (const label of labels) sources.value[label.chunkId] = label;
  } catch (e) {
    ElMessage.error(problem(e));
  }
}
function verdict({ score }: Result) {
  if (score.status === 'failed') return '执行失败';
  if (score.fallback) return '策略回退';
  return score.passed ? '通过' : '未通过';
}
function strategy(key: Strategy) {
  return strategies[key];
}
function state(key: keyof typeof statuses) {
  return statuses[key];
}
onMounted(() => {
  refresh();
  if (typeof route.query.dataset === 'string') configure(route.query.dataset);
});
onBeforeUnmount(() => {
  serial += 1;
  window.clearTimeout(timer);
});
</script>

<template>
  <main class="evaluation">
    <div class="stack">
      <header class="row">
        <div>
          <h1>评测中心</h1>
          <small>对照同题表现，复核回答与引用，检查多步骤任务和成本变化。</small>
        </div>
        <div class="actions">
          <ElButton @click="refresh()">刷新</ElButton>
          <ElButton @click="agentTasks = []">新建 Agent 评测</ElButton>
          <ElButton type="primary" @click="configure()">新建问答评测</ElButton>
        </div>
      </header>
      <ElAlert v-if="error" :title="error" type="error" :closable="false" />
      <div class="workspace">
        <aside class="section">
          <h2>最近任务</h2>
          <button v-for="j in jobs" :key="j.id" :class="{ active: j.id === current }" @click="refresh(j.id)">
            <b>{{ j.name }}</b>
            <ElTag v-if="j.strategies.includes('auto')" type="info" size="small">Agent</ElTag>
            <ElTag v-if="j.experienceThreshold !== null" size="small">经验对比</ElTag>
            <small>{{ dateTime(j.createdAt) }}</small>
            <span class="row">
              <span>{{ jobStates[j.status] }}</span>
              <span>{{ j.done }} / {{ j.total }}</span>
            </span>
          </button>
          <small v-if="!jobs.length">暂无任务</small>
        </aside>
        <div v-if="data" class="stack">
          <section class="section stack">
            <div class="row">
              <div>
                <h2 class="name">{{ data.job.name }} · {{ jobStates[data.job.status] }}</h2>
                <small>
                  {{ dateTime(data.job.createdAt) }} · {{ data.job.backend }} · {{ data.job.model }} · 已执行
                  {{ data.job.done }} / {{ data.job.total }}
                </small>
              </div>
              <ElButton v-if="active(data.job)" type="danger" plain @click="cancel(data.job.id)">取消任务</ElButton>
              <ElButton v-else-if="!isAgent" @click="configure(data.job.datasetId)">用当前样例新建</ElButton>
            </div>
            <ElProgress v-if="active(data.job)" :percentage="Math.floor((data.job.done * 100) / data.job.total)" />
            <ElAlert v-if="data.job.message" :title="data.job.message" type="warning" :closable="false" />
            <ElAlert
              v-if="!isAgent && data.job.done > data.results.length"
              title="部分来源已不可访问，以下结果和指标仅包含仍可查看的记录。"
              type="warning"
              :closable="false"
            />
          </section>
          <EvaluationCenter
            :key="data.job.id"
            :report="data"
            :jobs="jobs"
            @trace="id => drawer?.open(id)"
            @repeat="tasks => (agentTasks = tasks)"
          />
          <section v-if="!isAgent" class="section stack">
            <h2>自动评分</h2>
            <template v-if="comparison">
              <div class="row">
                <h2>经验效果对比</h2>
                <ElSelect
                  v-if="data.comparisons.length > 1"
                  v-model="selectedStrategy"
                  class="strategy-filter"
                  :placeholder="strategy(comparison.strategy)"
                  aria-label="对比策略"
                  @change="filterIssue('')"
                >
                  <ElOption
                    v-for="c in data.comparisons"
                    :key="c.strategy"
                    :value="c.strategy"
                    :label="strategy(c.strategy)"
                  />
                </ElSelect>
              </div>
              <ExperienceComparison :comparison="comparison" :job="data.job" />
            </template>
            <ElTable v-else :data="data.summaries">
              <ElTableColumn label="策略" min-width="151" fixed>
                <template #default="{ row }">{{ strategy(row.strategy) }}</template>
              </ElTableColumn>
              <ElTableColumn label="计分 / 回退 / 失败" width="148">
                <template #default="{ row }">{{ row.measured }} / {{ row.fallback }} / {{ row.failed }}</template>
              </ElTableColumn>
              <ElTableColumn label="通过率" width="85">
                <template #default="{ row }">
                  <b>{{ percent(row.passRate) }}</b>
                </template>
              </ElTableColumn>
              <ElTableColumn label="Recall@5" width="95">
                <template #default="{ row }">{{ percent(row.recall) }}</template>
              </ElTableColumn>
              <ElTableColumn label="MRR@5" width="86">
                <template #default="{ row }">{{ row.mrr?.toFixed(3) ?? '—' }}</template>
              </ElTableColumn>
              <ElTableColumn label="引用精度" width="93">
                <template #default="{ row }">{{ percent(row.citationPrecision) }}</template>
              </ElTableColumn>
              <ElTableColumn label="拒答正确率" width="104">
                <template #default="{ row }">{{ percent(row.refusalAccuracy) }}</template>
              </ElTableColumn>
              <ElTableColumn label="平均耗时" width="112">
                <template #default="{ row }">{{ duration(row.averageMs) }}</template>
              </ElTableColumn>
              <ElTableColumn label="P95 耗时" width="112">
                <template #default="{ row }">{{ duration(row.p95Ms) }}</template>
              </ElTableColumn>
            </ElTable>
            <small v-if="!comparison">
              回退和执行失败单独统计。可计分样例数不同时请逐题核对。召回和排名只统计标注了片段的题，拒答正确率只统计预期拒答题。无有效数据时显示
              —。
            </small>
          </section>
          <section v-if="breakdown.length || issue" class="section stack">
            <div class="row">
              <h2>失败原因分析</h2>
              <ElButton v-if="issue" link type="primary" @click="filterIssue('')">清除筛选</ElButton>
            </div>
            <div class="actions">
              <ElButton
                v-for="group in breakdown"
                :key="group.key"
                :type="issue === group.key ? 'primary' : 'default'"
                :aria-pressed="issue === group.key"
                @click="filterIssue(group.key)"
              >
                {{ issues[group.key] }} · {{ group.count }}
              </ElButton>
              <ElButton
                v-if="regressions.size"
                type="danger"
                :plain="issue !== 'regression'"
                @click="filterIssue('regression')"
              >
                开启后转为未通过 · {{ regressions.size }}
              </ElButton>
              <ElButton v-if="risks.size" type="warning" :plain="issue !== 'risk'" @click="filterIssue('risk')">
                疑似经验干扰 · {{ risks.size }}
              </ElButton>
            </div>
            <small>
              统计未通过、执行失败和回退的运行次数。点击筛选，展开问题查看判定依据。
              <template v-if="comparison">
                保留同题的另一组。关闭时通过、开启后命中经验且未通过的有效配对会额外标记，需人工核对原因。
              </template>
            </small>
          </section>
          <section v-if="!isAgent" class="section stack">
            <div class="row">
              <h2>逐题结果 · {{ rows.length }}</h2>
              <ElCheckbox v-model="onlyProblems" @change="filterIssue('')">
                {{ comparison ? '只看有问题的配对' : '只看未通过、回退和失败' }}
              </ElCheckbox>
            </div>
            <ElTable
              :data="rows.slice((page - 1) * size, page * size)"
              row-key="position"
              empty-text="暂无符合条件的结果"
              @expand-change="expand"
            >
              <ElTableColumn type="expand" width="40">
                <template #default="{ row }">
                  <div class="answer">
                    <p v-if="stage(row)">
                      判定依据 · {{ row.score.diagnosis?.reason || '历史记录缺少判定信息，请查看追踪。' }}
                    </p>
                    <p v-if="risks.has(row.position)">疑似经验干扰 · 对照组通过，请比较两组的实际检索词和采纳原句。</p>
                    <p v-if="row.example.context.length">上文 · {{ row.example.context.join(' → ') }}</p>
                    <p>预期 · {{ row.example.abstain ? '资料不足' : row.example.expectedAnswer || '仅校验引用' }}</p>
                    <p v-for="id in row.example.expectedChunkIds" :key="id">
                      预期引用 ·
                      <RouterLink v-if="sources[id]" class="link" :to="sourceLink(sources[id])">
                        {{ sourceLabel(sources[id]) }}
                      </RouterLink>
                      <span v-else>{{ id }}</span>
                    </p>
                    <p v-if="comparison">
                      输入 / 输出 Token · {{ row.inputTokens ?? '—' }} / {{ row.outputTokens ?? '—' }}
                    </p>
                    <p>实际 · {{ state(row.score.status) }} · {{ row.answer || '无回答' }}</p>
                    <p v-if="row.score.answerMatch !== null">
                      预期短语 · {{ row.score.answerMatch ? '命中' : '未命中' }}
                    </p>
                    <p v-if="row.score.recall !== null">
                      Recall@5 · {{ percent(row.score.recall) }} · RR@5 · {{ row.score.reciprocalRank.toFixed(3) }} ·
                      正确引用 / 实际引用 · {{ row.score.correctCitations }} / {{ row.score.citations }}
                    </p>
                  </div>
                </template>
              </ElTableColumn>
              <ElTableColumn label="问题" min-width="170">
                <template #default="{ row }">
                  <div>{{ row.example.question }}</div>
                  <small v-if="stage(row)">{{ issueName(row) }}</small>
                  <ElTag v-if="risks.has(row.position)" type="warning" size="small">疑似经验干扰</ElTag>
                </template>
              </ElTableColumn>
              <ElTableColumn v-if="comparison" label="经验辅助" min-width="132">
                <template #default="{ row }">
                  {{ row.assisted ? '开启 · 命中 ' + row.experienceHits + ' 条' : '关闭' }}
                </template>
              </ElTableColumn>
              <ElTableColumn v-else label="策略" min-width="132">
                <template #default="{ row }">{{ strategy(row.strategy) }}</template>
              </ElTableColumn>
              <ElTableColumn label="结果" width="104">
                <template #default="{ row }">
                  <ElTag
                    :type="
                      row.score.status === 'failed'
                        ? 'danger'
                        : row.score.fallback
                          ? 'info'
                          : row.score.passed
                            ? 'success'
                            : 'warning'
                    "
                  >
                    {{ verdict(row) }}
                  </ElTag>
                </template>
              </ElTableColumn>
              <ElTableColumn label="耗时" width="100">
                <template #default="{ row }">{{ duration(row.score.durationMs) }}</template>
              </ElTableColumn>
              <ElTableColumn label="运行" width="96" fixed="right">
                <template #default="{ row }">
                  <ElButton type="primary" link @click="drawer?.open(row.runId)">查看追踪</ElButton>
                </template>
              </ElTableColumn>
            </ElTable>
            <ElPagination
              v-if="rows.length > size"
              v-model:current-page="page"
              :page-size="size"
              :total="rows.length"
              layout="prev, pager, next"
            />
          </section>
        </div>
        <ElEmpty v-else-if="!current" class="section" description="选择数据集，开始第一次评测" />
      </div>
      <RunDrawer ref="drawer" />
      <AgentBenchmark
        v-if="agentTasks"
        :initial="agentTasks"
        :dataset="agentTasks.length ? data?.job.datasetId : undefined"
        @started="started"
        @close="agentTasks = undefined"
      />
      <ElDialog v-model="show" title="新建评测任务" width="min(540px,94vw)" :close-on-click-modal="false">
        <div class="stack">
          <ElSelect v-if="datasets.length" v-model="selection" aria-label="数据集">
            <ElOption v-for="d in datasets" :key="d.id" :value="d.id" :label="d.name + ' · ' + d.count + ' 条'" />
          </ElSelect>
          <RouterLink v-else :to="{ name: 'quality_datasets', query: scopeQuery() }" class="link">
            请先创建评测数据集
          </RouterLink>
          <ElCheckboxGroup v-model="modes">
            <ElCheckbox v-for="(label, mode) in strategies" :key="mode" :value="mode">{{ label }}</ElCheckbox>
          </ElCheckboxGroup>
          <ElCheckbox v-model="compare">对比经验辅助开启和关闭</ElCheckbox>
          <small v-if="compare">
            每种策略对同一道题运行两次。请先准备已建索引的个人经验，当前评测集和同题来源的经验会被排除。
          </small>
          <p>
            共 {{ count }} 条样例 × {{ modes.length }} 种策略{{ compare ? ' × 2 组' : '' }}，预计执行
            {{ count * modes.length * (compare ? 2 : 1) }} 次问答。任务在后台运行，会占用模型资源。
          </p>
        </div>
        <template #footer>
          <ElButton type="primary" :loading="submitting" :disabled="!count || !modes.length" @click="submit">
            启动评测
          </ElButton>
        </template>
      </ElDialog>
    </div>
  </main>
</template>

<style scoped>
.strategy-filter {
  width: 210px;
}
.answer {
  padding: 12px 22px;
  line-height: 1.9;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  background: var(--el-fill-color-lighter);
}
</style>
