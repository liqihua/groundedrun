<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, shallowRef } from 'vue';
import { ApiError } from '@/service/api/local';
import { actions, listAudit, results } from '@/service/api/management-audit';
import type { AuditEvent } from '@/service/api/management-audit';
import type { Tenant } from '@/service/api/tenants';

const props = defineProps<{ tenant?: Tenant }>();
const emit = defineEmits<{ close: []; revoked: [] }>();
const targets: Record<string, string> = {
  tenant: '租户',
  workspace: '空间',
  library: '知识库',
  platform_admin: '平台管理员',
  tenant_member: '租户成员',
  workspace_member: '空间成员',
  library_member: '知识库成员',
  workspace_model: '工作空间模型与预算',
  skill: '技能',
  mcp_server: 'MCP 服务',
  mcp_grant: 'MCP 工具授权',
  agent_app: 'Agent 应用',
  agent_tool_change: '工具',
  attempt: '请求范围'
};
const values: Record<string, string> = {
  TENANT_ADMIN: '租户管理员',
  TENANT_MEMBER: '租户成员',
  WORKSPACE_ADMIN: '空间管理员',
  WORKSPACE_MEMBER: '空间成员',
  READER: '只读',
  EDITOR: '编辑',
  OWNER: '所有者',
  ARCHIVED: '已归档',
  ACTIVE: '正常',
  INACTIVE: '停用',
  ENABLED: '开启',
  DISABLED: '关闭'
};
const empty = () => ({
  filterTenant: '',
  filterWorkspace: '',
  filterLibrary: '',
  actor: '',
  action: '',
  result: '',
  requestId: ''
});
const fields = ref(empty());
const range = ref<Date[]>();
const rows = shallowRef<AuditEvent[]>([]);
const busy = ref(false);
const error = ref('');
const cursors = ref(['']);
const next = ref('');
let applied = new URLSearchParams();
let controller: AbortController | undefined;

function label(value: string | null) {
  return value ? values[value] || value : '无';
}

async function load(pages: string[]) {
  controller?.abort();
  controller = new AbortController();
  const { signal } = controller;
  busy.value = true;
  error.value = '';
  rows.value = [];
  next.value = '';
  const query = new URLSearchParams(applied);
  const before = pages.at(-1);
  if (before) query.set('before', before);
  try {
    const data = await listAudit(props.tenant?.id, query, signal);
    if (signal.aborted) return;
    rows.value = data.items;
    cursors.value = pages;
    next.value = data.next || '';
  } catch (e) {
    if (signal.aborted) return;
    if (e instanceof ApiError && [403, 404].includes(e.status)) {
      emit('revoked');
      return;
    }
    error.value = e instanceof ApiError && e.status === 400 ? '请检查账号、时间和 ID 格式' : '审计加载失败，请重新查询';
  } finally {
    if (!signal.aborted) busy.value = false;
  }
}

function search() {
  applied = new URLSearchParams();
  for (const [key, value] of Object.entries(fields.value)) {
    if (value?.trim()) applied.set(key, value.trim());
  }
  if (range.value?.length === 2) {
    applied.set('from', range.value[0].toISOString());
    applied.set('until', range.value[1].toISOString());
  }
  cursors.value = [''];
  load(cursors.value);
}

function reset(requestId = '') {
  fields.value = { ...empty(), requestId };
  range.value = undefined;
  search();
}

onMounted(search);
onBeforeUnmount(() => controller?.abort());
</script>

<template>
  <ElDrawer
    :model-value="true"
    :title="tenant ? '租户审计' : '平台审计'"
    size="min(1080px, 100vw)"
    append-to-body
    @close="emit('close')"
  >
    <section class="audit">
      <p v-if="tenant">当前租户 · {{ tenant.name }}（{{ tenant.id }}）</p>
      <p v-else>显示平台管理操作和无法确认所属租户的请求。租户内的授权记录由该租户管理员查询。</p>
      <form @submit.prevent="search">
        <ElInput v-model="fields.actor" placeholder="操作人账号" clearable />
        <ElSelect v-model="fields.action" placeholder="全部动作" filterable clearable>
          <ElOption v-for="(text, code) in actions" :key="code" :label="text" :value="code" />
        </ElSelect>
        <ElSelect v-model="fields.result" placeholder="全部结果" clearable>
          <ElOption v-for="(text, code) in results" :key="code" :label="text" :value="code" />
        </ElSelect>
        <ElInput v-if="!tenant" v-model="fields.filterTenant" placeholder="租户 ID" clearable />
        <ElInput v-model="fields.filterWorkspace" placeholder="空间 ID" clearable />
        <ElInput v-model="fields.filterLibrary" placeholder="知识库 ID" clearable />
        <ElInput v-model="fields.requestId" placeholder="请求 ID" clearable />
        <ElDatePicker
          v-model="range"
          type="datetimerange"
          start-placeholder="起始时间"
          end-placeholder="结束时间（不含）"
        />
        <div>
          <ElButton type="primary" native-type="submit" :loading="busy">查询</ElButton>
          <ElButton @click="reset()">重置</ElButton>
        </div>
      </form>
      <p v-if="error" role="alert">{{ error }}</p>
      <ElTable v-else v-loading="busy" :data="rows" row-key="id" max-height="57vh" empty-text="没有匹配的审计记录">
        <ElTableColumn type="expand">
          <template #default="{ row }">
            <div class="detail">
              <p>租户 ID {{ row.tenantId || '—' }}</p>
              <p>空间 ID {{ row.workspaceId || '—' }}</p>
              <p>知识库 ID {{ row.libraryId || '—' }}</p>
              <p>
                请求 ID {{ row.requestId }}
                <ElButton link type="primary" @click="reset(row.requestId)">查看同次请求</ElButton>
              </p>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="本地时间 / 操作人" min-width="175">
          <template #default="{ row }">
            {{ new Date(row.occurredAt).toLocaleString() }}
            <br />
            {{ row.actor || (row.action === 'DATABASE' ? '数据库' : '未认证') }}
          </template>
        </ElTableColumn>
        <ElTableColumn label="管理动作" min-width="145">
          <template #default="{ row }">{{ actions[row.action as keyof typeof actions] || row.action }}</template>
        </ElTableColumn>
        <ElTableColumn label="变更目标" min-width="192">
          <template #default="{ row }">
            {{ targets[row.targetType] || row.targetType }}
            <br />
            {{ row.targetId || '—' }}
          </template>
        </ElTableColumn>
        <ElTableColumn label="变更前 → 变更后" min-width="165">
          <template #default="{ row }">
            <span v-if="row.previousValue || row.nextValue">
              {{ label(row.previousValue) }} → {{ label(row.nextValue) }}
            </span>
            <span v-else>—</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="结果" width="110">
          <template #default="{ row }">
            <ElTag :type="row.result === 'SUCCESS' ? 'success' : 'warning'">
              {{ results[row.result as keyof typeof results] }} {{ row.errorStatus }}
            </ElTag>
          </template>
        </ElTableColumn>
      </ElTable>
      <footer>
        <ElButton :disabled="busy || cursors.length === 1" @click="load(cursors.slice(0, -1))">上一页</ElButton>
        第 {{ cursors.length }} 页
        <ElButton :disabled="busy || !next" @click="load([...cursors, next])">下一页</ElButton>
      </footer>
    </section>
  </ElDrawer>
</template>

<style scoped>
.audit {
  overflow-wrap: anywhere;
}
form,
footer {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-block: 16px;
}
form > :deep(.el-input),
form > :deep(.el-select) {
  flex: 1 1 210px;
}
form :deep(.el-date-editor) {
  max-width: 100%;
}
footer {
  justify-content: flex-end;
}
.detail {
  padding: 12px 20px;
  line-height: 1.9;
  background: var(--el-fill-color-lighter);
}
[role='alert'] {
  color: var(--el-color-danger);
}
</style>
