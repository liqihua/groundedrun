<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { armLabel, fetchCenter } from '@/service/api/benchmark';
import type { Center, Task, Trial } from '@/service/api/benchmark';
import { percent, problem } from '@/service/api/evaluation';
import type { Job, Report } from '@/service/api/evaluation';
import { toolLabel } from '@/service/api/agent';
import { money, spend, statusText, timeText } from '@/components/tracing/format';
import AssessmentReview from './assessment-review.vue';
import CostRegression from './cost-regression.vue';

const props = defineProps<{ report: Report; jobs: Job[] }>();
const emit = defineEmits<{ trace: [id: string]; repeat: [tasks: Task[]] }>();
const data = shallowRef<Center>();
const error = ref('');
const tab = ref('summary');
const onlyPending = ref(false);
const arm = ref('');
const page = ref(1);
const size = 15;
const review = shallowRef<Trial>();
const agent = computed(() => props.report.job.strategies.includes('auto'));
const results = computed(() => new Map(props.report.results.map(r => [r.position, r])));
const sample = computed(() => review.value && results.value.get(review.value.position));
const pending = computed(() => data.value?.sides.reduce((n, s) => n + s.pending, 0) || 0);
function canReview(row: Trial) {
  return !row.task && !row.abstain && row.status === 'completed';
}
const rows = computed(() =>
  (data.value?.rows || []).filter(
    row => (!arm.value || row.arm === arm.value) && (!onlyPending.value || (canReview(row) && !row.review))
  )
);
const visible = computed(() => rows.value.slice((page.value - 1) * size, page.value * size));
function outcome(row: Trial) {
  if (row.grade) return row.grade.passed ? '完成' : '未完成';
  if (row.abstain) return row.status === 'insufficient' ? '正确拒答' : '应拒未拒或失败';
  if (row.status === 'insufficient') return '误拒答';
  if (!canReview(row)) return statusText(row.status);
  if (!row.review) return '待复核';
  return row.review.correct ? '回答正确' : '回答有误';
}
let controller: AbortController | undefined;
async function load() {
  controller?.abort();
  controller = new AbortController();
  const { signal } = controller;
  error.value = '';
  try {
    const center = await fetchCenter(props.report.job.id, signal);
    if (!signal.aborted) {
      data.value = center;
      page.value = Math.min(page.value, Math.max(1, Math.ceil(rows.value.length / size)));
    }
  } catch (e) {
    if (!signal.aborted) {
      error.value = problem(e);
      data.value = undefined;
    }
  }
}
watch(
  () => props.report,
  (_, __, cleanup) => {
    load();
    cleanup(() => controller?.abort());
  },
  { immediate: true }
);
watch([onlyPending, arm], () => {
  page.value = 1;
});
function saved() {
  review.value = undefined;
  ElMessage.success('复核已保存');
  load();
}
</script>

<template>
  <section class="section stack center">
    <ElAlert v-if="error" :title="error" type="error" :closable="false" />
    <template v-else-if="data">
      <div class="row">
        <h2>{{ agent ? '多步骤任务完成率' : '检索与回答质量' }}</h2>
        <ElButton v-if="agent && data.tasks.length" @click="emit('repeat', data.tasks)">复用本批任务</ElButton>
        <ElTag v-else-if="pending" type="warning">{{ pending }} 条待复核</ElTag>
      </div>
      <ElTabs v-model="tab">
        <ElTabPane label="指标与用量" name="summary">
          <div v-if="data.sides.length" class="stack">
            <ElTable :data="data.sides" class="scores">
              <ElTableColumn fixed label="评测组" min-width="154">
                <template #default="{ row }">
                  {{ armLabel(row.arm) }}
                  <small>{{ row.count }} 次 · 异常 {{ row.errors }} · 回退 {{ row.fallbacks }}</small>
                </template>
              </ElTableColumn>
              <template v-if="agent">
                <ElTableColumn label="多步骤完成率" min-width="138">
                  <template #default="{ row }">{{ percent(row.completion) }}</template>
                </ElTableColumn>
              </template>
              <template v-else>
                <ElTableColumn min-width="170" label="召回率 @5 / 10 / 20">
                  <template #default="{ row }">
                    {{ percent(row.recall5) }} / {{ percent(row.recall10) }} / {{ percent(row.recall20) }}
                    <small>{{ row.labeled }} 道标注题 · NDCG@10 {{ row.ndcg10?.toFixed(3) ?? '—' }}</small>
                  </template>
                </ElTableColumn>
                <ElTableColumn min-width="178" label="证据完整率">
                  <template #default="{ row }">
                    采纳 {{ percent(row.accepted) }}
                    <small>送审 {{ percent(row.reviewed) }} · 引用 {{ percent(row.cited) }}</small>
                  </template>
                </ElTableColumn>
                <ElTableColumn min-width="113" label="回答正确率">
                  <template #default="{ row }">
                    {{ percent(row.accuracy) }}
                    <small>{{ row.answerable }} 题 · 待审 {{ row.pending }}</small>
                  </template>
                </ElTableColumn>
                <ElTableColumn min-width="112" label="引用准确率">
                  <template #default="{ row }">
                    {{ percent(row.citationAccuracy) }}
                    <small>{{ row.references }} 条引用</small>
                  </template>
                </ElTableColumn>
                <ElTableColumn min-width="117" label="误拒答 / 误答">
                  <template #default="{ row }">
                    {{ row.falseRefusals }} / {{ row.falseAnswers }}
                    <small>应拒答 {{ row.abstentions }} 题</small>
                  </template>
                </ElTableColumn>
              </template>
            </ElTable>
            <small v-if="agent">
              实际工具须全部成功、顺序和数量完全符合预期，并命中各步配置的摘要关键词。澄清和多余调用均计为未完成。
            </small>
            <small v-else>
              召回率按各次检索候选前 K
              条的并集计算。证据完整要求覆盖全部标注片段。正确率按可回答题统计，误拒答计错。引用准确率按人工复核的实际引用统计。未审完、未采集或无分母显示
              —。
            </small>
            <ElTable :data="data.sides">
              <ElTableColumn fixed label="评测组" min-width="154">
                <template #default="{ row }">{{ armLabel(row.arm) }}</template>
              </ElTableColumn>
              <ElTableColumn label="聊天调用 / 拦截" min-width="126">
                <template #default="{ row }">{{ row.totals.calls }} / {{ row.totals.blocked }}</template>
              </ElTableColumn>
              <ElTableColumn label="已知输入 / 输出 Token" min-width="168">
                <template #default="{ row }">{{ row.totals.inputTokens }} / {{ row.totals.outputTokens }}</template>
              </ElTableColumn>
              <ElTableColumn label="向量化次数" min-width="102" prop="totals.embeddings" />
              <ElTableColumn label="已知估算费用" min-width="150">
                <template #default="{ row }">
                  {{ money(row.totals.cost) }}
                  <small v-if="row.totals.unknown">{{ row.totals.unknown }} 条用量或观测不完整</small>
                </template>
              </ElTableColumn>
            </ElTable>
            <small>
              含各组已保存结果中的失败与回退。历史任务缺少证据观测时，费用仅供参考。完整账本以「租户成本」为准。
            </small>
          </div>
          <small v-else>等待可见的评测结果。</small>
        </ElTabPane>
        <ElTabPane :label="agent ? '核对执行步骤' : '逐题复核'" name="trials">
          <div class="stack">
            <div class="actions">
              <ElSelect v-model="arm" class="w-210px" aria-label="评测组">
                <ElOption value="" label="全部评测组" />
                <ElOption v-for="s in data.sides" :key="s.arm" :label="armLabel(s.arm)" :value="s.arm" />
              </ElSelect>
              <ElCheckbox v-if="!agent" v-model="onlyPending">只看待复核</ElCheckbox>
              <small>共 {{ rows.length }} 条</small>
            </div>
            <article v-for="row in visible" :key="row.position" class="trial stack">
              <div class="row">
                <strong>#{{ row.position }} · {{ armLabel(row.arm) }} · {{ outcome(row) }}</strong>
                <div class="actions">
                  <ElButton v-if="!agent" link @click="emit('trace', row.runId)">查看追踪</ElButton>
                  <ElButton v-if="canReview(row)" type="primary" size="small" @click="review = row">
                    {{ row.review ? '修改复核' : '开始复核' }}
                  </ElButton>
                </div>
              </div>
              <p>{{ row.task?.task || results.get(row.position)?.example.question }}</p>
              <template v-if="row.task && row.grade">
                <small>运行状态 · {{ statusText(row.status) }} · {{ row.runId }}</small>
                <p v-for="i in Math.max(row.task.steps.length, row.grade.steps.length)" :key="i">
                  <ElTag :type="row.grade.steps[i - 1]?.matched ? 'success' : 'danger'">步骤 {{ i }}</ElTag>
                  预期 {{ toolLabel(row.task.steps[i - 1]?.tool || '无') }} {{ row.task.steps[i - 1]?.contains }}
                  <template v-if="row.grade.steps[i - 1]">
                    · 实际 {{ toolLabel(row.grade.steps[i - 1].tool) }} ·
                    {{ statusText(row.grade.steps[i - 1].status) }} · {{ row.grade.steps[i - 1].count }} 条结果 ·
                    {{ timeText(row.grade.steps[i - 1].durationMs) }}
                  </template>
                  <template v-else>· 未执行</template>
                </p>
              </template>
              <template v-else>
                <small v-for="t in row.proof?.targets" :key="t.id">
                  片段 {{ t.id }} · 最佳排名 {{ t.rank ?? '未命中' }} · {{ t.reviewed ? '已送审' : '未送审' }} ·
                  {{ t.accepted ? '已采纳' : '未采纳' }} · {{ t.cited ? '已引用' : '未引用' }}
                </small>
                <small v-if="row.review">
                  复核 v{{ row.review.revision }} · 支撑 {{ row.review.supported.filter(Boolean).length }} /
                  {{ row.references }} 条 · {{ row.review.note }}
                </small>
              </template>
              <small>
                聊天 {{ row.usage.calls }} 次 · 已知输入 / 输出 {{ row.usage.inputTokens }} /
                {{ row.usage.outputTokens }} Token · {{ spend(row.usage) }}
              </small>
            </article>
            <ElPagination
              v-if="rows.length > size"
              v-model:current-page="page"
              :page-size="size"
              :total="rows.length"
              layout="prev, pager, next"
            />
          </div>
        </ElTabPane>
        <ElTabPane label="成本与质量回归" name="regression">
          <CostRegression v-if="data.complete" :job="report.job" :jobs="jobs" :center="data" />
          <small v-else>仅可比较已完成且所有结果仍可访问的任务。</small>
        </ElTabPane>
      </ElTabs>
      <AssessmentReview
        v-if="review && sample"
        :job="report.job.id"
        :row="review"
        :result="sample"
        @close="review = undefined"
        @saved="saved"
      />
    </template>
    <small v-else>正在读取评测指标…</small>
  </section>
</template>

<style scoped>
.center :deep(.el-tabs__content) {
  padding-top: 4px;
}
.trial {
  border: 1px solid var(--el-border-color-light);
  border-radius: 10px;
  padding: 14px;
  overflow-wrap: anywhere;
}
.trial.stack {
  gap: 8px;
}
</style>
