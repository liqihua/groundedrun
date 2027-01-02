<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue';
import { ElMessageBox } from 'element-plus';
import { ApiError } from '@/service/api/local';
import type { Tenant, Workspace } from '@/service/api/tenants';
import type { Role } from '@/service/api/libraries';
import { mcpApi } from '@/service/api/mcp';
import type { McpDirectory, McpServer, McpTool } from '@/service/api/mcp';

const props = defineProps<{ tenant: Tenant; space: Workspace }>();
const emit = defineEmits<{ close: []; revoked: [] }>();
const abort = new AbortController();
const api = mcpApi(props.tenant.id, props.space.id, abort.signal);
const directory = shallowRef<McpDirectory>();
const provider = ref('');
const selected = ref('');
const library = ref('');
const role = ref<Role>('OWNER');
const busy = ref(false);
const error = ref('');
const notice = ref('');
const roles: Record<Role, string> = { OWNER: '仅所有者', EDITOR: '编辑及以上', READER: '全部成员' };
const choices = computed(
  () => directory.value?.providers.filter(p => !directory.value?.servers.some(s => s.provider === p.id)) || []
);
const server = computed(() => directory.value?.servers.find(s => s.id === selected.value));
const usable = computed(() => server.value?.tools.filter(t => !t.blocked).length || 0);
function libraryName(id: string) {
  const name = directory.value?.libraries.find(item => item.id === id)?.name;
  return name ? `${name} · ${id.slice(0, 8)}` : id;
}
function update(data: McpDirectory, registration: boolean) {
  directory.value = data;
  if (registration) selected.value = data.servers.find(s => s.provider === provider.value)?.id || '';
  if (!server.value) selected.value = data.servers[0]?.id || '';
  if (!data.libraries.some(l => l.id === library.value)) library.value = data.libraries[0]?.id || '';
  provider.value = choices.value.find(p => p.ready)?.id || '';
}
async function execute(action: () => Promise<McpDirectory | undefined>, message = '', registration = false) {
  if (busy.value) return;
  error.value = '';
  notice.value = '';
  busy.value = true;
  try {
    const data = await action();
    if (abort.signal.aborted || !data) return;
    update(data, registration);
    notice.value = message;
  } catch (e) {
    if (abort.signal.aborted) return;
    if (e instanceof ApiError && e.status === 403) emit('revoked');
    if (e instanceof ApiError && e.status === 404) directory.value = undefined;
    error.value = e instanceof Error ? e.message : '操作失败，请重新加载';
  } finally {
    busy.value = false;
  }
}
function test(s: McpServer) {
  return execute(async () => {
    const probe = await api.test(s);
    notice.value = `连接成功，远端提供 ${probe.tools} 个工具。测试未改变授权。`;
    return undefined;
  });
}
async function remove(s: McpServer) {
  try {
    await ElMessageBox.confirm('移除后将撤销该服务的全部授权，旧版本 Agent 需要重新绑定。', `移除 ${s.provider}`, {
      confirmButtonText: '确认移除',
      cancelButtonText: '取消'
    });
  } catch {
    return;
  }
  if (!abort.signal.aborted) await execute(() => api.remove(s), '服务已移除。');
}
function grant(t: McpTool, id: string, minimum: Role | null) {
  const s = server.value;
  if (!s) return;
  execute(
    () => api.grant(s, t, { libraryId: id, role: minimum }),
    minimum ? '授权已保存。库所有者可在 Agent 配置中绑定工具。' : '已撤销授权。'
  );
}
onMounted(() => execute(api.list));
onBeforeUnmount(() => abort.abort());
</script>

<template>
  <ElDrawer :model-value="true" title="MCP 服务管理" size="min(900px, 100vw)" append-to-body @close="emit('close')">
    <section class="mcp-panel">
      <div class="line">
        <strong>{{ tenant.name }} / {{ space.name }}</strong>
        <ElButton :disabled="busy" @click="execute(api.list)">重新加载</ElButton>
      </div>
      <ElAlert v-if="error" :title="error" type="error" :closable="false" />
      <ElAlert v-if="notice" :title="notice" type="success" :closable="false" />
      <template v-if="directory">
        <h3>注册可信服务</h3>
        <p>部署端维护地址、凭据和只读清单。注册后自动发现工具，默认不授权任何知识库。</p>
        <div v-if="choices.length" class="line">
          <ElSelect v-model="provider" aria-label="可信服务" :disabled="busy">
            <ElOption
              v-for="p in choices"
              :key="p.id"
              :value="p.id"
              :disabled="!p.ready"
              :label="p.id + (p.credential ? (p.ready ? ' · 已绑定凭据' : ' · 缺少凭据') : ' · 免密')"
            />
          </ElSelect>
          <ElButton
            type="primary"
            :disabled="busy || !provider"
            @click="execute(() => api.register(provider), '注册成功，请逐项核对工具权限。', true)"
          >
            注册并发现
          </ElButton>
        </div>
        <p v-else-if="!directory.providers.length">暂无可信地址。请联系部署人员配置 GROUNDEDRUN_MCP_SERVERS。</p>
        <p v-else>已注册当前空间的所有可选服务。</p>
        <template v-if="server">
          <h3>服务与工具</h3>
          <div class="line">
            <ElSelect v-model="selected" aria-label="已注册服务" :disabled="busy">
              <ElOption v-for="s in directory.servers" :key="s.id" :value="s.id" :label="s.provider" />
            </ElSelect>
            <ElTag :type="server.enabled && server.ready ? 'success' : 'info'">
              {{ !server.ready ? '配置不可用' : server.enabled ? '启用中' : '已停用' }}
            </ElTag>
            <ElButton :disabled="busy || !server.ready" @click="test(server)">测试连接</ElButton>
            <ElButton
              :disabled="busy || !server.ready"
              @click="execute(() => api.sync(server!), '工具已刷新，已变化的定义需要重新授权。')"
            >
              刷新工具
            </ElButton>
            <ElButton
              :disabled="busy || (!server.enabled && !server.ready)"
              @click="execute(() => api.toggle(server!), '服务状态已更新。')"
            >
              {{ server.enabled ? '停用服务' : '启用服务' }}
            </ElButton>
            <ElButton v-if="!server.enabled" type="danger" plain :disabled="busy" @click="remove(server)">
              移除服务
            </ElButton>
          </div>
          <p>
            上次发现 {{ new Date(server.syncedAt).toLocaleString() }} · 共 {{ server.tools.length }} 个工具，{{
              usable
            }}
            个可授权。远端名称、说明或参数结构变更后，旧绑定将失效。
          </p>
          <h3>知识库授权</h3>
          <p>请选择当前空间内你已加入的知识库和最低角色。工具参数可能包含用户任务信息，将发送至所选服务。</p>
          <div class="line">
            <ElSelect v-model="library" :disabled="busy" aria-label="授权知识库" placeholder="暂无可选知识库">
              <ElOption v-for="l in directory.libraries" :key="l.id" :value="l.id" :label="libraryName(l.id)" />
            </ElSelect>
            <ElSelect v-model="role" :disabled="busy" aria-label="最低角色">
              <ElOption v-for="(label, key) in roles" :key="key" :value="key" :label="label" />
            </ElSelect>
          </div>
          <article v-for="tool in server.tools" :key="tool.id" class="tool">
            <div class="line">
              <strong>{{ tool.name }}</strong>
              <ElTag v-if="tool.blocked" type="warning">{{ tool.blocked }}</ElTag>
              <ElButton
                v-else
                type="primary"
                plain
                :disabled="busy || !library || !server.enabled || !server.ready"
                @click="grant(tool, library, role)"
              >
                保存授权
              </ElButton>
            </div>
            <p>{{ tool.description || '服务未提供说明' }}</p>
            <details>
              <summary>输入参数与调用名称</summary>
              <code>{{ tool.alias }}</code>
              <pre>{{ JSON.stringify(tool.inputSchema, null, 2) }}</pre>
            </details>
            <div v-for="g in tool.grants" :key="g.libraryId" class="line">
              <span>{{ libraryName(g.libraryId) }} · {{ roles[g.role] }}</span>
              <ElButton link type="danger" :disabled="busy" @click="grant(tool, g.libraryId, null)">撤销授权</ElButton>
            </div>
            <small v-if="!tool.grants.length">尚未授权</small>
          </article>
        </template>
      </template>
    </section>
  </ElDrawer>
</template>

<style scoped>
.mcp-panel {
  color: var(--el-text-color-primary);
  overflow-wrap: anywhere;
}
.line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin: 12px 0;
}
.line :deep(.el-button) {
  margin: 0;
}
.line :deep(.el-select) {
  width: min(265px, 100%);
}
h3 {
  margin-top: 22px;
  font-size: 17px;
  font-weight: 600;
}
p,
small {
  color: var(--el-text-color-secondary);
  line-height: 1.65;
}
.tool {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 10px;
  padding: 4px 16px 12px;
  margin: 14px 0;
}
summary {
  cursor: pointer;
  color: var(--el-color-primary);
  margin: 8px 0;
}
pre {
  background: var(--el-fill-color-light);
  padding: 12px;
  white-space: pre-wrap;
  border-radius: 6px;
}
</style>
