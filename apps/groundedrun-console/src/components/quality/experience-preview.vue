<script setup lang="ts">
import { ref, shallowRef } from 'vue';
import { recallExperience, recallStates } from '@/service/api/experience';
import type { RecallResult } from '@/service/api/experience';
import { problem } from '@/service/api/evaluation';

const visible = defineModel<boolean>();
const question = ref('');
const loading = ref(false);
const result = shallowRef<RecallResult>();
const error = ref('');

function clear() {
  result.value = undefined;
  error.value = '';
}
async function preview() {
  if (!question.value.trim() || loading.value) return;
  clear();
  loading.value = true;
  try {
    result.value = await recallExperience(question.value.trim());
  } catch (e) {
    error.value = problem(e);
  } finally {
    loading.value = false;
  }
}
</script>

<template>
  <ElDialog v-model="visible" title="经验召回预览" width="min(560px,94vw)" @open="clear">
    <div class="evaluation stack preview">
      <small>仅匹配当前知识库中的个人经验。预览不生成回答，也不计入使用次数。</small>
      <ElInput
        v-model="question"
        aria-label="预览问题"
        type="textarea"
        :rows="3"
        maxlength="512"
        show-word-limit
        :disabled="loading"
        placeholder="例如，杭州出差住酒店能报销多少钱？"
        @input="clear"
      />
      <div class="row">
        <small v-if="result">{{ result.backend }} · {{ recallStates[result.status] }}</small>
        <ElButton type="primary" :disabled="!question.trim()" :loading="loading" @click="preview">试一试</ElButton>
      </div>
      <ElAlert v-if="error" type="error" :title="error" :closable="false" />
      <article v-for="hit in result?.hits" :key="hit.id" class="section">
        <b>{{ hit.name }} · v{{ hit.version }}</b>
        <small>相似度 {{ hit.score.toFixed(3) }}</small>
        <p>{{ hit.guidance }}</p>
      </article>
    </div>
  </ElDialog>
</template>

<style scoped>
.preview {
  padding: 0;
  overflow-wrap: anywhere;
}
.preview p {
  margin-top: 8px;
  white-space: pre-wrap;
}
</style>
