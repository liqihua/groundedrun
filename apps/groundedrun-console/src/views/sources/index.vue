<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { listSources, sourceRuns, startSync, submitSource } from '@/service/api/sources';
import type { KnowledgeSource, SourceForm, SyncRun } from '@/service/api/sources';

const props = defineProps<{ role: string }>();
const owner = computed(() => props.role === 'OWNER');
const sources = ref<KnowledgeSource[]>([]);
const statusLabel = { queued: '等待同步', running: '同步中', success: '同步成功', failed: '同步失败' };
const triggers = { manual: '手动', scheduled: '定时', retry: '重试', recovery: '自动恢复' };
const providers = { github: 'GitHub', yuque: '语雀' };
const records = ref<SyncRun[]>([]);
const selectedId = ref('');
const selected = computed(() => sources.value.find((item) => item.id === selectedId.value));
const showRuns = ref(false);
const showForm = ref(false);
const editing = ref<KnowledgeSource>();
const form = ref<SourceForm>(blank());
const busyId = ref('');
const saving = ref(false);
const testing = ref(false);
const testResult = ref('');
const formError = ref('');
const error = ref('');
const loading = ref(true);
let timer: ReturnType<typeof setTimeout>;
let generation = 0;
let mounted = true;

function blank(): SourceForm {
  return {
    kind: 'github',
    name: '',
    repository: '',
    path: '',
    token: '',
    clearToken: false,
    enabled: true,
    intervalMinutes: 0
  };
}

function busy(source: KnowledgeSource) {
  return source.status === 'queued' || source.status === 'running' || busyId.value === source.id;
}

function describe(cause: unknown) {
  return cause instanceof Error ? cause.message : '请求失败，请重试';
}

function date(value: string | null) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—';
}

async function refresh() {
  clearTimeout(timer);
  if (!mounted || !owner.value) return;
  const turn = ++generation;
  try {
    const [items, history] = await Promise.all([
      listSources(),
      showRuns.value ? sourceRuns(selectedId.value) : Promise.resolve([])
    ]);
    if (turn !== generation) return;
    sources.value = items;
    records.value = history;
    error.value = '';
  } catch (cause) {
    if (turn === generation) error.value = describe(cause);
  } finally {
    if (turn === generation && mounted) {
      loading.value = false;
      const fast = sources.value.some(busy);
      if (fast || sources.value.some((s) => s.nextRunAt)) timer = setTimeout(refresh, fast ? 1600 : 20000);
    }
  }
}

function openEditor(source?: KnowledgeSource) {
  editing.value = source;
  form.value = source
    ? {
        kind: source.kind,
        name: source.name,
        repository: source.repository,
        path: source.path,
        intervalMinutes: source.intervalMinutes,
        enabled: source.enabled,
        token: '',
        clearToken: false
      }
    : blank();
  formError.value = '';
  testResult.value = '';
  showForm.value = true;
}

async function submit(test: boolean) {
  if (saving.value || testing.value) return;
  saving.value = !test;
  testing.value = test;
  formError.value = '';
  testResult.value = '';
  try {
    const result = await submitSource(form.value, editing.value?.id, test);
    if (!mounted) return;
    if (test) {
      testResult.value = `连接成功，找到 ${result.documents} 份可同步文档`;
    } else {
      showForm.value = false;
      ElMessage.success('知识源已保存');
      await refresh();
    }
  } catch (cause) {
    formError.value = describe(cause);
  } finally {
    saving.value = false;
    testing.value = false;
  }
}

function history(source: KnowledgeSource) {
  records.value = [];
  showRuns.value = true;
  selectedId.value = source.id;
  refresh();
}

async function sync(source: KnowledgeSource, retry?: string) {
  if (busyId.value || !source.enabled) return;
  busyId.value = source.id;
  try {
    await startSync(source.id, retry);
    if (!mounted) return;
    if (!showRuns.value) history(source);
    else await refresh();
  } catch (cause) {
    ElMessage.error(describe(cause));
    await refresh();
  } finally {
    busyId.value = '';
  }
}

async function toggle(source: KnowledgeSource) {
  try {
    if (source.enabled)
      await ElMessageBox.confirm(
        '停用后，本库将隐藏此来源的文档及相关历史问答。重新启用并同步后可恢复访问。',
        '停用知识源'
      );
    if (!mounted) return;
    busyId.value = source.id;
    const { kind, name, repository, path, intervalMinutes } = source;
    await submitSource(
      { kind, name, repository, path, intervalMinutes, enabled: !source.enabled, token: '', clearToken: false },
      source.id
    );
    ElMessage.success(source.enabled ? '已停用' : '已启用，请同步以恢复文档访问');
    await refresh();
  } catch (cause) {
    if (cause instanceof Error) ElMessage.error(cause.message);
  } finally {
    busyId.value = '';
  }
}

watch(
  form,
  () => {
    testResult.value = '';
    formError.value = '';
  },
  { deep: true }
);
watch(
  owner,
  (allowed) => {
    generation++;
    clearTimeout(timer);
    if (allowed) refresh();
    else {
      sources.value = [];
      records.value = [];
      showForm.value = showRuns.value = false;
      form.value = blank();
    }
  },
  { immediate: true }
);
onUnmounted(() => {
  mounted = false;
  generation++;
  clearTimeout(timer);
});
</script>

<template>
  <main class="sources">
    <header>
      <h1>知识源管理</h1>
      <ElButton v-if="owner" type="primary" @click="openEditor()">新增知识源</ElButton>
    </header>
    <p v-if="!owner">仅知识库所有者可以配置知识源和查看同步记录。</p>
    <template v-else>
      <p v-if="error" class="error" role="alert">{{ error }} <ElButton link @click="refresh">重试</ElButton></p>
      <section v-loading="loading" class="panel">
        <ElEmpty
          v-if="!sources.length && !loading && !error"
          description="连接 GitHub 仓库或语雀知识库，按需同步文档。"
        />
        <ElTable v-if="sources.length" :data="sources" row-key="id">
          <ElTableColumn label="知识源" min-width="220">
            <template #default="{ row }">
              <strong>{{ row.name }}</strong>
              <small
                >{{ row.kind === 'github' ? 'GitHub' : '语雀' }} · {{ row.repository
                }}{{ row.path ? '/' + row.path : '' }}</small
              >
            </template>
          </ElTableColumn>
          <ElTableColumn prop="documents" label="文档" width="72" />
          <ElTableColumn label="同步计划" min-width="166">
            <template #default="{ row }">
              {{
                !row.enabled ? '已停用' : row.intervalMinutes ? '每 ' + row.intervalMinutes + ' 分钟' : '手动同步'
              }}
              <small v-if="row.nextRunAt">下次 {{ date(row.nextRunAt) }}</small>
            </template>
          </ElTableColumn>
          <ElTableColumn label="最近同步" min-width="160">
            <template #default="{ row }">
              <span :class="{ error: row.status === 'failed' }">{{
                row.status ? statusLabel[row.status as SyncRun['status']] : '尚未同步'
              }}</span>
              <small v-if="row.lastRunAt">{{ date(row.lastRunAt) }}</small>
            </template>
          </ElTableColumn>
          <ElTableColumn label="操作" min-width="260">
            <template #default="{ row }">
              <ElButton link type="primary" :disabled="!row.enabled || busy(row) || !!busyId" @click="sync(row)"
                >立即同步</ElButton
              >
              <ElButton link type="primary" @click="history(row)">同步记录</ElButton>
              <ElButton link :disabled="busy(row)" @click="openEditor(row)">编辑</ElButton>
              <ElButton link :disabled="busy(row) || !!busyId" @click="toggle(row)">{{
                row.enabled ? '停用' : '启用'
              }}</ElButton>
            </template>
          </ElTableColumn>
        </ElTable>
      </section>
      <ElDialog
        v-model="showForm"
        :title="editing ? '编辑知识源' : '新增知识源'"
        width="min(540px, 95vw)"
        :close-on-click-modal="false"
        :show-close="!saving && !testing"
        :close-on-press-escape="!saving && !testing"
        destroy-on-close
        @closed="form.token = ''"
      >
        <ElForm label-position="top" :disabled="saving || testing" @submit.prevent="submit(false)">
          <ElFormItem label="来源类型">
            <ElRadioGroup
              v-model="form.kind"
              :disabled="!!editing"
              @change="
                form.path = '';
                form.token = '';
              "
            >
              <ElRadioButton v-for="(label, kind) in providers" :key="kind" :value="kind">{{
                label
              }}</ElRadioButton>
            </ElRadioGroup>
          </ElFormItem>
          <ElFormItem label="名称" required
            ><ElInput v-model="form.name" aria-label="名称" maxlength="100"
          /></ElFormItem>
          <ElFormItem :label="form.kind === 'github' ? '仓库（默认分支）' : '语雀知识库标识'" required>
            <ElInput
              v-model="form.repository"
              aria-label="仓库标识"
              :placeholder="form.kind === 'github' ? 'owner/repo' : '用户或团队/知识库标识'"
              :disabled="!!editing"
            />
          </ElFormItem>
          <ElFormItem v-if="form.kind === 'github'" label="文件或目录">
            <ElInput
              v-model="form.path"
              aria-label="文件或目录"
              placeholder="例如 docs 或 README.md，留空同步整个仓库"
            />
          </ElFormItem>
          <ElFormItem label="访问令牌" :required="form.kind === 'yuque'">
            <ElInput
              v-model="form.token"
              aria-label="访问令牌"
              type="password"
              autocomplete="new-password"
              :disabled="form.clearToken"
              :placeholder="
                editing?.hasToken
                  ? '已配置，留空保留现有令牌'
                  : form.kind === 'github'
                    ? '公开仓库可留空'
                    : '语雀只读令牌'
              "
            />
            <ElCheckbox
              v-if="editing?.hasToken && form.kind === 'github'"
              v-model="form.clearToken"
              @change="form.token = ''"
              >清除已保存的令牌</ElCheckbox
            >
          </ElFormItem>
          <ElFormItem label="定时同步间隔（分钟）">
            <ElInputNumber
              v-model="form.intervalMinutes"
              aria-label="同步间隔"
              :min="0"
              :max="10080"
              :precision="0"
              controls-position="right"
            />
            <span class="hint">0 表示仅手动同步</span>
          </ElFormItem>
          <p>同步内容对本知识库所有成员可见。请确认所选范围可以共享。</p>
          <p v-if="editing && (editing.path !== form.path || form.token || form.clearToken)">
            保存后将隐藏原有内容，重新同步后恢复可访问的文档。
          </p>
          <p v-if="formError" class="error" role="alert">{{ formError }}</p>
          <p v-if="testResult" role="status">{{ testResult }}</p>
        </ElForm>
        <template #footer>
          <ElButton :disabled="saving || testing" @click="showForm = false">取消</ElButton>
          <ElButton :loading="testing" :disabled="saving" @click="submit(true)">测试连接</ElButton>
          <ElButton type="primary" :loading="saving" :disabled="testing" @click="submit(false)">保存</ElButton>
        </template>
      </ElDialog>
      <ElDrawer v-model="showRuns" :title="(selected?.name || '') + ' · 同步记录'" size="min(680px, 95vw)">
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <ElEmpty v-else-if="!records.length" description="暂无同步记录" />
        <article v-for="run in records" :key="run.id">
          <header>
            <strong :class="{ error: run.status === 'failed' }"
              >{{ statusLabel[run.status] }} · {{ triggers[run.triggerType] }}</strong
            >
            <ElButton
              v-if="selected?.enabled && run.status === 'failed'"
              link
              type="primary"
              :disabled="busy(selected)"
              @click="sync(selected, run.id)"
              >重试同步</ElButton
            >
          </header>
          <small>{{ date(run.createdAt) }} {{ run.requestedBy ? ' · ' + run.requestedBy : '' }}</small>
          <p>
            新增 {{ run.added }}　更新 {{ run.updated }}　跳过 {{ run.skipped }}　隐藏 {{ run.hidden }}　失败
            {{ run.failures }}
          </p>
          <p v-if="run.error" class="error" role="alert">{{ run.error }}</p>
        </article>
      </ElDrawer>
    </template>
  </main>
</template>

<style scoped>
.sources {
  padding: 24px;
  color: var(--el-text-color-primary);
}
header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}
h1 {
  font-size: 26px;
  font-weight: 650;
}
.panel {
  margin-top: 20px;
  min-height: 150px;
  padding: 16px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-light);
  border-radius: 10px;
}
article {
  border-bottom: 1px solid var(--el-border-color-light);
  padding: 16px 0;
}
small,
p {
  display: block;
  margin: 5px 0;
  color: var(--el-text-color-secondary);
  overflow-wrap: anywhere;
}
.hint {
  margin-left: 12px;
  color: var(--el-text-color-secondary);
}
.error {
  color: var(--el-color-danger);
  white-space: pre-wrap;
}
@media (max-width: 640px) {
  .sources {
    padding: 12px 0;
  }
}
</style>
