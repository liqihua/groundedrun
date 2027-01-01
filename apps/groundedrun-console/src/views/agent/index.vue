<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { cancelRun, diagnose, listTools, runLabels, setTool, toolLabels } from '@/service/api/agent';
import type { AgentTool, PlanState, TaskPlan, TraceStep } from '@/service/api/agent';
import type { Role } from '@/service/api/libraries';
import AgentTrace from '@/components/agent/agent-trace.vue';
import AgentHistory from '@/components/agent/agent-history.vue';
import IconLockKeyhole from '~icons/lucide/lock-keyhole';
import IconSlidersHorizontal from '~icons/lucide/sliders-horizontal';
import IconSquare from '~icons/lucide/square';
import IconPlay from '~icons/lucide/play';
import IconLoaderCircle from '~icons/lucide/loader-circle';
import IconArrowUpLeft from '~icons/lucide/arrow-up-left';
import IconFiles from '~icons/lucide/files';
import IconFileClock from '~icons/lucide/file-clock';
import IconSearch from '~icons/lucide/search';
import IconCloudCheck from '~icons/lucide/cloud-check';

const props = defineProps<{ role: Role }>();
const history = ref<InstanceType<typeof AgentHistory>>();
const input = ref<HTMLTextAreaElement>();
const tools = ref<AgentTool[]>([]);
const ready = ref(false);
const settings = ref(false);
const changing = ref('');
const configError = ref('');
const task = ref('');
const running = ref(false);
const stopping = ref(false);
const id = ref('');
const steps = ref<TraceStep[]>([]);
const plan = ref<TaskPlan>();
const conditions = {
  PARSE_READY: '解析成功',
  PARSE_FAILED: '解析失败',
  INDEX_READY: '索引就绪',
  INDEX_FAILED: '索引失败'
};
function guardLabel(item: TaskPlan['steps'][number]) {
  if (!item.condition) return '';
  const subject = (target?: number) => (item.targetIndex && target ? `文档 ${target} ` : '');
  if (item.condition === 'ALL' || item.condition === 'ANY') {
    return item.criteria
      ?.map(term => subject(term.target) + conditions[term.condition])
      .join(item.condition === 'ALL' ? '且' : '或');
  }
  const source = plan.value?.steps.find(step => step.stepId === item.requires[0]);
  return subject(source?.targetIndex) + conditions[item.condition];
}

const planStates: Record<PlanState, string> = {
  PENDING: '待执行',
  RUNNING: '执行中',
  SUCCEEDED: '已完成',
  FAILED: '失败',
  SKIPPED: '已跳过',
  WAITING_USER: '待确认'
};
const status = ref('');
const choices = computed(() => {
  if (status.value !== 'clarification' || !plan.value?.steps.some(s => s.dependsOn.includes('listDocuments'))) {
    return [];
  }
  const items = steps.value.find(s => s.tool === 'listDocuments' && s.status === 'ok')?.items;
  return items?.filter(item => 'sourceName' in item) || [];
});
const phase = ref('');
const answer = ref('');
const error = ref('');
const enabled = computed(() => tools.value.filter(t => t.enabled));
const valid = computed(
  () => Boolean(task.value.trim()) && !running.value && !changing.value && enabled.value.length > 0
);
const examples = computed(() => {
  const names = new Set(enabled.value.map(t => t.name));
  return [
    { tool: 'listDocuments', title: '查找文档', icon: IconFiles, text: '列出知识库中最近上传的文档。' },
    {
      tool: 'getDocumentStatus',
      title: '排查版本',
      icon: IconFileClock,
      text: '差旅制度的新版已经上传，为什么查杭州住宿费还是旧标准？'
    },
    {
      tool: 'searchKnowledge',
      title: '验证检索',
      icon: IconSearch,
      text: '检索杭州住宿费，核对命中的文档和版本。'
    },
    {
      tool: 'getSourceSyncStatus',
      title: '检查同步',
      icon: IconCloudCheck,
      text: '在线知识源最近同步得怎么样，有失败的吗？'
    }
  ].filter(item => names.has(item.tool));
});
const messages: Record<string, string> = {
  no_tools: '需要的工具不可用，请检查工具开关或联系知识库所有者。',
  no_tool: '模型没有调用工具。请写明文档名、检索词或需要检查的状态。',
  failed: '排查未完成，请检查工具状态和模型服务后重试。'
};

let stream: AbortController | undefined;
let mounted = true;
let version = 0;

function reason(e: unknown) {
  return e instanceof Error ? e.message : '请求失败，请重试。';
}

async function loadTools() {
  version += 1;
  const ticket = version;
  configError.value = '';
  try {
    const result = await listTools();
    if (version === ticket) {
      tools.value = result;
      ready.value = true;
    }
  } catch (e) {
    if (version === ticket) configError.value = reason(e);
  }
}

async function configure(tool: AgentTool) {
  changing.value = tool.name;
  configError.value = '';
  try {
    await setTool(tool.name, !tool.enabled);
    if (mounted) await loadTools();
  } catch (e) {
    configError.value = reason(e);
  } finally {
    changing.value = '';
  }
}

function openSettings() {
  settings.value = true;
  loadTools();
}

function reset() {
  id.value = '';
  status.value = '';
  answer.value = '';
  error.value = '';
  steps.value = [];
  plan.value = undefined;
}

function fill(text = '') {
  reset();
  task.value = text;
  input.value?.focus();
}

function putStep(step: TraceStep) {
  const index = steps.value.findIndex(s => s.sequence === step.sequence);
  if (index < 0) steps.value.push(step);
  else steps.value[index] = step;
}

function planPhase(data: TaskPlan) {
  return data.steps?.length ? '正在执行计划' : `正在从 ${data.toolCount} 个工具中选择`;
}

async function submit(documentId?: string) {
  if (!valid.value) return;
  reset();
  const controller = new AbortController();
  stream = controller;
  running.value = true;
  phase.value = '正在创建任务';
  status.value = 'running';
  try {
    await diagnose({ task: task.value.trim(), documentId }, controller.signal, event => {
      if (controller.signal.aborted) return;
      switch (event.type) {
        case 'started':
          id.value = event.data.runId;
          phase.value = '正在加载工具';
          break;
        case 'planning_model':
          phase.value = '正在提取排查目标并核验计划';
          break;
        case 'budget_exhausted':
          phase.value = '已停止排查，正在整理已有结果';
          break;
        case 'planning':
          plan.value = event.data;
          phase.value = planPhase(event.data);
          break;
        case 'plan_step': {
          const step = plan.value?.steps.find(item => item.stepId === event.data.stepId);
          if (step) step.state = event.data.state;
          break;
        }
        case 'tool_selected':
          phase.value = `已选择「${toolLabels[event.data.tool]}」`;
          break;
        case 'tool_started':
          phase.value = `正在${toolLabels[event.data.tool]}`;
          putStep({ ...event.data, status: 'running', durationMs: 0, resultCount: 0 });
          break;
        case 'tool_finished':
          putStep(event.data);
          phase.value = '正在判断是否需要继续排查';
          break;
        case 'verifying':
          phase.value = '正在核对计划和结果';
          break;
        case 'repairing':
          phase.value = '正在补执行遗漏的步骤';
          break;
        case 'summarizing':
          phase.value = '正在汇总工具结果';
          break;
        case 'done':
          status.value = event.data.status;
          answer.value = messages[status.value] || event.data.answer;
          if (status.value !== 'cancelled') {
            steps.value = event.data.steps.map(s => ({ ...s, resultCount: s.items.length }));
          }
          break;
        case 'failed':
          status.value = event.data.status;
          error.value = event.data.message;
          break;
        default:
          break;
      }
    });
  } catch (e) {
    if (!controller.signal.aborted) {
      status.value = id.value ? 'disconnected' : 'failed';
      error.value = id.value ? '连接已中断，请在最近任务中查看执行状态。' : reason(e);
    }
  } finally {
    if (!controller.signal.aborted) {
      steps.value = steps.value.filter(step => step.status !== 'running');
      running.value = false;
      history.value?.refresh();
      loadTools();
    }
  }
}

async function stop() {
  if (!id.value || stopping.value) return;
  stopping.value = true;
  const current = id.value;
  try {
    const run = await cancelRun(current);
    if (current === id.value && run.status === 'cancelled') {
      stream?.abort();
      running.value = false;
      status.value = run.status;
      answer.value = '任务已停止。';
      error.value = '';
      steps.value = steps.value.filter(step => step.status !== 'running');
      history.value?.refresh();
    }
  } catch (e) {
    if (id.value === current) error.value = reason(e);
  } finally {
    stopping.value = false;
  }
}

watch(
  () => props.role,
  () => {
    stream?.abort();
    running.value = false;
    reset();
    tools.value = [];
    loadTools();
  }
);
onMounted(loadTools);
onUnmounted(() => {
  mounted = false;
  version += 1;
  stream?.abort();
});
</script>

<template>
  <main class="desk">
    <header class="bar">
      <div class="heading">
        <h1>Agent 工作台</h1>
        <span class="readonly">
          <IconLockKeyhole />
          只读排查
        </span>
      </div>
      <ElButton :disabled="!ready" @click="openSettings">
        <IconSlidersHorizontal class="mr-2" />
        {{ role === 'OWNER' ? '工具管理' : '可用工具' }} · {{ enabled.length }}/{{ tools.length }}
      </ElButton>
    </header>
    <div class="workspace">
      <div class="main">
        <section class="panel composer">
          <div class="bar">
            <label for="agent-task">排查任务</label>
            <ElButton v-if="status && !running" type="primary" link @click="fill()">新任务</ElButton>
          </div>
          <form @submit.prevent="submit()">
            <textarea
              id="agent-task"
              ref="input"
              v-model="task"
              :disabled="running"
              rows="3"
              maxlength="1024"
              placeholder="输入文档名称和需要排查的问题，例如「差旅制度更新后，为什么还会查到旧版本？」"
              @input="status && reset()"
              @keydown.enter.ctrl.prevent="submit()"
              @keydown.enter.meta.prevent="submit()"
            />
            <div class="bar foot">
              <span>
                {{ task.length }} / 1024
                <span class="shortcut">· Ctrl / ⌘ + Enter 提交</span>
              </span>
              <ElButton v-if="running" :loading="stopping" :disabled="!id" type="danger" plain @click="stop">
                <IconSquare class="mr-2" />
                停止任务
              </ElButton>
              <ElButton v-else native-type="submit" type="primary" :disabled="!valid">
                <IconPlay class="mr-2" />
                {{ status ? '重新排查' : '开始排查' }}
              </ElButton>
            </div>
          </form>
          <p v-if="configError && !settings" role="alert">
            {{ configError }}
            <ElButton link @click="loadTools">重试</ElButton>
          </p>
          <p v-else-if="ready && !enabled.length" class="message">
            {{ role === 'OWNER' ? '请在工具管理中启用至少一个工具。' : messages.no_tools }}
          </p>
        </section>
        <section v-if="status" class="panel results" aria-label="排查报告">
          <header class="bar">
            <h2>{{ running ? '正在排查' : '排查结果' }}</h2>
            <span class="badge" :class="status">{{ runLabels[status] || '连接中断' }}</span>
          </header>
          <div v-if="plan?.steps?.length" class="plan">
            <strong v-if="plan.executionMode === 'direct'">直接执行 · 无需聊天模型</strong>
            <strong v-else-if="plan.executionMode === 'planned'">模型规划 · 服务端执行</strong>
            <strong v-else>{{ plan.mode === 'semantic' ? '语义匹配' : 'ReactAgent 执行计划' }}</strong>
            <ol>
              <li v-for="(item, index) in plan.steps" :key="item.stepId">
                <span v-if="index" aria-hidden="true">→</span>
                <template v-if="item.targetIndex">文档 {{ item.targetIndex }} ·</template>
                <template v-if="item.condition">仅当{{ guardLabel(item) }}时</template>
                {{ toolLabels[item.tool] }}
                <small v-if="plan.executionMode !== 'react' && (running || (item.state && item.state !== 'RUNNING'))">
                  {{ planStates[item.state || 'PENDING'] }}
                </small>
              </li>
            </ol>
          </div>
          <p v-if="running" class="phase" role="status">
            <IconLoaderCircle class="animate-spin" />
            {{ phase }}…
          </p>
          <p v-if="error" role="alert">{{ error }}</p>
          <p v-if="answer" class="answer" role="status">{{ answer }}</p>
          <div v-if="choices.length" class="choices">
            <button
              v-for="doc in choices"
              :key="doc.documentId"
              type="button"
              :disabled="!valid"
              @click="submit(doc.documentId)"
            >
              <strong>{{ doc.name }}</strong>
              <span>{{ doc.sourceName || '本地上传' }} · {{ doc.withdrawn ? '已下架' : '在架' }}</span>
              <code>{{ doc.documentId }}</code>
              <span>选择并重新排查</span>
            </button>
          </div>
          <ElButton v-else-if="status === 'clarification'" link type="primary" @click="input?.focus()">
            补充任务信息
          </ElButton>
          <template v-if="steps.length">
            <h3>
              执行过程
              <span>{{ steps.length }} 步</span>
            </h3>
            <AgentTrace :key="id" :steps="steps" />
          </template>
          <p v-if="id" class="run-id">
            运行 ID
            <code>{{ id }}</code>
          </p>
        </section>
        <section v-else-if="examples.length" class="panel examples">
          <h2>从示例开始</h2>
          <div class="templates">
            <button v-for="item in examples" :key="item.tool" @click="fill(item.text)">
              <span class="template-icon"><component :is="item.icon" /></span>
              <span>
                <strong>{{ item.title }}</strong>
                <span>{{ item.text }}</span>
              </span>
              <IconArrowUpLeft />
            </button>
          </div>
        </section>
      </div>
      <AgentHistory ref="history" class="panel" :active="running ? id : ''" />
    </div>
    <ElDrawer
      v-model="settings"
      :title="role === 'OWNER' ? '工具管理' : '可用工具'"
      size="min(460px, 100%)"
      append-to-body
    >
      <p>
        工具仅用于当前知识库的只读排查。{{
          role === 'OWNER' ? '开关对本库所有成员生效。' : '工具开关由知识库所有者管理。'
        }}
      </p>
      <p v-if="configError" role="alert">
        {{ configError }}
        <ElButton link @click="loadTools">刷新</ElButton>
      </p>
      <div v-for="tool in tools" :key="tool.name" class="tool">
        <div class="bar">
          <strong>{{ toolLabels[tool.name] }}</strong>
          <ElSwitch
            v-if="role === 'OWNER'"
            :model-value="tool.enabled"
            :aria-label="toolLabels[tool.name]"
            :loading="changing === tool.name"
            :disabled="running || Boolean(changing)"
            @change="configure(tool)"
          />
          <span v-else>{{ tool.enabled ? '已启用' : '已停用' }}</span>
        </div>
        <code>{{ tool.name }}</code>
        <p>{{ tool.description }}</p>
        <small>
          {{ tool.minimumRole === 'OWNER' ? '仅所有者' : '全部成员' }} · 每次任务最多 {{ tool.maxCallsPerRun }} 次 ·
          超时 {{ tool.timeoutMs / 1000 }} 秒
        </small>
      </div>
    </ElDrawer>
  </main>
</template>

<style scoped>
.desk {
  padding: 20px 0;
  color: var(--el-text-color-primary);
}
.bar,
.heading,
.readonly,
.phase {
  display: flex;
  align-items: center;
  gap: 10px;
}
.bar {
  justify-content: space-between;
  flex-wrap: wrap;
}
h1 {
  font-size: 22px;
  font-weight: 600;
  letter-spacing: -0.4px;
}
h2,
label {
  font-size: 16px;
  font-weight: 600;
}
.readonly {
  gap: 5px;
  font-size: 12px;
  color: var(--el-text-color-regular);
}
.workspace {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(260px, 26%);
  align-items: start;
  gap: 18px;
  margin-top: 17px;
}
.panel {
  background: var(--el-bg-color);
  border-radius: 12px;
  border: 1px solid var(--el-border-color-lighter);
  box-shadow: 0 2px 5px rgb(20 45 90 / 3%);
}
.main {
  min-width: 0;
  display: grid;
  gap: 18px;
}
.main .panel {
  padding: 21px 24px;
  min-width: 0;
}
form {
  margin-top: 14px;
  border-radius: 10px;
  border: 1px solid var(--el-border-color);
  padding: 14px 16px 12px;
  transition:
    box-shadow 0.15s,
    border-color 0.15s;
}
form:focus-within {
  border-color: var(--el-color-primary);
  box-shadow: 0 0 0 3px var(--el-color-primary-light-9);
}
textarea {
  width: 100%;
  resize: vertical;
  min-height: 76px;
  line-height: 1.75;
  outline: 0;
  background: transparent;
  font-size: 15px;
  color: var(--el-text-color-primary);
}
textarea::placeholder {
  color: var(--el-text-color-secondary);
}
.foot {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  margin-top: 9px;
}
.foot .el-button {
  height: 36px;
  min-width: 116px;
}
.templates {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin-top: 15px;
}
.templates button {
  background: transparent;
  cursor: pointer;
  display: flex;
  gap: 12px;
  align-items: flex-start;
  text-align: left;
  padding: 16px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 9px;
  color: var(--el-text-color-regular);
  line-height: 1.65;
  font-size: 13px;
}
.templates button:hover,
.templates button:focus-visible {
  border-color: var(--el-color-primary-light-5);
  background: var(--el-fill-color-lighter);
}
.templates button > svg:last-child {
  margin-left: auto;
  flex-shrink: 0;
  font-size: 16px;
  color: var(--el-text-color-secondary);
}
.templates strong {
  display: block;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin-bottom: 4px;
  font-size: 14px;
}
.template-icon {
  flex-shrink: 0;
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
  border-radius: 9px;
  font-size: 19px;
}
.templates button:nth-child(2) .template-icon {
  background: rgb(135 95 242 / 11%);
  color: #9062ea;
}
.templates button:nth-child(3) .template-icon {
  background: rgb(10 162 139 / 10%);
  color: #0ba18d;
}
.templates button:nth-child(4) .template-icon {
  background: rgb(235 141 39 / 12%);
  color: #e0892a;
}
.badge {
  color: var(--el-color-warning-dark-2);
  background: var(--el-color-warning-light-9);
  border-radius: 6px;
  font-size: 12px;
  padding: 3px 9px;
}
.completed {
  color: var(--el-color-success-dark-2);
  background: var(--el-color-success-light-9);
}
.running {
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
.failed,
.blocked {
  color: var(--el-color-danger);
  background: var(--el-color-danger-light-9);
}
.plan,
.plan ol {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 12px;
}
.plan {
  margin-top: 14px;
  padding: 12px;
  background: var(--el-fill-color-light);
  border-radius: 8px;
  line-height: 1.7;
}
.plan ol {
  list-style: none;
  padding: 0;
  margin: 0;
  color: var(--el-text-color-regular);
}
.plan small {
  color: var(--el-color-primary);
  white-space: nowrap;
}
.plan span {
  margin-right: 8px;
  color: var(--el-text-color-secondary);
}
.choices {
  display: grid;
  gap: 8px;
  margin-top: 12px;
}
.choices button {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  padding: 12px;
  border-radius: 8px;
  border: 1px solid var(--el-border-color);
  color: var(--el-text-color-regular);
  background: var(--el-bg-color);
  text-align: left;
  overflow-wrap: anywhere;
  cursor: pointer;
}
.choices button:hover {
  border-color: var(--el-color-primary);
}
.choices button span:last-child {
  margin-left: auto;
  color: var(--el-color-primary);
}
.answer,
.phase,
[role='alert'] {
  margin-top: 14px;
  line-height: 1.9;
  white-space: pre-line;
  overflow-wrap: anywhere;
}
.phase {
  color: var(--el-color-primary);
}
[role='alert'] {
  color: var(--el-color-danger);
}
.message {
  margin-top: 10px;
  color: var(--el-text-color-regular);
}
h3 {
  border-top: 1px solid var(--el-border-color-lighter);
  font-weight: 600;
  padding-top: 16px;
  margin: 18px 0 10px;
}
h3 span,
.run-id,
small,
.tool code {
  color: var(--el-text-color-regular);
  font-size: 12px;
  font-weight: 400;
}
h3 span {
  margin-left: 6px;
}
.run-id {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 16px;
  overflow-wrap: anywhere;
}
code {
  user-select: all;
}
.tool {
  padding: 16px 0;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
.tool p {
  margin: 6px 0;
  line-height: 1.65;
}
@media (max-width: 1120px) {
  .templates {
    grid-template-columns: 1fr;
  }
}
@media (max-width: 880px) {
  .workspace {
    grid-template-columns: minmax(0, 1fr);
  }
  .templates {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (max-width: 620px) {
  .desk {
    padding-top: 12px;
  }
  .main .panel {
    padding: 16px;
  }
  .readonly,
  .shortcut {
    display: none;
  }
  h1 {
    font-size: 19px;
  }
  .templates {
    grid-template-columns: 1fr;
  }
  form {
    padding: 10px;
  }
  .foot .el-button {
    min-width: 100px;
  }
  .templates button {
    padding: 12px;
  }
}
</style>
