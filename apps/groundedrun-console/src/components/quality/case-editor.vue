<script setup lang="ts">
import { computed, ref, shallowRef } from 'vue';
import { ElMessage } from 'element-plus';
import type { Dataset, Item } from '@/service/api/evaluation';
import { createDataset, listDatasets, problem, saveCase, targets } from '@/service/api/evaluation';
import type { ChatRun, Evidence } from '@/service/api/chat';
import type { KnowledgeDocument } from '@/service/api/knowledge';
import { listDocuments, listVersions, locationLabel, readVersion } from '@/service/api/knowledge';
import { sourceLabel, sourceLink } from '@/service/api/quality';

const emit = defineEmits<{ saved: [] }>();
const visible = ref(false);
const dataset = ref('');
const datasets = ref<Dataset[]>([]);
const newName = ref('');
const key = ref('');
const origin = ref('');
const question = ref('');
const prior = ref('');
const expected = ref('');
const abstain = ref(false);
const ids = ref<string[]>([]);
const sources = ref<Evidence['source'][]>([]);
const docs = ref<KnowledgeDocument[]>([]);
const doc = ref('');
const data = shallowRef<Awaited<ReturnType<typeof readVersion>>>();
const loading = ref(false);
const saving = ref(false);
const error = ref('');
let serial = 0;
const choices = computed(() => {
  const snap = data.value;
  if (!snap) return [];
  return snap.chunks.map((c, i) => ({
    value: c.id,
    label: `#${i + 1} ${locationLabel(c.location, c.heading)} · ${snap.text.slice(c.startOffset, Math.min(c.endOffset, c.startOffset + 100))}`,
    disabled: ids.value.includes(c.id)
  }));
});
const label = (id: string) => sources.value.find(s => s.chunkId === id);

function fromFeedback(run?: ChatRun) {
  const feedback = run?.feedback;
  const useful = feedback?.rating === 'helpful';
  const citations = useful && run ? run.citations.map(h => h.source.chunkId) : [];
  return {
    question: run?.question || '',
    context: [],
    expectedAnswer: feedback?.correction || '',
    abstain: useful && run?.status === 'insufficient',
    expectedChunkIds: feedback?.source ? [feedback.source.chunkId] : citations
  };
}

async function open(set: string, item?: Item, run?: ChatRun) {
  serial += 1;
  const token = serial;
  dataset.value = set;
  key.value = item?.id || '';
  origin.value = run?.runId || '';
  const example = item?.example ?? fromFeedback(run);
  question.value = example.question;
  prior.value = example.context.join('\n');
  expected.value = example.expectedAnswer;
  abstain.value = example.abstain;
  ids.value = [...example.expectedChunkIds];
  doc.value = '';
  data.value = undefined;
  docs.value = [];
  sources.value = [];
  datasets.value = [];
  newName.value = '';
  visible.value = true;
  error.value = '';
  loading.value = true;
  try {
    const [files, labels, sets] = await Promise.all([
      listDocuments(),
      ids.value.length ? targets(ids.value) : [],
      run ? listDatasets() : []
    ]);
    if (token !== serial) return;
    docs.value = files.filter(d => !d.withdrawnAt && d.searchableVersion);
    sources.value = labels;
    datasets.value = sets;
    if (run) dataset.value = sets[0]?.id || '';
  } catch (e) {
    if (token === serial) error.value = problem(e);
  } finally {
    if (token === serial) loading.value = false;
  }
}
async function selectDoc(id: string) {
  serial += 1;
  const token = serial;
  data.value = undefined;
  error.value = '';
  loading.value = true;
  try {
    const versions = await listVersions(id);
    if (token !== serial) return;
    const v = versions.find(row => row.number === docs.value.find(d => d.id === id)?.searchableVersion);
    if (!v) throw new Error('文档版本已变化，请重新打开样例');
    const snapshot = await readVersion(id, v.id);
    if (token === serial) data.value = snapshot;
  } catch (e) {
    if (token === serial) error.value = problem(e);
  } finally {
    if (token === serial) loading.value = false;
  }
}
function add(id: string) {
  const file = docs.value.find(row => row.id === doc.value);
  const snap = data.value;
  const chunk = snap?.chunks.find(c => c.id === id);
  if (!file || !snap || !chunk || ids.value.includes(id)) return;
  ids.value.push(id);
  sources.value.push({
    chunkId: id,
    documentName: file.name,
    documentId: file.id,
    versionId: snap.version.id,
    versionNumber: snap.version.number,
    ordinal: snap.chunks.indexOf(chunk) + 1,
    heading: chunk.heading,
    location: chunk.location
  });
}
async function save() {
  if (saving.value) return;
  const context = prior.value
    .split('\n')
    .map(s => s.trim())
    .filter(Boolean);
  if (!question.value.trim() || context.length > 4 || (!abstain.value && !expected.value.trim() && !ids.value.length)) {
    error.value = '请填写问题、最多 4 轮上文，并指定答案、片段或预期拒答';
    return;
  }
  saving.value = true;
  error.value = '';
  try {
    if (!dataset.value) {
      if (!newName.value.trim()) throw new Error('请选择或新建数据集');
      const created = await createDataset(newName.value);
      datasets.value.unshift(created);
      dataset.value = created.id;
    }
    await saveCase(
      dataset.value,
      {
        question: question.value,
        context,
        expectedAnswer: abstain.value ? '' : expected.value,
        expectedChunkIds: abstain.value ? [] : ids.value,
        abstain: abstain.value
      },
      { key: key.value, origin: origin.value }
    );
    visible.value = false;
    emit('saved');
    ElMessage.success('样例已保存');
  } catch (e) {
    error.value = problem(e);
  } finally {
    saving.value = false;
  }
}
defineExpose({ open });
</script>

<template>
  <ElDialog
    v-model="visible"
    :title="origin ? '审核并转为评测样例' : key ? '编辑样例' : '新增样例'"
    append-to-body
    destroy-on-close
    width="min(640px,94vw)"
    top="5vh"
    :close-on-click-modal="false"
    :show-close="!saving"
    :close-on-press-escape="!saving"
  >
    <ElForm label-position="top" :disabled="saving">
      <ElFormItem v-if="origin" label="目标数据集">
        <ElSelect v-model="dataset" placeholder="新建数据集" aria-label="目标数据集">
          <ElOption v-for="d in datasets" :key="d.id" :value="d.id" :label="d.name" />
          <ElOption value="" label="新建数据集" />
        </ElSelect>
        <ElInput v-if="!dataset" v-model="newName" maxlength="100" placeholder="数据集名称" />
        <small>请核对反馈中的期望答案和引用，追问需手动补充上文。保存后形成独立样例。</small>
      </ElFormItem>
      <ElFormItem label="问题" required>
        <ElInput v-model="question" type="textarea" maxlength="512" :rows="2" placeholder="要评测的问题" />
      </ElFormItem>
      <ElFormItem label="上文问题（可选）">
        <ElInput v-model="prior" type="textarea" :rows="2" placeholder="每行一个问题，按时间顺序填写，最多 4 轮" />
      </ElFormItem>
      <ElCheckbox v-model="abstain">预期拒答（资料不足）</ElCheckbox>
      <template v-if="!abstain">
        <ElFormItem label="预期答案">
          <ElInput
            v-model="expected"
            type="textarea"
            :rows="2"
            maxlength="4000"
            placeholder="最终回答需包含的短语，例如 450 元"
          />
          <small>答案和片段至少填写一项。两项都填时，需同时命中。</small>
        </ElFormItem>
        <ElFormItem label="预期引用">
          <div v-for="(id, i) in ids" :key="id" class="source">
            <div>
              <RouterLink v-if="label(id)" :to="sourceLink(label(id)!)">{{ sourceLabel(label(id)!) }}</RouterLink>
              <small>{{ id }}</small>
            </div>
            <ElButton text @click="ids.splice(i, 1)">移除</ElButton>
          </div>
          <ElSelect
            v-model="doc"
            filterable
            aria-label="选择文档"
            placeholder="选择当前可检索的文档"
            @change="selectDoc"
          >
            <ElOption
              v-for="row in docs"
              :key="row.id"
              :label="row.name + ' · v' + row.searchableVersion"
              :value="row.id"
            />
          </ElSelect>
          <ElSelectV2
            v-if="doc"
            :key="doc + ids.length"
            :options="choices"
            filterable
            :disabled="ids.length >= 10"
            :loading="loading"
            placeholder="搜索并添加片段，最多 10 个"
            @change="add"
          />
        </ElFormItem>
      </template>
    </ElForm>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" />
    <template #footer>
      <ElButton :disabled="saving" @click="visible = false">取消</ElButton>
      <ElButton type="primary" :disabled="loading" :loading="saving" @click="save">保存样例</ElButton>
    </template>
  </ElDialog>
</template>

<style scoped>
small {
  display: block;
  line-height: 1.6;
  color: var(--el-text-color-secondary);
  overflow-wrap: anywhere;
}
.source {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
}
a {
  color: var(--el-color-primary);
}
.el-select {
  margin: 4px 0;
}
</style>
