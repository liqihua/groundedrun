<script setup lang="ts">
import { ref, shallowRef } from 'vue';
import { locationLabel, searchLibrary } from '@/service/api/knowledge';
import { describeRanking, describeTrace, modes } from '@/service/api/retrieval';
import type { SearchMode, SearchTrace } from '@/service/api/retrieval';
import type { SearchHit } from '@/service/api/knowledge';
import RecallTrace from '@/components/quality/recall-trace.vue';
import LibraryTerms from './library-terms.vue';

defineProps<{ canEdit: boolean }>();
defineEmits<{ locate: [hit: SearchHit] }>();
const mode = ref<SearchMode>('hybrid');
const trace = shallowRef<SearchTrace>();
const question = ref('');
const submitted = ref('');
const hits = shallowRef<SearchHit[]>([]);
const busy = ref(false);
const error = ref('');

function changeMode() {
  const rerun = submitted.value && question.value.trim() === submitted.value;
  submitted.value = '';
  error.value = '';
  hits.value = [];
  trace.value = undefined;
  if (rerun) return search();
  return undefined;
}

async function search() {
  const text = question.value.trim();
  if (!text || busy.value) return;
  busy.value = true;
  submitted.value = text;
  error.value = '';
  hits.value = [];
  try {
    trace.value = undefined;
    const result = await searchLibrary(text, mode.value);
    hits.value = result.hits;
    trace.value = result.trace;
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '检索失败，请重试';
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <section class="search-panel" aria-label="知识库检索">
    <div class="search-options">
      <ElRadioGroup v-model="mode" aria-label="检索模式" size="small" :disabled="busy" @change="changeMode">
        <ElRadioButton v-for="(name, value) in modes" :key="value" :value="value">{{ name }}</ElRadioButton>
      </ElRadioGroup>
      <LibraryTerms :can-edit="canEdit" />
      <small>切换模式可对比同一问题。重排分越高，模型判断的相关性越高。</small>
    </div>
    <form class="search-bar" @submit.prevent="search">
      <ElInput
        v-model="question"
        aria-label="检索问题"
        placeholder="输入问题，检索文档原文"
        maxlength="512"
        clearable
      />
      <ElButton native-type="submit" type="primary" :loading="busy" :disabled="!question.trim()">检索</ElButton>
    </form>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="submitted && !busy" role="status">
      {{
        hits.length
          ? `“${submitted}”的相关片段（${hits.length}）`
          : '未找到匹配的片段，请调整检索词或确认文档索引状态。'
      }}
    </p>
    <small v-if="trace" class="timing">{{ describeTrace(trace) }}</small>
    <RecallTrace v-if="trace?.recall" :recall="trace.recall" />
    <button v-for="hit in hits" :key="hit.chunkId" class="hit" @click="$emit('locate', hit)">
      <strong>{{ hit.source.documentName }}</strong>
      <small>
        v{{ hit.source.versionNumber }} · 片段 {{ hit.source.ordinal }}
        {{ locationLabel(hit.source.location, hit.source.heading) }}
      </small>
      <small class="ranking">{{ describeRanking(hit) }}</small>
      <span>{{ hit.text }}</span>
    </button>
  </section>
</template>

<style scoped>
.search-panel {
  background: var(--el-bg-color);
  padding: 16px;
  border: 1px solid var(--el-border-color-light);
  border-radius: 10px;
}
.search-options {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 14px;
  margin-bottom: 12px;
}
.search-options :deep(.el-radio-group) {
  row-gap: 4px;
}
.timing,
.ranking {
  display: block;
  margin: 4px 0;
  overflow-wrap: anywhere;
}
.ranking {
  color: var(--el-text-color-regular);
}
.search-bar {
  display: flex;
  gap: 12px;
}
p,
small {
  color: var(--el-text-color-secondary);
}
p {
  margin: 12px 0 0;
}
.hit {
  width: 100%;
  text-align: left;
  padding: 12px 0;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
.hit:hover {
  background: var(--el-fill-color-light);
}
.hit strong + small {
  margin-left: 8px;
}
.hit span {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  overflow-wrap: anywhere;
}
</style>
