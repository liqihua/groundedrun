<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import {
  categories,
  experienceList,
  experienceSources,
  extractExperience,
  indexStates,
  kinds,
  retryExperience,
  states
} from '@/service/api/experience';
import type { Entry, Page, Source } from '@/service/api/experience';
import { dateTime } from '@/service/api/quality';
import { problem } from '@/service/api/evaluation';
import { scopeQuery } from '@/service/api/local';
import RunDrawer from '@/components/quality/run-drawer.vue';
import ExperiencePanel from '@/components/quality/experience-panel.vue';
import ExperiencePreview from '@/components/quality/experience-preview.vue';
import ExperienceSource from '@/components/quality/experience-source.vue';
import '@/components/quality/evaluation.css';

const route = useRoute();
const router = useRouter();
const run = ref(typeof route.query.runId === 'string' ? route.query.runId : '');
const tab = ref(run.value ? 'sources' : 'entries');
const panel = ref<InstanceType<typeof ExperiencePanel>>();
const preview = ref(false);
const retrying = ref('');
const drawer = ref<InstanceType<typeof RunDrawer>>();
const sources = shallowRef<Page<Source>>({ items: [], total: 0 });
const entries = shallowRef<Page<Entry>>({ items: [], total: 0 });
const total = computed(() => (tab.value === 'sources' ? sources.value.total : entries.value.total));
const filters = ref({ q: '', category: '', state: '' });
const kind = ref('');
const error = ref('');
const loading = ref(false);
const extracting = ref('');
const page = ref(1);
let serial = 0;
let mounted = false;
let refreshTimer: number | undefined;
const maxPolls = 12;
const color = { pending: 'warning', enabled: 'success', disabled: 'info' } as const;
function stateColor(value: keyof typeof color) {
  return color[value];
}
function stateName(value: keyof typeof states) {
  return states[value];
}
function categoryName(value: keyof typeof categories) {
  return categories[value];
}
function originName(item: Entry) {
  return item.source ? kinds[item.source.ref.kind] : '手动新增';
}
function indexName(item: Entry) {
  return indexStates[item.indexState];
}
async function retry(item: Entry) {
  if (retrying.value) return;
  retrying.value = item.id;
  try {
    await retryExperience(item);
    if (mounted) await load(page.value);
  } catch (e) {
    if (mounted) ElMessage.error(problem(e));
  } finally {
    retrying.value = '';
  }
}
function sourceKey(item: Source) {
  return item.ref.runId + item.ref.kind;
}

async function load(next = 1, polls = maxPolls) {
  window.clearTimeout(refreshTimer);
  serial += 1;
  const id = serial;
  error.value = '';
  loading.value = polls === maxPolls;
  page.value = next;
  try {
    if (tab.value === 'sources') {
      const data = await experienceSources(next, kind.value, run.value);
      if (id === serial) sources.value = data;
    } else {
      const data = await experienceList(next, filters.value);
      if (id !== serial) return;
      entries.value = data;
      if (polls > 0 && data.items.some(item => item.indexState === 'pending')) {
        refreshTimer = window.setTimeout(() => load(next, polls - 1), 2500);
      }
    }
    if (id === serial && next > 1 && total.value <= (next - 1) * 20) await load(next - 1);
  } catch (e) {
    if (id === serial) {
      error.value = problem(e);
      entries.value = { items: [], total: 0 };
      sources.value = { items: [], total: 0 };
    }
  } finally {
    if (id === serial) loading.value = false;
  }
}
function clearRun() {
  if (!run.value) return;
  run.value = '';
  router.replace({ name: 'quality_experience', query: scopeQuery() });
}
function allSources() {
  clearRun();
  kind.value = '';
  load();
}
function changed(item?: Entry) {
  clearRun();
  tab.value = 'entries';
  if (item) filters.value = { q: '', category: '', state: '' };
  load(item ? 1 : page.value);
}
async function extract(item: Source) {
  if (extracting.value) return;
  extracting.value = sourceKey(item);
  const current = scopeQuery().libraryId;
  try {
    const saved = await extractExperience(item.ref);
    if (!mounted || scopeQuery().libraryId !== current) return;
    ElMessage.success('已提取候选经验，请人工核对');
    changed(saved);
    await panel.value?.open(saved.id);
  } catch (e) {
    if (mounted) ElMessage.error(problem(e));
  } finally {
    extracting.value = '';
  }
}
onMounted(() => {
  mounted = true;
  load();
});
onBeforeUnmount(() => {
  mounted = false;
  window.clearTimeout(refreshTimer);
  serial += 1;
});
</script>

<template>
  <main class="evaluation">
    <div class="stack">
      <header class="row">
        <div>
          <h1>经验管理</h1>
          <small>仅本人可见。审核通过后自动建索引，可在问答工作台开启「经验辅助」。</small>
        </div>
        <div class="actions">
          <ElButton @click="load(page)">刷新</ElButton>
          <ElButton @click="preview = true">召回预览</ElButton>
          <ElButton type="primary" @click="panel?.create()">新增经验</ElButton>
        </div>
      </header>
      <section class="section stack">
        <ElRadioGroup v-model="tab" :disabled="Boolean(extracting)" @change="load()">
          <ElRadioButton value="entries">我的经验</ElRadioButton>
          <ElRadioButton value="sources">从运行提取</ElRadioButton>
        </ElRadioGroup>
        <ElAlert v-if="error" type="error" :title="error" :closable="false" />
        <template v-if="tab === 'entries'">
          <div class="row">
            <div class="actions filters">
              <ElInput
                v-model="filters.q"
                class="search"
                clearable
                maxlength="100"
                placeholder="搜索名称、场景或做法"
                @keyup.enter="load()"
                @clear="load()"
              />
              <ElSelect
                v-model="filters.category"
                aria-label="筛选分类"
                placeholder="全部分类"
                class="filter"
                @change="load()"
              >
                <ElOption label="全部分类" value="" />
                <ElOption v-for="(label, key) in categories" :key="key" :value="key" :label="label" />
              </ElSelect>
              <ElSelect
                v-model="filters.state"
                aria-label="筛选状态"
                placeholder="全部状态"
                class="filter"
                @change="load()"
              >
                <ElOption label="全部状态" value="" />
                <ElOption v-for="(label, key) in states" :key="key" :value="key" :label="label" />
              </ElSelect>
              <ElButton type="primary" plain @click="load()">查询</ElButton>
            </div>
            <small>共 {{ entries.total }} 条</small>
          </div>
          <ElTable v-loading="loading" :data="entries.items" empty-text="暂无匹配经验，可手动新增或从运行提取">
            <ElTableColumn align="left" label="经验名称与场景" min-width="230">
              <template #default="{ row }">
                <button class="link name" @click="panel?.open(row.id)">{{ row.current.content.name }}</button>
                <small class="clamp">{{ row.current.content.scenario }}</small>
              </template>
            </ElTableColumn>
            <ElTableColumn label="分类" min-width="126">
              <template #default="{ row }">{{ categoryName(row.current.content.category) }}</template>
            </ElTableColumn>
            <ElTableColumn label="来源" min-width="132">
              <template #default="{ row }">
                {{ originName(row) }}
                <small>{{ row.model || '人工编写' }}</small>
              </template>
            </ElTableColumn>
            <ElTableColumn label="状态" min-width="110">
              <template #default="{ row }">
                <ElTag :type="stateColor(row.current.state)">{{ stateName(row.current.state) }}</ElTag>
              </template>
            </ElTableColumn>
            <ElTableColumn label="召回状态" min-width="130">
              <template #default="{ row }">
                {{ indexName(row) }}
                <ElButton
                  v-if="row.indexState === 'failed'"
                  type="primary"
                  link
                  :loading="retrying === row.id"
                  @click="retry(row)"
                >
                  重试
                </ElButton>
                <small>{{ row.backend }} · {{ row.useCount }} 次</small>
              </template>
            </ElTableColumn>
            <ElTableColumn label="最近更新" min-width="170">
              <template #default="{ row }">
                {{ dateTime(row.current.createdAt) }}
                <small>v{{ row.current.version }}</small>
              </template>
            </ElTableColumn>
            <ElTableColumn label="操作" width="96" fixed="right">
              <template #default="{ row }">
                <ElButton type="primary" link @click="panel?.open(row.id)">
                  {{ row.current.state === 'pending' ? '查看审核' : '详情' }}
                </ElButton>
              </template>
            </ElTableColumn>
          </ElTable>
        </template>
        <template v-else>
          <div class="row">
            <div class="actions">
              <ElSelect v-model="kind" class="filter" aria-label="来源类型" placeholder="全部来源" @change="load()">
                <ElOption label="全部来源" value="" />
                <ElOption v-for="(label, key) in kinds" :key="key" :value="key" :label="label" />
              </ElSelect>
              <ElTag v-if="run" closable @close="allSources">仅当前运行</ElTag>
            </div>
            <small>待提取 {{ sources.total }} 条 · 每条来源仅保留一份经验</small>
          </div>
          <small>模型提取会把问题、检索词、纠错信息或策略对比交给配置的聊天模型。生成的候选需要人工审核。</small>
          <div v-loading="loading" class="stack">
            <article v-for="item in sources.items" :key="sourceKey(item)" class="section stack">
              <ExperienceSource :source="item" @trace="drawer?.open($event)" />
              <div class="actions">
                <ElButton type="primary" plain :disabled="Boolean(extracting)" @click="panel?.create(item)">
                  手动提取
                </ElButton>
                <ElButton
                  type="primary"
                  :disabled="Boolean(extracting)"
                  :loading="extracting === sourceKey(item)"
                  @click="extract(item)"
                >
                  模型提取
                </ElButton>
              </div>
            </article>
            <ElEmpty
              v-if="!sources.items.length && !loading"
              description="暂无待提取来源，可从反馈、补充检索和评测对比中积累"
            />
          </div>
        </template>
        <ElPagination
          v-if="total > 20"
          :current-page="page"
          :page-size="20"
          :total="total"
          layout="prev, pager, next"
          @current-change="load"
        />
      </section>
    </div>
    <ExperiencePreview v-model="preview" />
    <ExperiencePanel ref="panel" @changed="changed" @trace="drawer?.open($event)" />
    <RunDrawer ref="drawer" @changed="load(page)" />
  </main>
</template>

<style scoped>
.filter {
  width: 156px;
  max-width: 100%;
}
.search {
  width: 240px;
  max-width: 100%;
}
.filters {
  flex: 1;
  min-width: min(100%, 280px);
}
@media (max-width: 640px) {
  .filters .search {
    width: 100%;
  }
  .filters .filter {
    width: calc(50% - 4px);
  }
}
.clamp {
  max-height: 3.1em;
  overflow: hidden;
  overflow-wrap: anywhere;
}
article.section {
  background: var(--el-fill-color-lighter);
}
</style>
