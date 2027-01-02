<script setup lang="ts">
import { computed, reactive, ref, shallowRef, watch } from 'vue';
import { armLabel, compareArms } from '@/service/api/benchmark';
import type { Center, Limits, Regression, Side } from '@/service/api/benchmark';
import type { Job } from '@/service/api/evaluation';
import { percent, problem } from '@/service/api/evaluation';
import { dateTime } from '@/service/api/quality';
import { money } from '@/components/tracing/format';

const props = defineProps<{ job: Job; jobs: Job[]; center: Center }>();
const baselineJob = ref('');
const baseline = ref('');
const candidate = ref('');
const limits = reactive<Limits>({ qualityDrop: 0, tokenGrowth: 10, callGrowth: 10, costGrowth: 10 });
const rules: { key: keyof Limits; label: string }[] = [
  { key: 'qualityDrop', label: '质量最多下降（百分点）' },
  { key: 'costGrowth', label: '费用最多增长（%）' },
  { key: 'tokenGrowth', label: 'Token 最多增长（%）' },
  { key: 'callGrowth', label: '调用最多增长（%）' }
];
const error = ref('');
const result = shallowRef<Regression>();
const busy = ref(false);
const agent = computed(() => props.center.tasks.length > 0);
const options = computed(() =>
  props.jobs.filter(
    j =>
      j.status === 'completed' && j.datasetId === props.job.datasetId && j.strategies.includes('auto') === agent.value
  )
);
const choices = computed(() => props.center.sides.map(s => s.arm));
const baselines = computed(() => {
  const selected = options.value.find(j => j.id === baselineJob.value);
  return (
    selected?.strategies.flatMap(s => (selected.experienceThreshold === null ? [s] : [s, `${s}+experience`])) || []
  );
});
const labels = { passed: '通过', failed: '未通过', inconclusive: '暂不能判定' };
const types = { passed: 'success', failed: 'error', inconclusive: 'warning' } as const;
const same = computed(() => baselineJob.value === props.job.id && baseline.value === candidate.value);
const summary = computed(() => {
  if (!result.value) return [];
  const fields: [string, (s: Side) => string][] = [
    ['聊天调用', s => String(s.totals.calls)],
    ['聊天 Token', s => String(s.totals.inputTokens + s.totals.outputTokens)],
    ['已知费用', s => money(s.totals.cost)]
  ];
  if (agent.value) fields.push(['多步骤完成率', s => percent(s.completion)]);
  else
    fields.push(
      ['Recall@5', s => percent(s.recall5)],
      ['采纳完整率', s => percent(s.accepted)],
      ['引用完整率', s => percent(s.cited)],
      ['回答正确率', s => percent(s.accuracy)],
      ['引用准确率', s => percent(s.citationAccuracy)],
      ['资料不足时错误作答', s => String(s.falseAnswers)]
    );
  const { baseline: a, candidate: b } = result.value;
  return fields.map(([name, display]) => ({ name, left: display(a), right: display(b) }));
});
let serial = 0;
watch(
  () => props.center,
  () => {
    const other = options.value.find(j => j.id !== props.job.id);
    baselineJob.value = choices.value.length > 1 ? props.job.id : other?.id || props.job.id;
    baseline.value = baselines.value[0] || '';
    candidate.value = choices.value.at(-1) || '';
  },
  { immediate: true }
);
watch(baselineJob, () => {
  baseline.value = baselines.value[0] || '';
});
watch([baselineJob, baseline, candidate, limits, () => props.center], () => {
  serial += 1;
  error.value = '';
  result.value = undefined;
  busy.value = false;
});
function download() {
  if (!result.value) return;
  const report = { version: 1, baselineJob: baselineJob.value, candidateJob: props.job.id, limits, ...result.value };
  const file = new Blob([JSON.stringify(report, null, 2)], { type: 'application/json' });
  const link = document.createElement('a');
  link.href = URL.createObjectURL(file);
  link.download = `regression-${props.job.id}.json`;
  link.click();
  window.setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}
async function check() {
  serial += 1;
  const key = serial;
  busy.value = true;
  error.value = '';
  result.value = undefined;
  try {
    const response = await compareArms(props.job.id, {
      baselineJob: baselineJob.value,
      baseline: baseline.value,
      candidate: candidate.value,
      ...limits
    });
    if (key === serial) result.value = response;
  } catch (e) {
    if (key === serial) error.value = problem(e);
  } finally {
    if (key === serial) busy.value = false;
  }
}
</script>

<template>
  <div class="stack regression">
    <small>
      选择同一任务的其他策略，或同一数据集的历史任务。系统核对知识库版本和逐题标注后，按整组总量检查增长。基线为零时，任何正增长都会超限。
    </small>
    <div class="selectors">
      <label>
        基线任务
        <ElSelect v-model="baselineJob" aria-label="基线任务">
          <ElOption
            v-for="j in options"
            :key="j.id"
            :value="j.id"
            :label="j.id === job.id ? '当前任务' : dateTime(j.createdAt) + ' · ' + j.model + ' · ' + j.id.slice(0, 6)"
          />
        </ElSelect>
      </label>
      <label>
        基线组
        <ElSelect v-model="baseline" aria-label="基线组">
          <ElOption v-for="arm in baselines" :key="arm" :label="armLabel(arm)" :value="arm" />
        </ElSelect>
      </label>
      <label>
        候选组 · 当前任务
        <ElSelect v-model="candidate" aria-label="候选组">
          <ElOption v-for="arm in choices" :key="arm" :label="armLabel(arm)" :value="arm" />
        </ElSelect>
      </label>
    </div>
    <div class="selectors">
      <label v-for="rule in rules" :key="rule.key">
        {{ rule.label }}
        <ElInputNumber
          v-model="limits[rule.key]"
          :min="0"
          :max="rule.key === 'qualityDrop' ? 100 : 1000"
          :precision="0"
        />
      </label>
    </div>
    <div class="actions">
      <ElButton type="primary" :disabled="same || !baseline || !candidate" :loading="busy" @click="check">
        执行回归检查
      </ElButton>
      <ElButton v-if="result" @click="download">下载对比报告</ElButton>
      <small v-if="same">请改选其他策略，或再运行一次相同样例作为对照。</small>
    </div>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" />
    <template v-if="result">
      <ElAlert
        :title="'回归检查 · ' + labels[result.status]"
        :description="result.reasons.join('，')"
        :type="types[result.status]"
        :closable="false"
      />
      <ElTable :data="summary">
        <ElTableColumn prop="name" label="指标" min-width="144" />
        <ElTableColumn prop="left" label="基线组" min-width="134" />
        <ElTableColumn prop="right" label="候选组" min-width="134" />
      </ElTable>
      <h2>逐题变化 · 候选减基线</h2>
      <ElTable :data="result.changes" max-height="320">
        <ElTableColumn prop="baselinePosition" label="基线序号" />
        <ElTableColumn prop="position" label="候选序号" />
        <ElTableColumn label="调用变化" prop="calls" />
        <ElTableColumn label="Token 变化">
          <template #default="{ row }">{{ row.tokens ?? '—' }}</template>
        </ElTableColumn>
        <ElTableColumn label="费用变化" min-width="142">
          <template #default="{ row }">{{ money(row.cost) }}</template>
        </ElTableColumn>
        <ElTableColumn label="质量退步">
          <template #default="{ row }"><ElTag v-if="row.regressed" type="danger">是</ElTag></template>
        </ElTableColumn>
      </ElTable>
    </template>
  </div>
</template>

<style scoped>
.selectors {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(175px, 1fr));
  gap: 14px;
}
label {
  display: grid;
  gap: 6px;
  font-size: 13px;
}
.el-input-number {
  width: 100%;
}
</style>
