<script setup lang="ts">
import { watch } from 'vue';
import type { Dashboard } from '@/service/api/evaluation';
import { useEcharts } from '@/hooks/common/echarts';
import type { ECOption } from '@/hooks/common/echarts';

const props = defineProps<{ days: Dashboard['trend'] }>();
const { domRef, updateOptions } = useEcharts<ECOption>(
  () => ({
    tooltip: { trigger: 'axis' },
    legend: { top: 4, type: 'scroll' },
    grid: { top: 62, left: 46, right: 62, bottom: 28 },
    xAxis: { type: 'category', data: props.days.map(d => d.day.slice(5)) },
    yAxis: [
      { type: 'value', name: '次数', minInterval: 1 },
      { type: 'value', name: 'Token', minInterval: 1, splitLine: { show: false } }
    ],
    color: ['#4078dd', '#eda648', '#e56369', '#16a587', '#ac6ec9', '#748599'],
    series: [
      { type: 'bar', name: '已回答', stack: 'runs', barMaxWidth: 36, data: props.days.map(d => d.answered) },
      { type: 'bar', name: '资料不足', stack: 'runs', data: props.days.map(d => d.insufficient) },
      { type: 'bar', name: '失败', stack: 'runs', data: props.days.map(d => d.failed) },
      { type: 'line', name: '有帮助', data: props.days.map(d => d.helpful) },
      { type: 'line', name: '没有帮助', data: props.days.map(d => d.unhelpful) },
      {
        type: 'line',
        name: 'Token',
        yAxisIndex: 1,
        lineStyle: { type: 'dashed' },
        data: props.days.map(d => d.tokens ?? '-')
      }
    ]
  }),
  { onRender: () => {} }
);
watch(
  () => props.days,
  () => updateOptions((_, factory) => factory())
);
</script>

<template>
  <div ref="domRef" role="img" aria-label="每天的问答结果、反馈与 Token 用量" class="trend"></div>
</template>

<style scoped>
.trend {
  width: 100%;
  height: 270px;
}
</style>
