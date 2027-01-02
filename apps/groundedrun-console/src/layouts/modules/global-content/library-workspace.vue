<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ApiError, beginPage, bindLibrary } from '@/service/api/local';
import { createLibrary, listLibraries, resolveLibrary } from '@/service/api/libraries';
import type { Library } from '@/service/api/libraries';
import { displayName, listSpaces, listTenants } from '@/service/api/tenants';
import type { Tenant, Workspace } from '@/service/api/tenants';
import { useAuthStore } from '@/store/modules/auth';
import TenantCosts from '@/components/tracing/tenant-costs.vue';
import TraceExplorer from '@/components/tracing/trace-explorer.vue';
import McpServers from './mcp-servers.vue';
import WorkspaceModels from './workspace-models.vue';
import ManagementAudit from './management-audit.vue';
import ScopeManagement from './scope-management.vue';
import type { Panel } from './scope-management.vue';

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const user = computed(() => auth.userInfo.userId);
const tenants = shallowRef<Tenant[]>([]);
const spaces = shallowRef<Workspace[]>([]);
const libraries = shallowRef<Library[]>([]);
const tenant = computed(() => tenants.value.find(item => item.id === String(route.query.tenantId).toLowerCase()));
const space = computed(() => spaces.value.find(item => item.id === String(route.query.workspaceId).toLowerCase()));
const library = computed(() => libraries.value.find(item => item.id === String(route.query.libraryId).toLowerCase()));
const platform = computed(() => auth.userInfo.roles.includes('PLATFORM_ADMIN'));
const tenantAdmin = computed(() => tenant.value?.role === 'TENANT_ADMIN');
const spaceAdmin = computed(() => space.value?.role === 'WORKSPACE_ADMIN');
const labels = { OWNER: '所有者', EDITOR: '编辑', READER: '只读' };
const showModels = ref(false);
const showTraces = ref(false);
const showCosts = ref(false);
const showMcp = ref(false);
const audit = ref<'platform' | 'tenant'>();
const panel = ref<Panel>();
const loading = ref(true);
const error = ref('');
const notice = ref('');
const ready = ref(false);
const idPattern = /^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i;
const directoryEvent = 'groundedrun.directory-change';
let revision = 0;
let signal: AbortSignal;
const viewKey = computed(() =>
  [
    user.value,
    tenant.value?.id,
    tenant.value?.role,
    space.value?.id,
    space.value?.role,
    library.value?.id,
    library.value?.role
  ].join('/')
);
let timer: number | undefined;
let live = true;

const hint = computed(() => {
  if (!tenants.value.length) return '尚未加入可用租户，请联系租户管理员。';
  if (!tenant.value) return '请选择租户，查看已加入的工作空间。';
  if (!spaces.value.length) return '尚未加入可用工作空间，请联系租户管理员。';
  if (!space.value) return '请选择工作空间。';
  if (libraries.value.length) return '请选择知识库后继续。';
  return spaceAdmin.value ? '这个空间还没有你可用的知识库，可以新建一个。' : '暂无可访问的知识库，请联系库所有者。';
});

function resetPage() {
  revision += 1;
  signal = beginPage(live ? user.value : '');
  ready.value = false;
  panel.value = undefined;
  showModels.value = false;
  showMcp.value = false;
  showCosts.value = false;
  showTraces.value = false;
  audit.value = undefined;
  ElMessageBox.close();
  tenants.value = [];
  spaces.value = [];
  libraries.value = [];
}

function choose(tenantId?: string, workspaceId?: string, libraryId?: string) {
  notice.value = '';
  return router.push({ path: route.path, query: { tenantId, workspaceId, libraryId } });
}

function invalid() {
  resetPage();
  notice.value = '所选范围不存在、已停用或无权访问，请重新选择。';
  return router.replace({ path: route.path });
}

function validateId(id: unknown) {
  if (id === undefined) return '';
  if (typeof id !== 'string' || !idPattern.test(id)) throw new ApiError(400, '范围 ID 无效');
  return id.toLowerCase();
}

async function loadDirectory(stale: () => boolean) {
  const t = validateId(route.query.tenantId);
  const w = validateId(route.query.workspaceId);
  const l = validateId(route.query.libraryId);
  if (l && (!t || !w)) {
    const parent = await resolveLibrary(l);
    if (stale()) return undefined;
    if ((t && t !== parent.tenantId) || (w && w !== parent.workspaceId)) throw new ApiError(404, '范围不匹配');
    await router.replace({ path: route.path, query: { ...route.query, ...parent } });
    return undefined;
  }
  if ((!t && w) || (!l && ['documentId', 'versionId', 'chunkId', 'runId', 'dataset'].some(k => k in route.query))) {
    throw new ApiError(400, '范围不完整');
  }
  const organizations = await listTenants();
  if (stale()) return undefined;
  const org = authorized(organizations, t);
  const workspaces = org ? await listSpaces(org.id) : [];
  if (stale()) return undefined;
  const current = authorized(workspaces, w);
  const rows = current ? await listLibraries(t, current.id) : [];
  return { organizations, org, workspaces, current, rows, selected: authorized(rows, l) };
}

function authorized<T extends { id: string }>(rows: T[], id: string) {
  const match = rows.find(item => item.id === id);
  if (id && !match) throw new ApiError(404, '范围不可用');
  return match;
}

function rolesChanged(org?: Tenant, current?: Workspace, selected?: Library) {
  return (
    tenant.value?.role !== org?.role || space.value?.role !== current?.role || library.value?.role !== selected?.role
  );
}

async function refresh() {
  if (!live || !user.value) return;
  revision += 1;
  const version = revision;
  const stale = () => version !== revision || !live;
  try {
    const data = await loadDirectory(stale);
    if (!data || stale()) return;
    const { organizations, org, workspaces, current, rows, selected } = data;
    if (ready.value && rolesChanged(org, current, selected)) {
      resetPage();
    }
    if (org && current && selected) bindLibrary({ tenantId: org.id, workspaceId: current.id, libraryId: selected.id });
    tenants.value = organizations;
    spaces.value = workspaces;
    libraries.value = rows;
    error.value = '';
    loading.value = false;
    ready.value = true;
  } catch (e) {
    if (stale()) return;
    if (e instanceof ApiError && [400, 403, 404].includes(e.status) && Object.keys(route.query).length) {
      await invalid();
      return;
    }
    resetPage();
    loading.value = false;
    error.value = e instanceof Error ? e.message : '加载失败';
  }
}

async function create() {
  const org = tenant.value;
  const current = space.value;
  const page = signal;
  if (!org || !current) return;
  try {
    const { value } = await ElMessageBox.prompt('知识库名称', '新建知识库', {
      inputPattern: /\S/,
      inputErrorMessage: '请输入名称'
    });
    if (page.aborted) return;
    const item = await createLibrary(org.id, current.id, value);
    if (!page.aborted) {
      localStorage.setItem(directoryEvent, crypto.randomUUID());
      await choose(org.id, current.id, item.id);
    }
  } catch (e) {
    if (!page.aborted && e instanceof Error) ElMessage.error(e.message);
  }
}

// Other tabs revalidate their own URL. Never broadcast resource IDs or adopt a sibling tab's selection.
function changed() {
  localStorage.setItem(directoryEvent, crypto.randomUUID());
  refresh();
}
function directoryChanged(event: StorageEvent) {
  if (event.key === directoryEvent && !loading.value) refresh();
}
function recheck() {
  if (!document.hidden && !loading.value) refresh();
}
function expired() {
  resetPage();
  auth.resetStore();
}

watch(
  [user, () => route.name, () => route.query.tenantId, () => route.query.workspaceId, () => route.query.libraryId],
  () => {
    resetPage();
    error.value = '';
    loading.value = true;
    refresh();
  },
  { immediate: true }
);

onMounted(() => {
  window.addEventListener('storage', directoryChanged);
  window.addEventListener('focus', recheck);
  window.addEventListener('pageshow', recheck);
  document.addEventListener('visibilitychange', recheck);
  window.addEventListener('groundedrun:access-changed', recheck);
  window.addEventListener('groundedrun:session-expired', expired);
  timer = window.setInterval(recheck, 30000);
});
onBeforeUnmount(() => {
  live = false;
  resetPage();
  window.clearInterval(timer);
  window.removeEventListener('storage', directoryChanged);
  window.removeEventListener('focus', recheck);
  window.removeEventListener('pageshow', recheck);
  document.removeEventListener('visibilitychange', recheck);
  window.removeEventListener('groundedrun:access-changed', recheck);
  window.removeEventListener('groundedrun:session-expired', expired);
});
</script>

<template>
  <div class="flex-grow bg-layout p-4">
    <section class="scope-bar" aria-label="当前访问范围">
      <div class="pickers">
        <label>
          租户
          <ElSelect
            aria-label="当前租户"
            :model-value="tenant?.id"
            placeholder="选择租户"
            filterable
            :disabled="!ready || !tenants.length"
            @change="choose($event)"
          >
            <ElOption v-for="row in tenants" :key="row.id" :value="row.id" :label="displayName(row, tenants)" />
          </ElSelect>
        </label>
        <label>
          工作空间
          <ElSelect
            aria-label="当前工作空间"
            :model-value="space?.id"
            placeholder="选择工作空间"
            filterable
            :disabled="!ready || !spaces.length"
            @change="choose(tenant?.id, $event)"
          >
            <ElOption v-for="row in spaces" :key="row.id" :value="row.id" :label="displayName(row, spaces)" />
          </ElSelect>
        </label>
        <label>
          知识库
          <ElSelect
            aria-label="当前知识库"
            :model-value="library?.id"
            placeholder="选择知识库"
            filterable
            :disabled="!ready || !libraries.length"
            @change="choose(tenant?.id, space?.id, $event)"
          >
            <ElOption v-for="row in libraries" :key="row.id" :value="row.id" :label="displayName(row, libraries)" />
          </ElSelect>
        </label>
        <ElTag v-if="library" type="info" effect="plain">{{ labels[library.role] }}</ElTag>
        <ElButton v-if="ready && library" plain type="primary" @click="showTraces = true">执行追踪</ElButton>
      </div>
      <div v-if="ready && (platform || tenantAdmin || spaceAdmin || library?.role === 'OWNER')" class="actions">
        <ElButton v-if="platform" text @click="panel = '租户管理'">租户管理</ElButton>
        <ElButton v-if="tenantAdmin" text @click="panel = '租户成员'">租户成员</ElButton>
        <ElButton v-if="tenantAdmin || spaceAdmin" text @click="panel = '工作空间'">工作空间</ElButton>
        <ElButton v-if="spaceAdmin" text @click="panel = '空间成员'">空间成员</ElButton>
        <ElButton v-if="library?.role === 'OWNER'" text @click="panel = '知识库成员'">知识库成员</ElButton>
        <ElButton v-if="spaceAdmin" text @click="showMcp = true">MCP 服务</ElButton>
        <ElButton v-if="spaceAdmin" text @click="showModels = true">模型与用量</ElButton>
        <ElButton v-if="platform" text @click="audit = 'platform'">平台审计</ElButton>
        <ElButton v-if="tenantAdmin" text @click="audit = 'tenant'">租户审计</ElButton>
        <ElButton v-if="tenantAdmin" text @click="showCosts = true">租户成本</ElButton>
        <ElButton v-if="spaceAdmin" type="primary" plain @click="create">新建知识库</ElButton>
      </div>
    </section>
    <TraceExplorer v-if="showTraces && ready && library" :key="library.id" @close="showTraces = false" />
    <TenantCosts
      v-if="showCosts && tenant && tenantAdmin"
      :key="tenant.id"
      :tenant="tenant"
      @close="showCosts = false"
      @revoked="
        showCosts = false;
        refresh();
      "
    />
    <McpServers
      v-if="showMcp && tenant && space && spaceAdmin"
      :tenant="tenant"
      :space="space"
      @close="showMcp = false"
      @revoked="
        showMcp = false;
        refresh();
      "
    />
    <WorkspaceModels
      v-if="showModels && tenant && space && spaceAdmin"
      :tenant="tenant"
      :space="space"
      @close="showModels = false"
      @revoked="
        showModels = false;
        refresh();
      "
    />
    <ManagementAudit
      v-if="audit === 'platform' ? platform : audit === 'tenant' && tenantAdmin"
      :tenant="audit === 'tenant' ? tenant : undefined"
      @close="audit = undefined"
      @revoked="
        audit = undefined;
        refresh();
      "
    />
    <ScopeManagement
      v-if="panel"
      :panel="panel"
      :tenant="tenant"
      :space="space"
      :spaces="spaces"
      :library="library"
      @close="panel = undefined"
      @changed="changed"
    />
    <p v-if="error" role="alert">
      {{ error }}
      <ElButton link @click="refresh">重试</ElButton>
    </p>
    <slot v-else-if="ready && library" v-bind="{ library, viewKey }" />
    <div v-else class="empty" role="status">
      <p v-if="notice" class="mb-2 text-warning">{{ notice }}</p>
      {{ loading ? '正在核对访问范围…' : hint }}
    </div>
  </div>
</template>

<style scoped>
.scope-bar,
.empty {
  padding: 14px 18px;
  margin-bottom: 14px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 10px;
}
.pickers,
.actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}
.pickers label {
  display: flex;
  flex: 1 1 205px;
  align-items: center;
  gap: 10px;
  color: var(--el-text-color-regular);
  white-space: nowrap;
}
.pickers :deep(.el-select) {
  min-width: 0;
}
.actions {
  margin-top: 10px;
  gap: 4px;
}
.actions :deep(.el-button) {
  margin-left: 0;
}
.empty {
  padding-block: 70px;
  color: var(--el-text-color-secondary);
  text-align: center;
}
</style>
