<script setup lang="ts">
import { ref, shallowRef } from 'vue';
import { locationLabel, searchLibrary } from '@/service/api/knowledge';
import type { SearchHit } from '@/service/api/knowledge';

defineEmits<{ locate: [hit: SearchHit] }>();
const question = ref('');
const submitted = ref('');
const hits = shallowRef<SearchHit[]>([]);
const busy = ref(false);
const error = ref('');

async function search() {
  const text = question.value.trim();
  if (!text || busy.value) return;
  busy.value = true;
  submitted.value = text;
  error.value = '';
  hits.value = [];
  try {
    hits.value = await searchLibrary(text);
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '检索失败，请重试';
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <section class="search-panel" aria-label="知识库检索">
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
      {{ hits.length ? `“${submitted}”的相关片段（${hits.length}）` : '暂无可检索的片段，请确认文档索引状态。' }}
    </p>
    <button v-for="hit in hits" :key="hit.chunkId" class="hit" @click="$emit('locate', hit)">
      <strong>{{ hit.source.documentName }}</strong>
      <small>v{{ hit.source.versionNumber }} · 片段 {{ hit.source.ordinal }} {{ locationLabel(hit.source.location, hit.source.heading) }}</small>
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
.hit small {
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
