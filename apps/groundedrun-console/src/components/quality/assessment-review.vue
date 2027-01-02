<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue';
import { armLabel, judge, recentReviews } from '@/service/api/benchmark';
import type { Trial } from '@/service/api/benchmark';
import { readRun } from '@/service/api/chat';
import type { RunDetail } from '@/service/api/chat';
import { problem, targets } from '@/service/api/evaluation';
import type { Result } from '@/service/api/evaluation';
import { dateTime, sourceLabel, sourceLink } from '@/service/api/quality';

const props = defineProps<{ job: string; row: Trial; result: Result }>();
const emit = defineEmits<{ close: []; saved: [] }>();
const detail = shallowRef<RunDetail>();
const history = shallowRef<Awaited<ReturnType<typeof recentReviews>>>([]);
const expected = shallowRef<Awaited<ReturnType<typeof targets>>>([]);
const error = ref('');
const busy = ref(false);
const correct = ref(props.row.review?.correct);
const note = ref(props.row.review?.note || '');
const supported = ref<(boolean | undefined)[]>(
  props.row.review?.supported.slice() || Array.from({ length: props.row.references }, () => undefined)
);
const valid = computed(
  () =>
    detail.value &&
    correct.value !== undefined &&
    supported.value.every(item => item !== undefined) &&
    note.value.trim()
);
onMounted(async () => {
  try {
    const ids = props.result.example.expectedChunkIds;
    const [data, links, versions] = await Promise.all([
      readRun(props.row.runId),
      ids.length ? targets(ids) : [],
      recentReviews(props.job, props.row.position)
    ]);
    expected.value = links;
    history.value = versions;
    if ((versions[0]?.revision ?? 0) !== (props.row.review?.revision ?? 0))
      throw new Error('复核已更新，请刷新评测任务');
    if (data.run.citations.length !== props.row.references || !data.evaluation)
      throw new Error('运行记录已变化，请刷新评测任务');
    detail.value = data;
  } catch (e) {
    error.value = problem(e);
  }
});
async function save() {
  if (!valid.value || busy.value || correct.value === undefined) return;
  busy.value = true;
  try {
    await judge(props.job, props.row.position, {
      revision: props.row.review?.revision ?? 0,
      correct: correct.value,
      supported: supported.value.map(Boolean),
      note: note.value
    });
    emit('saved');
  } catch (e) {
    error.value = problem(e);
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <ElDialog
    :model-value="true"
    width="min(800px,96vw)"
    title="复核回答与引用"
    :close-on-click-modal="false"
    @close="emit('close')"
  >
    <section class="stack assessment">
      <ElAlert v-if="error" type="error" :title="error" :closable="false" />
      <template v-if="detail">
        <div>
          <small>
            {{ armLabel(row.arm) }} · 第 {{ row.position }} 项
            <template v-if="row.review">
              · 第 {{ row.review.revision }} 次复核于 {{ dateTime(row.review.reviewedAt) }}
            </template>
          </small>
          <p v-if="result.example.context.length">上文 · {{ result.example.context.join(' → ') }}</p>
          <h2>{{ result.example.question }}</h2>
          <p>预期 · {{ result.example.expectedAnswer || '请对照标注片段核对事实' }}</p>
          <p v-for="link in expected" :key="link.chunkId">
            标注原文 ·
            <RouterLink class="link" target="_blank" :to="sourceLink(link)">{{ sourceLabel(link) }} ↗</RouterLink>
          </p>
          <details v-if="history.length">
            <summary>最近复核记录（最多 20 次）</summary>
            <p v-for="entry in history" :key="entry.revision">
              v{{ entry.revision }} · {{ dateTime(entry.reviewedAt) }} · {{ entry.correct ? '正确' : '有误' }} · 支撑
              {{ entry.supported.filter(Boolean).length }} / {{ entry.supported.length }} 条 · {{ entry.note }}
            </p>
          </details>
          <p class="response">{{ detail.run.answer }}</p>
          <strong>回答是否准确、完整且没有无依据的事实？</strong>
          <ElRadioGroup v-model="correct" aria-label="回答正确性">
            <ElRadio :value="true">正确且完整</ElRadio>
            <ElRadio :value="false">错误或不完整</ElRadio>
          </ElRadioGroup>
        </div>
        <article v-for="(citation, i) in detail.run.citations" :key="i">
          <RouterLink target="_blank" class="link" :to="sourceLink(citation.source)">
            [{{ citation.number }}] {{ sourceLabel(citation.source) }} ↗
          </RouterLink>
          <p>{{ citation.excerpt || citation.text }}</p>
          <ElRadioGroup v-model="supported[i]" :aria-label="'引用 ' + (i + 1)">
            <ElRadio :value="true">支撑对应结论</ElRadio>
            <ElRadio :value="false">无关或支撑不足</ElRadio>
          </ElRadioGroup>
        </article>
        <small v-if="!detail.run.citations.length">本次没有实际引用，不计入引用准确率分母。</small>
        <ElInput
          v-model="note"
          type="textarea"
          :rows="3"
          maxlength="1000"
          placeholder="填写复核理由，说明判断依据或缺失的事实"
        />
      </template>
    </section>
    <template #footer>
      <ElButton @click="emit('close')">取消</ElButton>
      <ElButton :disabled="!valid" type="primary" :loading="busy" @click="save">保存复核</ElButton>
    </template>
  </ElDialog>
</template>

<style scoped>
.assessment {
  max-height: 62vh;
  overflow: auto;
  line-height: 1.8;
  overflow-wrap: anywhere;
}
.response,
article {
  border-radius: 8px;
  padding: 12px;
  background: var(--el-fill-color-light);
}
.response {
  white-space: pre-wrap;
  margin: 10px 0;
}
.el-radio-group {
  display: flex;
}
</style>
