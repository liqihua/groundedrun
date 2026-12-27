<script setup lang="ts">
import { computed } from 'vue';
import { percent, strategies } from '@/service/api/evaluation';
import type { Comparison, Job } from '@/service/api/evaluation';
import { duration } from '@/service/api/quality';

const props = defineProps<{ comparison: Comparison; job: Job }>();
const total = computed(() => props.job.total / props.job.strategies.length / 2);
type Unit = 'rate' | 'rank' | 'time' | 'tokens';
type Value = number | null;

function display(value: Value, unit: Unit) {
  if (value === null) return '—';
  if (unit === 'rate') return percent(value);
  if (unit === 'time') return duration(value);
  return value.toFixed(unit === 'tokens' ? 1 : 3);
}
function delta(off: Value, on: Value, unit: Unit) {
  if (off === null || on === null) return '—';
  const change = on - off;
  const sign = change > 0 ? '+' : '';
  if (unit === 'rate') return `${sign}${(change * 100).toFixed(1)} 个百分点`;
  if (unit === 'time') return `${sign}${change.toFixed(1)} ms`;
  return `${sign}${display(change, unit)}`;
}
function metric(label: string, [off, on]: [Value, Value], unit: Unit = 'rate') {
  const change = off === null || on === null ? 0 : (on - off) * (unit === 'tokens' || unit === 'time' ? -1 : 1);
  return { label, off: display(off, unit), on: display(on, unit), delta: delta(off, on, unit), change };
}
const metrics = computed(() => {
  const { baseline: off, assisted: on } = props.comparison;
  const a = off.metrics;
  const b = on.metrics;
  return [
    metric('通过率', [a.passRate, b.passRate]),
    metric('检索命中率@5', [off.hitRate, on.hitRate]),
    metric('Recall@5', [a.recall, b.recall]),
    metric('MRR@5', [a.mrr, b.mrr], 'rank'),
    metric('引用精度', [a.citationPrecision, b.citationPrecision]),
    metric('引用完全匹配率', [off.citationMatchRate, on.citationMatchRate]),
    metric('预期短语命中率', [off.answerMatchRate, on.answerMatchRate]),
    metric('拒答正确率', [a.refusalAccuracy, b.refusalAccuracy]),
    metric('平均耗时', [a.averageMs, b.averageMs], 'time'),
    metric('P95 耗时', [a.p95Ms, b.p95Ms], 'time'),
    metric('平均 Token', [off.averageTokens, on.averageTokens], 'tokens')
  ];
});
</script>

<template>
  <div class="stack">
    <small>
      {{ strategies[comparison.strategy] }} · 固定 {{ job.experienceCount }} 条经验 · 相似度阈值
      {{ job.experienceThreshold }}
    </small>
    <div class="counts">
      <div>
        有效配对
        <b>{{ comparison.measured }} / {{ total }}</b>
      </div>
      <div>
        命中经验
        <b>{{ comparison.hits }} / {{ comparison.measured }}</b>
      </div>
      <div>
        转为通过
        <b>{{ comparison.improved }}</b>
      </div>
      <div>
        转为未通过
        <b>{{ comparison.regressed }}</b>
      </div>
    </div>
    <small>
      已排除 {{ comparison.failed }} 对执行失败、{{ comparison.fallback }} 对策略回退。
      仅统计两次运行均完成且可见的配对。未命中经验也计入有效配对。
    </small>
    <ElAlert
      v-if="comparison.measured && !comparison.hits"
      title="有效配对均未命中经验，无法判断经验内容是否有效。"
      type="warning"
      :closable="false"
    />
    <div v-if="comparison.measured" class="scroll">
      <table aria-label="经验辅助开启与关闭的评测指标">
        <thead>
          <tr>
            <th>指标</th>
            <th>关闭</th>
            <th>开启</th>
            <th>变化（开启 − 关闭）</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in metrics" :key="row.label">
            <th scope="row">{{ row.label }}</th>
            <td>{{ row.off }}</td>
            <td>{{ row.on }}</td>
            <td :class="{ better: row.change > 0, worse: row.change < 0 }">{{ row.delta }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <small v-if="comparison.measured">
      平均 Token 合计输入与输出，按两边均有用量记录的 {{ comparison.tokenPairs }} 对计算。无可用分母时显示 —。
      短语匹配不衡量完整语义，耗时受模型预热和负载影响。
    </small>
  </div>
</template>

<style scoped>
.counts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(120px, 1fr));
  gap: 10px;
}
.counts div {
  padding: 10px 14px;
  background: var(--el-fill-color-light);
  border-radius: 8px;
  color: var(--el-text-color-regular);
}
.counts b {
  display: block;
  font-size: 20px;
  color: var(--el-text-color-primary);
}
.scroll {
  overflow-x: auto;
}
table {
  min-width: 490px;
  width: 100%;
  font-variant-numeric: tabular-nums;
  border-collapse: collapse;
  text-align: right;
}
th,
td {
  padding: 7px 10px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  text-align: inherit;
}
th:first-child {
  text-align: left;
}
tbody th {
  font-weight: 400;
}
thead {
  color: var(--el-text-color-secondary);
}
.better {
  color: var(--el-color-success-dark-2);
}
.worse {
  color: var(--el-color-danger);
}
</style>
