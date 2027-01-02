<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue';
import { ElMessageBox } from 'element-plus';
import { agentDetail, agentStudio, agentVersion, releaseAgent, saveAgent } from '@/service/api/agent-apps';
import type { AgentDefinition, AgentDetail, ReleaseAction, Studio } from '@/service/api/agent-apps';
import { toolLabel, toolLabels } from '@/service/api/agent';
import type { AgentTool } from '@/service/api/agent';

const props = defineProps<{ tools: AgentTool[]; initial?: string }>();
const emit = defineEmits<{ close: []; debug: [detail: AgentDetail, externalTools: string[]]; changed: [] }>();
const directory = shallowRef<Studio>();
const detail = shallowRef<AgentDetail>();
const edit = ref<AgentDefinition>();
const original = ref('');
const page = ref('edit');
const busy = ref(false);
const error = ref('');
const notice = ref('');
const snapshot = shallowRef<{ number: number; definition: AgentDefinition }>();
let active = true;

const actions = { PUBLISH: '发布', ROLLBACK: '回滚', OFFLINE: '下架' };
const current = computed(() => directory.value?.binding);
const mismatch = computed(
  () => current.value?.model !== edit.value?.model || current.value?.provider !== edit.value?.provider
);
const example = '{{scope}}';
const slot = /\{\{([A-Za-z][A-Za-z0-9_]{0,31})\}\}/g;
const variables = computed(() => [...new Set(Array.from((edit.value?.prompt || '').matchAll(slot), m => m[1]))]);
const invalid = computed(
  () => /\{\{|\}\}/.test((edit.value?.prompt || '').replace(slot, '')) || variables.value.length > 12
);
function render(def: AgentDefinition) {
  return def.prompt.replace(
    slot,
    (raw, name: string) => (Object.hasOwn(def.variables, name) && def.variables[name]) || raw
  );
}
function payload(def: AgentDefinition) {
  return {
    ...def,
    variables: Object.fromEntries(
      variables.value.map(k => [k, Object.hasOwn(def.variables, k) ? def.variables[k] : ''])
    )
  };
}
const changed = computed(() => edit.value && JSON.stringify(payload(edit.value)) !== original.value);
const skills = computed(() => directory.value?.skills || []);
const missingSkills = computed(() => edit.value?.skills?.filter(id => !skills.value.some(s => s.id === id)) || []);
function skillName(id: string) {
  const skill = skills.value.find(s => s.id === id);
  return skill ? [skill.name, `v${skill.version}`].join(' · ') : `版本不可用 · ${id}`;
}
const remote = computed(() => directory.value?.remote || []);
const externalTools = computed(() =>
  remote.value.filter(t => detail.value?.definition.tools.includes(t.alias)).map(t => [t.provider, t.name].join(' / '))
);
const enabled = computed(
  () => new Set([...props.tools.filter(t => t.enabled).map(t => t.name), ...remote.value.map(t => t.alias)])
);
const unavailable = computed(() => edit.value?.tools.filter(t => t.startsWith('mcp_') && !enabled.value.has(t)) || []);
const valid = computed(() => {
  const def = edit.value;
  return (
    def &&
    def.name.trim() &&
    def.prompt.trim() &&
    !invalid.value &&
    !mismatch.value &&
    !missingSkills.value.length &&
    (def.skills?.length || 0) <= 8 &&
    def.tools.length &&
    def.tools.length <= 12 &&
    def.tools.every(t => enabled.value.has(t)) &&
    variables.value.every(k => Object.hasOwn(def.variables, k) && def.variables[k].trim()) &&
    render(def).length <= 6000
  );
});
const runnable = computed(() => valid.value && !changed.value && detail.value && current.value?.enabled);
const comparison = computed(() =>
  snapshot.value && detail.value
    ? [
        { label: '已保存草稿', number: detail.value.draft, definition: detail.value.definition },
        { label: '历史版本', ...snapshot.value }
      ]
    : []
);
function clone(def: AgentDefinition) {
  return { ...def, skills: [...(def.skills || [])], tools: [...def.tools], variables: { ...def.variables } };
}
function display(data?: AgentDetail) {
  page.value = 'edit';
  snapshot.value = undefined;
  detail.value = data;
  edit.value = data
    ? clone(data.definition)
    : {
        name: '',
        provider: current.value?.provider || '',
        model: current.value?.model || '',
        skills: [],
        tools: enabled.value.has('listDocuments') ? ['listDocuments'] : [],
        prompt: '根据用户任务调用 listDocuments，查询{{scope}}文档，列出最近文档时 keyword 传空字符串。',
        variables: { scope: '当前知识库的' }
      };
  original.value = JSON.stringify(payload(edit.value));
}

async function perform(action: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  notice.value = '';
  error.value = '';
  try {
    await action();
  } catch (e) {
    error.value = e instanceof Error ? e.message : '请求失败，请重试';
  } finally {
    busy.value = false;
  }
}
async function confirm(message: string) {
  try {
    await ElMessageBox.confirm(message, '确认操作', { confirmButtonText: '确认', cancelButtonText: '取消' });
    return active;
  } catch {
    return false;
  }
}
function open(id?: string, initial = false) {
  return perform(async () => {
    if (changed.value && !(await confirm('未保存的修改将丢失，确定继续吗？'))) return;
    const data = await agentStudio();
    if (!active) return;
    const target = id || (initial ? data.apps[0]?.id : undefined);
    const result = target ? await agentDetail(target) : undefined;
    directory.value = data;
    display(result);
  });
}
async function close(done: () => void) {
  if (!busy.value && (!changed.value || (await confirm('关闭将丢弃未保存的修改，确定继续吗？')))) done();
}
function bind() {
  if (edit.value && current.value) {
    edit.value.model = current.value.model;
    edit.value.provider = current.value.provider;
  }
}
async function update(data: AgentDetail, message: string) {
  if (!active) return;
  display(data);
  notice.value = message;
  emit('changed');
  directory.value = await agentStudio();
}
function save() {
  return perform(async () => {
    if (!edit.value || !valid.value || !changed.value) return;
    const result = await saveAgent(payload(edit.value), detail.value);
    await update(result, `已保存草稿 v${result.draft}，线上版本保持不变。`);
  });
}
function release(action: ReleaseAction, version: number | null) {
  return perform(async () => {
    const app = detail.value;
    if (!app || changed.value) return;
    const info =
      action === 'OFFLINE'
        ? '下架后成员将无法运行该 Agent。'
        : `${actions[action]}到 v${version}，对本库有工具权限的成员生效。`;
    if (!(await confirm(`${info} 先前发布版本的在途任务将停止交付，该版本下所有成员的个人记忆将被清除。`))) return;
    const result = await releaseAgent(app, action, version);
    await update(result, version ? `已上线 v${version}。` : '已下架，版本历史已保留。');
  });
}
function compare(number: number) {
  return perform(async () => {
    if (detail.value) snapshot.value = { number, definition: await agentVersion(detail.value.id, number) };
  });
}
function reuse() {
  if (snapshot.value && !changed.value) {
    edit.value = clone(snapshot.value.definition);
    page.value = 'edit';
    notice.value = '已载入历史配置，保存后生成新草稿。';
  }
}
onMounted(() => open(props.initial, true));
onBeforeUnmount(() => {
  active = false;
});
</script>

<template>
  <ElDrawer
    :model-value="true"
    title="Agent 与 Prompt 管理"
    size="min(910px, 100vw)"
    append-to-body
    :before-close="close"
    @closed="emit('close')"
  >
    <div class="studio">
      <div class="row">
        <ElSelect
          :model-value="detail?.id"
          class="app-select"
          placeholder="新建 Agent"
          :disabled="busy"
          @change="open($event)"
        >
          <ElOption
            v-for="app in directory?.apps"
            :key="app.id"
            :value="app.id"
            :label="app.name + ' · ' + (app.live ? '线上 v' + app.live : '未上线')"
          />
        </ElSelect>
        <ElButton :disabled="busy" @click="open()">新建 Agent</ElButton>
        <ElButton :disabled="busy" @click="open(detail?.id)">重新加载</ElButton>
      </div>
      <ElAlert v-if="error" type="error" :title="error" :closable="false" />
      <ElAlert v-if="notice" type="success" :title="notice" :closable="false" />
      <template v-if="edit && directory">
        <div class="row">
          <strong>{{ directory.library }}</strong>
          <ElTag v-if="detail" type="info">草稿 v{{ detail.draft }}</ElTag>
          <ElTag :type="detail?.live ? 'success' : 'info'">
            {{ detail?.live ? '线上 v' + detail.live : '未上线' }}
          </ElTag>
          <span v-if="changed">有未保存的修改</span>
        </div>
        <ElTabs v-model="page">
          <ElTabPane name="edit" label="编辑配置">
            <ElForm label-position="top" :disabled="busy" @submit.prevent="save">
              <div class="columns">
                <ElFormItem label="Agent 名称">
                  <ElInput v-model="edit.name" maxlength="64" placeholder="例如 文档巡检助手" />
                </ElFormItem>
                <ElFormItem label="绑定工作空间模型">
                  <strong>{{ edit.provider }} / {{ edit.model }}</strong>
                  <ElButton v-if="mismatch" type="primary" link @click="bind">
                    改绑 {{ current?.provider }} / {{ current?.model }}
                  </ElButton>
                  <span v-else-if="!current?.enabled">（已停用）</span>
                </ElFormItem>
              </div>
              <ElFormItem label="内置只读工具">
                <ElCheckboxGroup v-model="edit.tools">
                  <ElCheckbox
                    v-for="tool in tools"
                    :key="tool.name"
                    :value="tool.name"
                    :disabled="!tool.enabled && !edit.tools.includes(tool.name)"
                  >
                    {{ toolLabels[tool.name] }}{{ tool.enabled ? '' : '（已停用）' }}
                  </ElCheckbox>
                </ElCheckboxGroup>
              </ElFormItem>
              <p>只使用本库中已启用的工具。若绑定了检查知识源同步，只有库所有者可运行。</p>
              <ElFormItem v-if="remote.length || unavailable.length" label="MCP 只读工具">
                <ElCheckboxGroup v-model="edit.tools">
                  <ElCheckbox v-for="tool in remote" :key="tool.alias" :value="tool.alias" :title="tool.description">
                    {{ tool.provider }} / {{ tool.name }} ·
                    {{ tool.role === 'OWNER' ? '仅所有者' : tool.role === 'EDITOR' ? '编辑及以上' : '全部成员' }}
                  </ElCheckbox>
                  <ElCheckbox v-for="alias in unavailable" :key="alias" :value="alias">
                    {{ toolLabel(alias) }}（不可用，请取消勾选）
                  </ElCheckbox>
                </ElCheckboxGroup>
              </ElFormItem>
              <p v-if="remote.length || unavailable.length">
                共可绑定 1 至 12 个工具。模型选择的参数会发送给外部服务。仅返回文本供用户查看。
              </p>
              <details v-for="tool in remote.filter(t => edit?.tools.includes(t.alias))" :key="tool.alias">
                <summary>{{ tool.name }} 的说明与调用名称</summary>
                <p>{{ tool.description }}</p>
                <code>{{ tool.alias }}</code>
              </details>
              <ElFormItem v-if="skills.length || missingSkills.length" label="按需加载技能">
                <ElCheckboxGroup v-model="edit.skills" :max="8">
                  <ElCheckbox v-for="skill in skills" :key="skill.id" :value="skill.id" :title="skill.description">
                    {{ skillName(skill.id) }} ·
                    {{ skill.role === 'OWNER' ? '仅所有者' : skill.role === 'EDITOR' ? '编辑及以上' : '全部成员' }}
                  </ElCheckbox>
                  <ElCheckbox v-for="id in missingSkills" :key="id" :value="id">
                    {{ skillName(id) }}（请取消勾选）
                  </ElCheckbox>
                </ElCheckboxGroup>
                <p>最多绑定 8 个版本，运行人须满足全部绑定的权限。任务命中技能名或关键词时，最多加载两个技能。</p>
                <p v-for="s in skills.filter(item => edit?.skills?.includes(item.id))" :key="s.id">
                  {{ s.name }} · {{ s.description }} · 触发词 {{ s.keywords.join('、') || '仅技能名' }}
                </p>
              </ElFormItem>
              <ElFormItem label="系统提示词（Prompt）">
                <ElInput
                  v-model="edit.prompt"
                  type="textarea"
                  :rows="5"
                  maxlength="4000"
                  show-word-limit
                  placeholder="说明任务目标、工具选择和使用条件"
                />
              </ElFormItem>
              <p>
                以双花括号插入变量，例如
                <code>{{ example }}</code>
                。变量值随版本保存。用户任务单独发送，请勿在配置里填写密钥。
              </p>
              <ElAlert
                v-if="invalid"
                title="最多 12 个变量，名称以英文字母开头，限 32 位字母、数字或下划线。"
                type="warning"
                :closable="false"
              />
              <div v-else class="columns">
                <ElFormItem v-for="key in variables" :key="key" :label="'变量 · ' + key">
                  <ElInput
                    :model-value="Object.hasOwn(edit.variables, key) ? edit.variables[key] : ''"
                    maxlength="256"
                    placeholder="填写变量值"
                    @update:model-value="edit.variables[key] = $event"
                  />
                </ElFormItem>
              </div>
              <details>
                <summary>预览提示词 · {{ render(edit).length }} / 6000</summary>
                <pre>{{ render(edit) }}</pre>
              </details>
              <p>调试会实际调用模型和选中的工具，计入空间用量。报告只展示服务端核实的工具结果。</p>
              <div class="row">
                <ElButton type="primary" :disabled="!valid || !changed" @click="save">保存草稿</ElButton>
                <ElButton :disabled="!runnable" @click="detail && emit('debug', detail, externalTools)">
                  调试草稿
                </ElButton>
                <ElButton
                  type="success"
                  plain
                  :disabled="!runnable || detail?.draft === detail?.live"
                  @click="detail && release('PUBLISH', detail.draft)"
                >
                  发布版本
                </ElButton>
                <ElButton v-if="detail?.live" type="danger" plain :disabled="changed" @click="release('OFFLINE', null)">
                  下架
                </ElButton>
              </div>
            </ElForm>
          </ElTabPane>
          <ElTabPane name="history" label="版本对比" :disabled="!detail">
            <div v-for="v in detail?.versions" :key="v.number" class="row entry">
              <strong>v{{ v.number }}</strong>
              <span>{{ v.author }} · {{ new Date(v.createdAt).toLocaleString() }}</span>
              <ElTag v-if="detail?.live === v.number" type="success">线上</ElTag>
              <span v-else>{{ v.published ? '曾发布' : '未发布' }}</span>
              <ElButton :disabled="busy" @click="compare(v.number)">对比 v{{ v.number }}</ElButton>
              <ElButton
                v-if="v.published && detail?.live !== v.number"
                :disabled="busy || changed"
                @click="release('ROLLBACK', v.number)"
              >
                回滚到 v{{ v.number }}
              </ElButton>
            </div>
            <div v-if="comparison.length" class="columns">
              <div v-for="v in comparison" :key="v.label" class="compare">
                <strong>{{ v.label }} v{{ v.number }} · {{ v.definition.name }}</strong>
                <p>
                  {{ v.definition.provider }} / {{ v.definition.model }} ·
                  {{ v.definition.tools.map(toolLabel).join('、') }}
                </p>
                <p v-if="v.definition.skills?.length">技能 {{ v.definition.skills.map(skillName).join('、') }}</p>
                <pre>{{ v.definition.prompt }}</pre>
                <pre>{{ render(v.definition) }}</pre>
              </div>
            </div>
            <ElButton v-if="snapshot" :disabled="busy || changed" @click="reuse">载入历史配置到编辑区</ElButton>
          </ElTabPane>
          <ElTabPane name="releases" label="发布记录" :disabled="!detail">
            <ElEmpty v-if="!detail?.releases.length" description="暂无发布记录" />
            <div v-for="(r, i) in detail?.releases" :key="i" class="row entry">
              <strong>{{ actions[r.action] }} {{ r.version ? 'v' + r.version : '' }}</strong>
              <span>{{ r.actor }} · {{ new Date(r.createdAt).toLocaleString() }}</span>
            </div>
          </ElTabPane>
        </ElTabs>
      </template>
    </div>
  </ElDrawer>
</template>

<style scoped>
.app-select {
  max-width: 360px;
}
.studio {
  color: var(--el-text-color-primary);
  overflow-wrap: anywhere;
}
.row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin: 12px 0;
}
.row :deep(.el-button) {
  margin: 0;
}
.columns {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 290px), 1fr));
  gap: 0 20px;
}
.entry {
  padding: 8px 0;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
p {
  color: var(--el-text-color-secondary);
  margin: 4px 0 14px;
  line-height: 1.65;
}
summary {
  cursor: pointer;
  margin-bottom: 14px;
  color: var(--el-color-primary);
}
pre,
.compare {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  background: var(--el-fill-color-light);
  padding: 14px;
  border-radius: 8px;
  margin: 8px 0 14px;
}
.compare pre {
  padding: 0;
}
</style>
