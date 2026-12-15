<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { dateTime, duration, listRuns, ratings, reasons, statuses, tokens } from '@/service/api/quality';
import type { RunSummary } from '@/service/api/quality';
import RunDrawer from './run-drawer.vue';

const props = defineProps<{ feedbackOnly?: boolean }>();
const drawer = ref<InstanceType<typeof RunDrawer>>();
const rows = ref<RunSummary[]>([]);
const total = ref(0);
const page = ref(1);
const size = 20;
const loading = ref(false);
const error = ref('');
const dates = ref<[Date, Date] | null>(null);
const initial = () => ({ q: '', model: '', status: '', feedback: props.feedbackOnly ? 'any' : '' });
const filters = ref(initial());
const colors = { running: 'primary', completed: 'success', insufficient: 'warning', failed: 'danger' } as const;
let generation = 0;

async function load(next = 1) {
  generation += 1;
  const id = generation;
  loading.value = true;
  error.value = '';
  const params: Record<string, string> = { ...filters.value, page: String(next), size: String(size) };
  if (dates.value) {
    const until = new Date(dates.value[1]);
    until.setDate(until.getDate() + 1);
    params.from = dates.value[0].toISOString();
    params.to = until.toISOString();
  }
  try {
    const result = await listRuns(params);
    if (id !== generation) return;
    if (!result.items.length && next > 1) {
      await load(Math.max(1, Math.ceil(result.total / size)));
      return;
    }
    page.value = next;
    rows.value = result.items;
    total.value = result.total;
  } catch (e) {
    if (id !== generation) return;
    rows.value = [];
    total.value = 0;
    error.value = e instanceof Error ? e.message : '运行记录加载失败';
  } finally {
    if (id === generation) loading.value = false;
  }
}

function reset() {
  filters.value = initial();
  dates.value = null;
  load();
}
onMounted(() => load());
</script>

<template>
  <main class="quality">
    <header>
      <div>
        <h1>{{ feedbackOnly ? '用户反馈' : '运行记录' }}</h1>
        <p>
          {{
            feedbackOnly
              ? '查看或修改你在当前知识库提交的回答评价与纠错。'
              : '仅显示你在当前知识库的问答，点击问题可查看执行过程和原文引用。'
          }}
        </p>
      </div>
      <ElButton :loading="loading" @click="load(page)">刷新</ElButton>
    </header>
    <section class="panel">
      <form class="filters" @submit.prevent="load()">
        <ElInput
          v-model="filters.q"
          clearable
          maxlength="512"
          placeholder="搜索问题或 Run ID"
          aria-label="搜索问题或 Run ID"
        />
        <ElInput v-model="filters.model" clearable maxlength="256" placeholder="模型名称" aria-label="模型名称" />
        <ElSelect v-model="filters.status" aria-label="运行状态" placeholder="全部状态">
          <ElOption label="全部状态" value="" />
          <ElOption
            v-for="(label, key) in statuses"
            :key="key"
            :value="key"
            :label="label"
            :disabled="feedbackOnly && (key === 'running' || key === 'failed')"
          />
        </ElSelect>
        <ElSelect v-model="filters.feedback" aria-label="反馈状态" placeholder="全部反馈状态">
          <ElOption v-if="!feedbackOnly" label="全部反馈状态" value="" />
          <ElOption :label="feedbackOnly ? '全部评价' : '已反馈'" value="any" />
          <ElOption v-if="!feedbackOnly" label="未反馈" value="none" />
          <ElOption v-for="(label, key) in ratings" :key="key" :value="key" :label="label" />
        </ElSelect>
        <div class="period">
          <ElDatePicker
            v-model="dates"
            type="daterange"
            start-placeholder="运行开始日期"
            end-placeholder="结束日期"
            range-separator="至"
          />
        </div>
        <div class="buttons">
          <ElButton type="primary" native-type="submit" :loading="loading">查询</ElButton>
          <ElButton @click="reset">重置</ElButton>
        </div>
      </form>
      <ElAlert v-if="error" type="error" :title="error" :closable="false" show-icon />
      <ElTable
        v-else
        v-loading="loading"
        :data="rows"
        row-key="runId"
        :empty-text="loading ? '正在加载…' : '没有符合条件的记录'"
      >
        <ElTableColumn label="问题 / Run ID" min-width="235" align="left">
          <template #default="{ row }">
            <button class="query" type="button" @click="drawer?.open(row.runId)">{{ row.question }}</button>
            <small :title="row.runId">{{ row.runId.slice(0, 8) }} · {{ dateTime(row.createdAt) }}</small>
          </template>
        </ElTableColumn>
        <ElTableColumn prop="model" label="模型" min-width="122" show-overflow-tooltip />
        <ElTableColumn label="状态" width="100">
          <template #default="{ row }">
            <ElTag :type="colors[row.status as RunSummary['status']]" size="small" effect="light">
              {{ statuses[row.status as RunSummary['status']] }}
            </ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn label="总耗时 / 首字耗时" min-width="142">
          <template #default="{ row }">
            {{ duration(row.durationMs) }}
            <small>{{ duration(row.firstTokenMs) }}</small>
          </template>
        </ElTableColumn>
        <ElTableColumn label="Token 输入 / 输出" min-width="148">
          <template #default="{ row }">{{ tokens(row) }}</template>
        </ElTableColumn>
        <ElTableColumn label="用户反馈" min-width="118">
          <template #default="{ row }">
            <span v-if="row.rating" :class="row.rating">{{ ratings[row.rating as keyof typeof ratings] }}</span>
            <span v-else>—</span>
            <small v-if="row.reason">{{ reasons[row.reason as keyof typeof reasons] }}</small>
          </template>
        </ElTableColumn>
        <ElTableColumn label="操作" width="80" fixed="right">
          <template #default="{ row }">
            <ElButton link type="primary" @click="drawer?.open(row.runId)">详情</ElButton>
          </template>
        </ElTableColumn>
      </ElTable>
      <footer>
        <span>共 {{ total }} 条记录</span>
        <ElPagination
          v-if="total > size"
          :current-page="page"
          :page-size="size"
          :total="total"
          :disabled="loading"
          layout="prev, pager, next"
          :pager-count="5"
          @current-change="load"
        />
      </footer>
    </section>
    <RunDrawer ref="drawer" @changed="load(page)" />
  </main>
</template>

<style scoped>
.quality {
  padding: 24px;
  color: var(--el-text-color-primary);
  min-width: 0;
}
header,
footer {
  display: flex;
  align-items: center;
  gap: 12px;
  justify-content: space-between;
  flex-wrap: wrap;
}
h1 {
  font-size: 22px;
  font-weight: 600;
}
p,
footer,
small {
  color: var(--el-text-color-secondary);
  font-size: 13px;
  margin-top: 6px;
}
.panel {
  margin-top: 20px;
  padding: 20px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-light);
  border-radius: 10px;
  min-width: 0;
}
.filters {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 20px;
}
.filters .el-input {
  width: 148px;
}
.filters .el-input:first-child {
  width: 216px;
}
.filters .el-select {
  width: 136px;
}
.period {
  width: 280px;
  max-width: 100%;
}
.period :deep(.el-date-editor) {
  width: 100%;
}
.query {
  background: transparent;
  padding: 0;
  display: -webkit-box;
  overflow: hidden;
  overflow-wrap: anywhere;
  color: var(--el-color-primary);
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  text-align: left;
}
.query:hover {
  text-decoration: underline;
}
small {
  display: block;
  font-size: 12px;
  line-height: 1.5;
}
.helpful {
  color: var(--el-color-success);
}
.unhelpful {
  color: var(--el-color-warning);
}
footer {
  margin-top: 18px;
}
@media (max-width: 720px) {
  .quality,
  .panel {
    padding: 12px;
  }
  .filters .el-input,
  .filters .el-select {
    flex: 1 1 120px;
  }
  .period {
    width: 100%;
  }
}
</style>
