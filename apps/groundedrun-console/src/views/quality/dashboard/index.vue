<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue';
import { dashboard, percent, problem } from '@/service/api/evaluation';
import type { Dashboard } from '@/service/api/evaluation';
import { duration, reasons, stages, tokens } from '@/service/api/quality';
import QualityTrend from '@/components/quality/quality-trend.vue';
import RunDrawer from '@/components/quality/run-drawer.vue';
import '@/components/quality/evaluation.css';

const days = ref(7);
const loading = ref(false);
const data = shallowRef<Dashboard>();
const drawer = ref<InstanceType<typeof RunDrawer>>();
const error = ref('');
let serial = 0;
async function load() {
  serial += 1;
  const token = serial;
  loading.value = true;
  error.value = '';
  try {
    const value = await dashboard(days.value);
    if (token === serial) data.value = value;
  } catch (e) {
    if (token === serial) {
      data.value = undefined;
      error.value = problem(e);
    }
  } finally {
    if (token === serial) loading.value = false;
  }
}
function ratio(value: number, total: number) {
  return percent(total ? value / total : null);
}
const cards = computed(() => {
  const t = data.value?.totals;
  if (!t) return [];
  return [
    ['问答总数', t.total, `资料不足 ${t.insufficient} · 失败 ${t.failed}`],
    ['回答率', ratio(t.answered, t.total), `已回答 ${t.answered} 次`],
    ['检索命中率', ratio(t.hit, t.searched), `有结果 ${t.hit} / 有检索 ${t.searched}`],
    ['好评率', ratio(t.helpful, t.rated), `有帮助 ${t.helpful} / 已反馈 ${t.rated}`],
    ['平均耗时', duration(t.averageMs), `P95 ${duration(t.p95Ms)}`],
    ['Token 用量', tokens(t), `输入 / 输出 · 回退 ${t.fallback} 次`]
  ];
});
const groups = computed(() => [
  { label: '负面反馈原因', items: data.value?.reasons || [], names: reasons as Record<string, string> },
  { label: '执行失败环节', items: data.value?.failures || [], names: stages }
]);
onMounted(load);
</script>

<template>
  <main v-loading="loading" class="evaluation">
    <div class="stack">
      <header class="row">
        <div>
          <h1>质量看板</h1>
          <small>当前知识库中我已结束的问答，按北京时间统计，排除评测任务。</small>
        </div>
        <div class="actions">
          <ElRadioGroup v-model="days" @change="load">
            <ElRadioButton v-for="n in [7, 30, 90]" :key="n" :value="n">近 {{ n }} 天</ElRadioButton>
          </ElRadioGroup>
          <ElButton @click="load">刷新</ElButton>
        </div>
      </header>
      <ElAlert v-if="error" type="error" :title="error" :closable="false" />
      <template v-if="data">
        <div class="metrics">
          <article v-for="[name, value, description] in cards" :key="name" class="section">
            <span>{{ name }}</span>
            <strong>{{ value }}</strong>
            <small>{{ description }}</small>
          </article>
        </div>
        <section class="section">
          <div class="row">
            <h2>问答与反馈趋势</h2>
            <small>{{ data.from }} 至 {{ data.to }} · 按提问日期归集</small>
          </div>
          <QualityTrend v-if="data.totals.total" :days="data.trend" />
          <ElEmpty v-else description="这段时间暂无问答记录" />
        </section>
        <div class="groups">
          <section v-for="group in groups" :key="group.label" class="section">
            <h2>{{ group.label }}</h2>
            <div v-for="item in group.items" :key="item.name" class="bucket">
              <span>{{ group.names[item.name] || '其他' }}</span>
              <ElProgress
                :percentage="(100 * item.count) / group.items[0].count"
                :show-text="false"
                :stroke-width="8"
              />
              <b>{{ item.count }}</b>
            </div>
            <small v-if="!group.items.length">暂无记录</small>
          </section>
        </div>
        <section class="section">
          <h2>耗时最长的 10 次问答</h2>
          <ElTable :data="data.slow" empty-text="暂无耗时记录">
            <ElTableColumn label="问题" prop="question" min-width="200" show-overflow-tooltip />
            <ElTableColumn label="模型" prop="model" min-width="130" />
            <ElTableColumn label="耗时" width="110">
              <template #default="{ row }">{{ duration(row.durationMs) }}</template>
            </ElTableColumn>
            <ElTableColumn label="运行" width="98" fixed="right">
              <template #default="{ row }">
                <ElButton type="primary" link @click="drawer?.open(row.runId)">查看追踪</ElButton>
              </template>
            </ElTableColumn>
          </ElTable>
          <small>耗时和 Token 只统计已上报的数值。无有效数据时显示 —。</small>
        </section>
      </template>
      <RunDrawer ref="drawer" @changed="load" />
    </div>
  </main>
</template>

<style scoped>
.metrics,
.groups {
  display: grid;
  gap: 12px;
  grid-template-columns: repeat(6, minmax(0, 1fr));
}
.groups {
  grid-template-columns: 1fr 1fr;
}
strong {
  display: block;
  font-size: clamp(18px, 1.55vw, 26px);
  font-weight: 600;
  overflow-wrap: anywhere;
  font-variant-numeric: tabular-nums;
  margin: 8px 0;
}
.bucket {
  display: grid;
  grid-template-columns: minmax(96px, 30%) 1fr 40px;
  gap: 12px;
  align-items: center;
  margin-top: 12px;
}
.bucket b {
  text-align: right;
}
h2 {
  margin-bottom: 10px;
}
@media (max-width: 1450px) {
  .metrics {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
@media (max-width: 820px) {
  .metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .groups {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
