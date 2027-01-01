<script setup lang="ts">
import { ref } from 'vue';
import { baseURL, request } from '@/service/api/local';

interface Term {
  termId: string;
  phrase: string;
  target: string;
  relation: 'synonym' | 'related';
}

defineProps<{ canEdit: boolean }>();
const url = `${baseURL}/knowledge/retrieval-terms`;
const open = ref(false);
const busy = ref(false);
const error = ref('');
const terms = ref<Term[]>([]);
const phrase = ref('');
const target = ref('');
const relation = ref<Term['relation']>('synonym');

async function update(change?: () => Promise<unknown>) {
  if (busy.value) return;
  busy.value = true;
  error.value = '';
  try {
    if (change) await change();
    terms.value = await request<Term[]>(url);
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '无法更新术语，请重试';
  } finally {
    busy.value = false;
  }
}

function show() {
  open.value = true;
  terms.value = [];
  phrase.value = '';
  target.value = '';
  relation.value = 'synonym';
  update();
}

function add() {
  update(async () => {
    await request<Term>(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        phrase: phrase.value,
        target: target.value,
        relation: relation.value
      })
    });
    phrase.value = '';
    target.value = '';
  });
}

function remove(id: string) {
  update(() => request<unknown>(`${url}/${id}`, { method: 'DELETE' }));
}
</script>

<template>
  <ElButton size="small" :disabled="busy" @click="show">检索术语</ElButton>
  <ElDialog v-model="open" title="当前知识库的检索术语" width="min(680px, 94vw)" append-to-body>
    <p>同义词可以双向查找。关联词只从左向右补充查询。仅对混合检索和混合重排生效，回答仍需原文支持。</p>
    <form v-if="canEdit" class="term-form" @submit.prevent="add">
      <ElInput v-model.trim="phrase" aria-label="原词" placeholder="原词，如差旅" maxlength="48" :disabled="busy" />
      <ElSelect v-model="relation" aria-label="关系" :disabled="busy">
        <ElOption value="synonym" label="同义词 ↔" />
        <ElOption value="related" label="关联词 →" />
      </ElSelect>
      <ElInput v-model.trim="target" aria-label="扩展词" placeholder="扩展词，如出差" maxlength="48" :disabled="busy" />
      <ElButton type="primary" native-type="submit" :disabled="busy || !phrase || !target">添加</ElButton>
    </form>
    <ElAlert v-if="error" type="error" :closable="false" :title="error" />
    <ElTable :data="terms" max-height="340" :empty-text="busy ? '读取中…' : '尚未添加术语'">
      <ElTableColumn prop="phrase" label="原词" />
      <ElTableColumn label="扩展方向" width="112">
        <template #default="{ row }">{{ row.relation === 'synonym' ? '同义词 ↔' : '关联词 →' }}</template>
      </ElTableColumn>
      <ElTableColumn prop="target" label="扩展词" />
      <ElTableColumn v-if="canEdit" width="70" label="操作">
        <template #default="{ row }">
          <ElPopconfirm title="移除这组术语？" @confirm="remove(row.termId)">
            <template #reference>
              <ElButton link type="danger" :disabled="busy">移除</ElButton>
            </template>
          </ElPopconfirm>
        </template>
      </ElTableColumn>
    </ElTable>
  </ElDialog>
</template>

<style scoped>
.term-form {
  display: grid;
  grid-template-columns: 1fr 120px 1fr auto;
  gap: 8px;
  margin: 16px 0;
}
@media (max-width: 560px) {
  .term-form {
    grid-template-columns: 1fr 112px;
  }
}
</style>
