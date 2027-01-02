<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { listMembers, removeMember, saveMember, transferLibrary } from '@/service/api/libraries';
import type { Library, Member } from '@/service/api/libraries';
import { ApiError, scopeQuery } from '@/service/api/local';
import * as api from '@/service/api/tenants';
import type {
  Organization,
  SpaceEntry,
  SpaceMember,
  Tenant,
  TenantMember,
  TenantRole,
  Workspace,
  WorkspaceRole
} from '@/service/api/tenants';
import { useAuthStore } from '@/store/modules/auth';

export type Panel = '租户管理' | '租户成员' | '工作空间' | '空间成员' | '知识库成员';
const props = defineProps<{
  panel: Panel;
  tenant?: Tenant;
  space?: Workspace;
  spaces: Workspace[];
  library?: Library;
}>();
const emit = defineEmits<{ close: []; changed: [] }>();
const auth = useAuthStore();
const tenant = props.tenant?.id || '';
const workspace = props.space?.id || '';
const selected = props.library ? scopeQuery() : undefined;
const tenantAdmin = props.tenant?.role === 'TENANT_ADMIN';
const organizations = ref<Organization[]>([]);
const directory = ref<SpaceEntry[]>([]);
const people = ref<TenantMember[]>([]);
const team = ref<SpaceMember[]>([]);
const readers = ref<Member[]>([]);
const name = ref('');
const username = ref('');
const tenantRole = ref<TenantRole>('TENANT_MEMBER');
const spaceRole = ref<WorkspaceRole>('WORKSPACE_MEMBER');
const role = ref<'READER' | 'EDITOR'>('READER');
const busy = ref(false);
const error = ref('');
const creating = computed(() => props.panel === '租户管理' || props.panel === '工作空间');
const canAdd = computed(() => {
  if (props.panel === '租户管理') return auth.userInfo.multiTenant;
  if (props.panel === '工作空间') return tenantAdmin;
  return true;
});
const context = computed(() => {
  if (props.panel === '租户管理') return '平台管理';
  const path = [props.tenant?.name];
  if (props.panel === '空间成员' || props.panel === '知识库成员') path.push(props.space?.name);
  if (props.panel === '知识库成员') path.push(props.library?.name);
  return path.join(' / ');
});
const help: Record<Panel, string> = {
  租户管理: '创建租户时，首任管理员同时管理默认工作空间。追加管理员不会授予内容权限。',
  租户成员: '添加已注册账号。加入租户后仍需分别加入工作空间、知识库。',
  工作空间: '空间管理员可以改名。归档后保留成员与文档，恢复后原授权继续有效。',
  空间成员: '添加本租户成员。移除时会一并撤销该空间的所有知识库权限。',
  知识库成员: '仅为当前知识库授权。移交后，原所有者将变为编辑。'
};
let live = true;

async function load() {
  switch (props.panel) {
    case '租户管理':
      organizations.value = await api.allTenants();
      break;
    case '租户成员':
      people.value = await api.tenantMembers(tenant);
      break;
    case '工作空间':
      directory.value = tenantAdmin
        ? await api.spaceDirectory(tenant)
        : props.spaces.filter(s => s.role === 'WORKSPACE_ADMIN').map(s => ({ ...s, archived: false }));
      break;
    case '空间成员':
      team.value = await api.listSpaceMembers(tenant, workspace);
      break;
    case '知识库成员':
      if (selected) readers.value = await listMembers(selected);
      break;
    default:
      break;
  }
}

async function run(action?: () => Promise<unknown>, confirmation?: string) {
  if (busy.value || !live) return;
  busy.value = true;
  error.value = '';
  try {
    if (confirmation)
      await ElMessageBox.confirm(confirmation, '确认操作', {
        type: 'warning',
        confirmButtonText: '确认',
        cancelButtonText: '取消'
      });
    if (action && live) {
      await action();
      if (!live) return;
      name.value = '';
      username.value = '';
      ElMessage.success('操作成功');
      emit('changed');
    }
    if (live) await load();
  } catch (e) {
    if (!live || !(e instanceof Error)) return;
    if (e instanceof ApiError && [403, 404].includes(e.status)) emit('changed');
    error.value = e.message;
  } finally {
    busy.value = false;
  }
}

function add() {
  const target = username.value.trim();
  const title = name.value.trim();
  switch (props.panel) {
    case '租户管理':
      return run(() => api.createTenant(title, target));
    case '工作空间':
      return run(() => api.createSpace(tenant, title, target));
    case '租户成员':
      return run(() => api.joinTenant(tenant, target, tenantRole.value));
    case '空间成员':
      return run(() => api.grantSpace(tenant, workspace, { username: target, role: spaceRole.value }));
    case '知识库成员': {
      if (selected) return run(() => saveMember(selected, { username: target, role: role.value }));
      break;
    }
    default:
      break;
  }
  return undefined;
}

async function prompt(title: string, label: string, apply: (value: string) => Promise<unknown>) {
  try {
    const { value } = await ElMessageBox.prompt(label, title, {
      inputPattern: /\S/,
      inputErrorMessage: '请输入有效内容',
      confirmButtonText: '保存',
      cancelButtonText: '取消'
    });
    if (live) await run(() => apply(value.trim()));
  } catch {
    // Dismissed before submission.
  }
}

function canRename(id: string) {
  return props.spaces.some(row => row.id === id && row.role === 'WORKSPACE_ADMIN');
}

function close() {
  live = false;
  emit('close');
}

onMounted(() => run());
onBeforeUnmount(() => {
  live = false;
});
</script>

<template>
  <ElDrawer
    :model-value="true"
    :title="panel"
    size="min(630px, 100vw)"
    append-to-body
    :close-on-click-modal="false"
    @close="close"
  >
    <section class="management">
      <h3>{{ context }}</h3>
      <p class="tip">{{ help[panel] }}</p>
      <form v-if="canAdd" class="add" @submit.prevent="add">
        <ElInput
          v-if="creating"
          v-model="name"
          maxlength="120"
          :placeholder="panel === '租户管理' ? '租户名称' : '工作空间名称'"
        />
        <ElInput v-model="username" maxlength="64" :placeholder="creating ? '首任管理员用户名' : '成员用户名'" />
        <ElSelect v-if="panel === '租户成员'" v-model="tenantRole" aria-label="租户角色">
          <ElOption label="普通成员" value="TENANT_MEMBER" />
          <ElOption label="租户管理员" value="TENANT_ADMIN" />
        </ElSelect>
        <ElSelect v-if="panel === '空间成员' && tenantAdmin" v-model="spaceRole" aria-label="空间角色">
          <ElOption label="普通成员" value="WORKSPACE_MEMBER" />
          <ElOption label="空间管理员" value="WORKSPACE_ADMIN" />
        </ElSelect>
        <ElSelect v-if="panel === '知识库成员'" v-model="role" aria-label="知识库角色">
          <ElOption label="只读" value="READER" />
          <ElOption label="编辑" value="EDITOR" />
        </ElSelect>
        <ElButton
          native-type="submit"
          type="primary"
          :loading="busy"
          :disabled="!username.trim() || (creating && !name.trim())"
        >
          {{ creating ? '创建' : '保存成员' }}
        </ElButton>
      </form>
      <p v-else-if="panel === '租户管理'" class="tip">兼容模式下不可新建租户。</p>
      <p v-if="error" role="alert">
        {{ error }}
        <ElButton link @click="run()">重试加载</ElButton>
      </p>
      <ul v-loading="busy">
        <li v-for="row in organizations" :key="row.id">
          <div>
            {{ api.displayName(row, organizations) }}
            <small>{{ row.active ? '已启用' : '已停用' }}</small>
          </div>
          <div>
            <ElButton
              v-if="row.active"
              link
              type="primary"
              @click="prompt('委派租户管理员', '已注册用户名', value => api.appoint(row.id, value))"
            >
              委派管理员
            </ElButton>
            <ElButton
              link
              :type="row.active ? 'danger' : 'primary'"
              @click="
                run(
                  () => api.setTenantState(row.id, !row.active),
                  `确认${row.active ? '停用' : '启用'}租户「${api.displayName(row, organizations)}」？`
                )
              "
            >
              {{ row.active ? '停用' : '启用' }}
            </ElButton>
          </div>
        </li>
        <li v-for="row in directory" :key="row.id">
          <div>
            {{ api.displayName(row, directory) }}
            <small>{{ row.archived ? '已归档' : '使用中' }}</small>
          </div>
          <div>
            <ElButton
              v-if="!row.archived && canRename(row.id)"
              link
              type="primary"
              @click="prompt('工作空间改名', '工作空间名称', value => api.renameSpace(tenant, row.id, value))"
            >
              改名
            </ElButton>
            <ElButton
              v-if="!row.archived && tenantAdmin"
              link
              type="primary"
              @click="
                prompt('指定空间管理员', '租户成员用户名', value =>
                  api.grantSpace(tenant, row.id, { username: value, role: 'WORKSPACE_ADMIN' })
                )
              "
            >
              指定管理员
            </ElButton>
            <ElButton
              v-if="tenantAdmin"
              link
              :type="row.archived ? 'primary' : 'danger'"
              @click="
                run(
                  () => api.archiveSpace(tenant, row.id, !row.archived),
                  `确认${row.archived ? '恢复' : '归档'}空间「${api.displayName(row, directory)}」？`
                )
              "
            >
              {{ row.archived ? '恢复' : '归档' }}
            </ElButton>
          </div>
        </li>
        <li v-for="m in people" :key="m.username">
          <div>
            {{ m.username }}
            <small>{{ m.role === 'TENANT_ADMIN' ? '租户管理员' : '普通成员' }}</small>
          </div>
          <div>
            <ElButton
              link
              type="primary"
              @click="
                run(
                  () =>
                    api.changeTenantRole(
                      tenant,
                      m.username,
                      m.role === 'TENANT_ADMIN' ? 'TENANT_MEMBER' : 'TENANT_ADMIN'
                    ),
                  `调整「${m.username}」的租户角色？`
                )
              "
            >
              {{ m.role === 'TENANT_ADMIN' ? '改为成员' : '设为管理员' }}
            </ElButton>
            <ElButton
              link
              type="danger"
              @click="run(() => api.leaveTenant(tenant, m.username), `移除「${m.username}」及其在本租户的全部授权？`)"
            >
              移除
            </ElButton>
          </div>
        </li>
        <li v-for="m in team" :key="m.username">
          <div>
            {{ m.username }}
            <small>{{ m.role === 'WORKSPACE_ADMIN' ? '空间管理员' : '普通成员' }}</small>
          </div>
          <div>
            <ElButton
              v-if="tenantAdmin"
              link
              type="primary"
              @click="
                run(
                  () =>
                    api.grantSpace(tenant, workspace, {
                      username: m.username,
                      role: m.role === 'WORKSPACE_ADMIN' ? 'WORKSPACE_MEMBER' : 'WORKSPACE_ADMIN'
                    }),
                  `调整「${m.username}」的空间角色？`
                )
              "
            >
              {{ m.role === 'WORKSPACE_ADMIN' ? '改为成员' : '设为管理员' }}
            </ElButton>
            <ElButton
              v-if="tenantAdmin || m.role !== 'WORKSPACE_ADMIN'"
              link
              type="danger"
              @click="
                run(
                  () => api.leaveSpace(tenant, workspace, m.username),
                  `移除「${m.username}」及其在本空间的全部库授权？`
                )
              "
            >
              移除
            </ElButton>
          </div>
        </li>
        <li v-for="m in readers" :key="m.username">
          <div>
            {{ m.username }}
            <small>{{ { OWNER: '所有者', READER: '只读', EDITOR: '编辑' }[m.role] }}</small>
          </div>
          <div v-if="m.role !== 'OWNER' && selected">
            <ElButton
              link
              type="primary"
              @click="
                run(() => transferLibrary(selected!, m.username), `将本库移交给「${m.username}」？你会变为编辑。`)
              "
            >
              移交
            </ElButton>
            <ElButton
              link
              type="danger"
              @click="run(() => removeMember(selected!, m.username), `从本库移除「${m.username}」？`)"
            >
              移除
            </ElButton>
          </div>
        </li>
      </ul>
    </section>
  </ElDrawer>
</template>

<style scoped>
.management {
  overflow-wrap: anywhere;
}
.management h3 {
  font-size: 16px;
  font-weight: 600;
}
.tip,
small {
  display: block;
  color: var(--el-text-color-secondary);
  line-height: 1.6;
}
.tip {
  margin: 8px 0 18px;
}
.add {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 20px;
}
.add :deep(.el-input),
.add :deep(.el-select) {
  flex: 1 1 145px;
}
ul {
  min-height: 52px;
}
li {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 14px 0;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
[role='alert'] {
  color: var(--el-color-danger);
}
</style>
