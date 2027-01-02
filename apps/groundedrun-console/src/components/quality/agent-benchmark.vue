<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { listTools, toolLabel } from '@/service/api/agent';
import type { AgentTool } from '@/service/api/agent';
import { startAgentBenchmark } from '@/service/api/benchmark';
import type { Task } from '@/service/api/benchmark';
import { listDatasets, problem } from '@/service/api/evaluation';
import type { Dataset } from '@/service/api/evaluation';
import { scopeQuery } from '@/service/api/local';

const props = defineProps<{ dataset?: string; initial?: Task[] }>();
const emit = defineEmits<{ close: []; started: [id: string] }>();
const datasets = ref<Dataset[]>([]);
const tools = ref<AgentTool[]>([]);
const chosen = ref('');
const tasks = ref<Task[]>([]);
const error = ref('');
const busy = ref(false);
const batch = ref(false);
const raw = ref('');
const step = (tool: string) => ({ tool, contains: '' });
function add() {
  tasks.value.push({ task: '', steps: [step('listDocuments'), step('getDocumentStatus')] });
}
function editBatch() {
  raw.value = JSON.stringify(tasks.value, null, 2);
  batch.value = true;
}
function applyBatch() {
  try {
    const rows: Task[] = JSON.parse(raw.value);
    if (
      !Array.isArray(rows) ||
      !rows.length ||
      rows.length > 100 ||
      rows.some(
        row =>
          typeof row?.task !== 'string' ||
          !Array.isArray(row.steps) ||
          row.steps.length < 2 ||
          row.steps.length > 6 ||
          row.steps.some(item => typeof item?.tool !== 'string' || typeof (item.contains ?? '') !== 'string')
      )
    )
      throw new Error('任务格式错误');
    tasks.value = rows.map(row => ({
      task: row.task,
      steps: row.steps.map(item => ({ tool: item.tool, contains: item.contains || '' }))
    }));
    error.value = '';
    batch.value = false;
  } catch {
    error.value = '请粘贴 1 至 100 个任务组成的 JSON 数组，每个任务含 task 和 2 至 6 个 steps。';
  }
}
async function submit() {
  if (busy.value) return;
  error.value = '';
  busy.value = true;
  try {
    const result = await startAgentBenchmark(chosen.value, tasks.value);
    emit('started', result.id);
  } catch (e) {
    error.value = problem(e);
  } finally {
    busy.value = false;
  }
}
onMounted(async () => {
  try {
    const [sets, available] = await Promise.all([listDatasets(), listTools()]);
    datasets.value = sets;
    chosen.value = props.dataset || sets[0]?.id || '';
    tools.value = available.filter(t => t.enabled);
    if (props.initial?.length) tasks.value = structuredClone(props.initial);
    else add();
  } catch (e) {
    error.value = problem(e);
  }
});
</script>

<template>
  <ElDialog
    :model-value="true"
    title="多步骤 Agent 评测"
    width="min(760px,96vw)"
    :close-on-click-modal="false"
    @close="emit('close')"
  >
    <div class="stack agent-benchmark">
      <ElSelect v-if="datasets.length" v-model="chosen" aria-label="任务归属数据集">
        <ElOption v-for="d in datasets" :key="d.id" :value="d.id" :label="d.name" />
      </ElSelect>
      <RouterLink v-else :to="{ name: 'quality_datasets', query: scopeQuery() }" class="link">
        先创建评测数据集
      </RouterLink>
      <small>
        只执行下方的诊断任务。每题运行自动模式和零聊天调用预算模式各一次。按顺序核对实际工具和返回摘要，预期步骤不发送给模型。
      </small>
      <template v-if="batch">
        <ElInput v-model="raw" type="textarea" :rows="12" aria-label="JSON 任务数组" />
        <div class="actions">
          <ElButton @click="applyBatch">应用任务数组</ElButton>
          <ElButton @click="batch = false">放弃编辑</ElButton>
        </div>
      </template>
      <template v-else>
        <article v-for="(row, i) in tasks" :key="i" class="section stack">
          <div class="row">
            <strong>任务 {{ i + 1 }}</strong>
            <ElButton link type="danger" :disabled="tasks.length === 1" @click="tasks.splice(i, 1)">移除任务</ElButton>
          </div>
          <ElInput
            v-model="row.task"
            type="textarea"
            maxlength="1024"
            placeholder="例如 查找 policy.md，检查文档解析和索引状态。"
          />
          <div v-for="(goal, k) in row.steps" :key="k" class="goal">
            <span>{{ k + 1 }}</span>
            <ElSelect v-model="goal.tool" aria-label="预期工具">
              <ElOption v-for="t in tools" :key="t.name" :label="toolLabel(t.name)" :value="t.name" />
            </ElSelect>
            <ElInput v-model="goal.contains" maxlength="200" placeholder="摘要必须包含的文字（可选）" />
            <ElButton link :disabled="row.steps.length <= 2" @click="row.steps.splice(k, 1)">删除</ElButton>
          </div>
          <ElButton :disabled="row.steps.length >= 6" @click="row.steps.push(step('getDocumentVersions'))">
            添加步骤
          </ElButton>
        </article>
        <div class="actions">
          <ElButton :disabled="tasks.length >= 100" @click="add">添加任务</ElButton>
          <ElButton @click="editBatch">批量编辑 JSON</ElButton>
        </div>
      </template>
      <ElAlert v-if="error" :title="error" type="error" :closable="false" />
    </div>
    <template #footer>
      <ElButton @click="emit('close')">取消</ElButton>
      <ElButton type="primary" :disabled="!chosen || batch || !tasks.length" :loading="busy" @click="submit">
        运行 {{ tasks.length * 2 }} 次诊断
      </ElButton>
    </template>
  </ElDialog>
</template>

<style scoped>
.goal {
  display: grid;
  grid-template-columns: auto minmax(110px, 1fr) minmax(130px, 1.5fr) auto;
  gap: 8px;
  align-items: center;
}
.agent-benchmark {
  max-height: 62vh;
  overflow: auto;
}
</style>
