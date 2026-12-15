<script setup lang="ts">
import { computed, ref, shallowRef } from 'vue';
import { ElMessage } from 'element-plus';
import { listDocuments, listVersions, locationLabel, readVersion } from '@/service/api/knowledge';
import type { DocumentVersion, KnowledgeDocument } from '@/service/api/knowledge';
import type { ChatRun } from '@/service/api/chat';
import { ratings, reasons, removeFeedback, saveFeedback, sourceLabel, sourceLink } from '@/service/api/quality';
import type { Feedback, Rating } from '@/service/api/quality';

const props = defineProps<{ run: ChatRun }>();
const emit = defineEmits<{ changed: [feedback: Feedback | null] }>();
const visible = ref(false);
const saving = ref(false);
const rating = ref<Rating>('unhelpful');
const reason = ref<Feedback['reason']>(null);
const note = ref('');
const correction = ref('');
const source = ref<Feedback['source']>(null);
const choosing = ref(false);
const documents = ref<KnowledgeDocument[]>([]);
const versions = ref<DocumentVersion[]>([]);
const documentId = ref('');
const versionId = ref('');
const snapshot = shallowRef<Awaited<ReturnType<typeof readVersion>>>();
const selected = computed(() => snapshot.value?.chunks.find(c => c.id === source.value?.chunkId));
const choices = computed(() => {
  const data = snapshot.value;
  if (!data) return [];
  return data.chunks.map((c, index) => ({
    value: c.id,
    label: `#${index + 1} ${locationLabel(c.location, c.heading)} · ${data.text.slice(c.startOffset, Math.min(c.endOffset, c.startOffset + 90))}`
  }));
});
let requestId = 0;
const loading = ref(false);
const error = ref('');
const editable = computed(() => ['completed', 'insufficient'].includes(props.run.status));

function resetSource() {
  requestId += 1;
  loading.value = false;
  choosing.value = false;
  documentId.value = '';
  versionId.value = '';
  versions.value = [];
  snapshot.value = undefined;
  source.value = null;
  error.value = '';
}

function edit(value: Rating) {
  resetSource();
  const old = props.run.feedback;
  rating.value = value;
  reason.value = old?.reason ?? null;
  correction.value = old?.correction ?? '';
  note.value = old?.note ?? '';
  source.value = old?.source ?? null;
  visible.value = true;
}

function problem(e: unknown) {
  return e instanceof Error ? e.message : '请重试';
}

async function loadChoices(action: 'documents' | 'versions' | 'chunks') {
  requestId += 1;
  const id = requestId;
  source.value = null;
  snapshot.value = undefined;
  error.value = '';
  choosing.value = true;
  loading.value = true;
  try {
    if (action === 'documents') {
      documents.value = [];
      const rows = await listDocuments();
      if (id === requestId) documents.value = rows.filter(d => !d.withdrawnAt);
    } else if (action === 'versions') {
      versionId.value = '';
      versions.value = [];
      const rows = await listVersions(documentId.value);
      if (id === requestId) versions.value = rows.filter(v => ['ready', 'legacy'].includes(v.parseState));
    } else {
      const data = await readVersion(documentId.value, versionId.value);
      if (id === requestId) snapshot.value = data;
    }
  } catch (e) {
    if (id === requestId) error.value = problem(e);
  } finally {
    if (id === requestId) loading.value = false;
  }
}

function pick(id: string) {
  const chunk = snapshot.value?.chunks.find(c => c.id === id);
  const doc = documents.value.find(d => d.id === documentId.value);
  if (!chunk || !doc || !snapshot.value) return;
  source.value = {
    chunkId: id,
    documentId: doc.id,
    documentName: doc.name,
    versionId: versionId.value,
    versionNumber: snapshot.value.version.number,
    ordinal: snapshot.value.chunks.indexOf(chunk) + 1,
    heading: chunk.heading,
    location: chunk.location
  };
}

async function submit(withdraw = false) {
  if (saving.value) return;
  const negative = rating.value === 'unhelpful';
  if (!withdraw && negative && !reason.value) {
    error.value = '请选择反馈原因';
    return;
  }
  saving.value = true;
  error.value = '';
  try {
    let saved: Feedback | null = null;
    if (withdraw) {
      await removeFeedback(props.run.runId);
    } else {
      saved = await saveFeedback(props.run.runId, {
        rating: rating.value,
        reason: negative ? reason.value : null,
        correction: negative ? correction.value : '',
        note: note.value,
        chunkId: negative ? (source.value?.chunkId ?? null) : null
      });
    }
    emit('changed', saved);
    visible.value = false;
    ElMessage.success(withdraw ? '已撤回反馈' : '反馈已保存');
  } catch (e) {
    error.value = problem(e);
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <span v-if="editable" class="feedback-actions">
    <template v-if="run.feedback">
      <ElTag :type="run.feedback.rating === 'helpful' ? 'success' : 'warning'" size="small">
        {{ ratings[run.feedback.rating] }}{{ run.feedback.reason ? ' · ' + reasons[run.feedback.reason] : '' }}
      </ElTag>
      <ElButton text size="small" @click="edit(run.feedback.rating)">修改反馈</ElButton>
    </template>
    <template v-else>
      <ElButton text size="small" @click="edit('helpful')">有帮助</ElButton>
      <ElButton text size="small" @click="edit('unhelpful')">没有帮助</ElButton>
    </template>
    <ElDialog
      v-model="visible"
      title="回答反馈"
      width="min(560px, 94vw)"
      append-to-body
      destroy-on-close
      :close-on-click-modal="false"
      :close-on-press-escape="!saving"
      :show-close="!saving"
      @closed="resetSource"
    >
      <p class="question">{{ run.question }}</p>
      <ElForm label-position="top" :disabled="saving">
        <ElFormItem label="这条回答对你有帮助吗？">
          <ElRadioGroup v-model="rating" aria-label="评价">
            <ElRadioButton value="helpful">有帮助</ElRadioButton>
            <ElRadioButton value="unhelpful">没有帮助</ElRadioButton>
          </ElRadioGroup>
        </ElFormItem>
        <template v-if="rating === 'unhelpful'">
          <ElFormItem label="反馈原因" required>
            <ElSelect v-model="reason" aria-label="反馈原因" placeholder="请选择原因">
              <ElOption v-for="(label, key) in reasons" :key="key" :value="key" :label="label" />
            </ElSelect>
          </ElFormItem>
          <ElFormItem label="建议的正确答案">
            <ElInput
              v-model="correction"
              type="textarea"
              :rows="3"
              maxlength="4000"
              show-word-limit
              placeholder="可选，不会修改原回答"
            />
          </ElFormItem>
          <ElFormItem label="正确的原文片段">
            <ElButton v-if="!choosing && !source" plain @click="loadChoices('documents')">选择原文</ElButton>
            <template v-if="choosing">
              <ElSelect
                v-model="documentId"
                placeholder="选择文档"
                filterable
                aria-label="选择文档"
                :loading="loading && !documentId"
                @change="loadChoices('versions')"
              >
                <ElOption v-for="doc in documents" :key="doc.id" :value="doc.id" :label="doc.name" />
              </ElSelect>
              <ElSelect
                v-if="documentId"
                v-model="versionId"
                placeholder="选择版本"
                aria-label="选择版本"
                :loading="loading && !versionId"
                @change="loadChoices('chunks')"
              >
                <ElOption
                  v-for="v in versions"
                  :key="v.id"
                  :value="v.id"
                  :label="'v' + v.number + ' · ' + v.originalName"
                />
              </ElSelect>
              <ElSelectV2
                v-if="versionId"
                :model-value="source?.chunkId"
                :options="choices"
                aria-label="选择片段"
                filterable
                placeholder="选择片段，可搜索标题和片段开头"
                :loading="loading"
                @change="pick"
              />
              <p v-if="selected && snapshot" class="preview">
                {{ snapshot.text.slice(selected.startOffset, selected.endOffset) }}
              </p>
            </template>
            <RouterLink v-else-if="source" :to="sourceLink(source)">{{ sourceLabel(source) }}</RouterLink>
            <ElButton v-if="choosing || source" text @click="resetSource">清除选择</ElButton>
          </ElFormItem>
        </template>
        <ElFormItem label="补充说明">
          <ElInput v-model="note" type="textarea" :rows="2" maxlength="2000" show-word-limit placeholder="可选" />
        </ElFormItem>
      </ElForm>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <template #footer>
        <ElButton v-if="run.feedback" text type="danger" :disabled="saving" @click="submit(true)">撤回反馈</ElButton>
        <ElButton :disabled="saving" @click="visible = false">取消</ElButton>
        <ElButton
          type="primary"
          :loading="saving"
          :disabled="rating === 'unhelpful' && choosing && !source"
          @click="submit()"
        >
          保存反馈
        </ElButton>
      </template>
    </ElDialog>
  </span>
</template>

<style scoped>
.feedback-actions {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  flex-wrap: wrap;
}
.feedback-actions .el-button {
  margin: 0;
}
.question,
.preview {
  background: var(--el-fill-color-light);
  padding: 10px 14px;
  border-radius: 6px;
  max-height: 120px;
  overflow: auto;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  line-height: 1.6;
  width: 100%;
}
.question {
  margin-bottom: 16px;
}
.el-select,
.el-select-v2 {
  margin-bottom: 6px;
}
.error {
  color: var(--el-color-danger);
}
a {
  color: var(--el-color-primary);
  overflow-wrap: anywhere;
}
</style>
