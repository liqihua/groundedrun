<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { ElMessageBox } from 'element-plus';
import { memoryApi } from '@/service/api/memory';
import type { MemoryEntry, MemoryHit, MemoryTarget } from '@/service/api/memory';

const props = defineProps<{
  target: MemoryTarget;
  appName?: string;
  disabled: boolean;
  count?: number;
}>();
const enabled = defineModel<boolean>({ required: true });
const open = ref(false);
const pending = ref(false);
const error = ref('');
const rows = ref<MemoryEntry[]>([]);
const hits = ref<MemoryHit[]>();
const summary = computed(() => rows.value.find(row => row.kind === 'SUMMARY'));
const facts = computed(() => rows.value.filter(row => row.kind === 'FACT'));
const editing = ref<MemoryEntry>();
const title = ref('');
const body = ref('');
const query = ref('');
const deadline = ref('');
const summaryDeadline = ref('');
let controller: AbortController | undefined;

function localDate(iso?: string | null) {
  if (iso === null) return '';
  const date = iso ? new Date(iso) : new Date(Date.now() + 90 * 86400000);
  return new Date(date.getTime() - date.getTimezoneOffset() * 60000).toISOString().slice(0, 16);
}

function expires(value: string) {
  if (!value) return null;
  if (new Date(value).getTime() <= Date.now()) throw new Error('过期时间须晚于当前时间');
  return new Date(value).toISOString();
}

function edit(row?: MemoryEntry) {
  editing.value = row;
  title.value = row?.title || '';
  body.value = row?.body || '';
  deadline.value = localDate(row?.expiresAt);
}

function clear() {
  controller?.abort();
  controller = undefined;
  rows.value = [];
  hits.value = undefined;
  query.value = '';
  error.value = '';
  pending.value = false;
  edit();
}

async function execute(action?: (api: ReturnType<typeof memoryApi>) => Promise<void>, preview = false) {
  if (pending.value || !open.value) return;
  pending.value = true;
  error.value = '';
  hits.value = undefined;
  controller = new AbortController();
  const { signal } = controller;
  const api = memoryApi(props.target, signal);
  try {
    if (preview) {
      const result = await api.preview(query.value.trim());
      if (!signal.aborted) hits.value = result;
      return;
    }
    await action?.(api);
    const entries = await api.list();
    if (signal.aborted) return;
    rows.value = entries;
    summaryDeadline.value = localDate(summary.value?.expiresAt);
    edit();
  } catch (e) {
    if (!signal.aborted) error.value = e instanceof Error ? e.message : '记忆操作失败';
  } finally {
    if (!signal.aborted) pending.value = false;
  }
}

async function remove(row: MemoryEntry) {
  const current = controller;
  try {
    await ElMessageBox.confirm('删除后将无法再召回这条记忆。已产生的问答和运行记录会保留。', '删除记忆', {
      confirmButtonText: '确认删除',
      cancelButtonText: '取消'
    });
    if (current === controller) await execute(api => api.remove(row));
  } catch {
    // Cancelled by the user.
  }
}

watch(open, value => {
  if (value) execute();
  else clear();
});
watch(
  () => [props.target.publication, props.target.appId, props.target.threadId].join('/'),
  () => {
    open.value = false;
  }
);
onBeforeUnmount(clear);
</script>

<template>
  <ElSwitch v-model="enabled" :disabled="disabled" aria-label="使用个人记忆" active-text="使用个人记忆" />
  <ElButton size="small" :disabled="disabled" @click="open = true">记忆管理</ElButton>
  <small v-if="enabled" class="memory-status">
    {{ count === undefined ? '命中内容会随请求发送到当前模型' : '本次召回 ' + count + ' 条记忆' }}
  </small>
  <ElDrawer v-model="open" title="个人记忆" append-to-body destroy-on-close size="min(560px, 100vw)">
    <div class="memory-manager">
      <div class="scope">
        <strong>仅自己可见 · 当前知识库 · {{ appName || '问答工作台' }}</strong>
        <p>
          {{
            appName
              ? '仅本次发布可用。重新发布、回滚或下架将清除该版本的记忆。'
              : '事实可跨会话使用，摘要仅供原会话使用。'
          }}
        </p>
        <p>开启后，最多 3 条记忆会发送给当前模型。请勿保存密钥等敏感信息。移除成员会清除其记忆。</p>
      </div>
      <div class="line">
        <strong>召回预览</strong>
        <ElButton text size="small" :disabled="pending" @click="execute()">刷新</ElButton>
      </div>
      <div class="line">
        <ElInput
          v-model="query"
          placeholder="输入问题或任务，预览命中的记忆"
          maxlength="1024"
          @input="hits = undefined"
        />
        <ElButton :disabled="pending || !query.trim()" @click="execute(undefined, true)">预览召回</ElButton>
      </div>
      <div v-if="hits" class="results" aria-live="polite">
        <p v-if="!hits.length">没有命中可用记忆</p>
        <p v-for="hit in hits" :key="hit.entry.id">
          {{ hit.entry.title }} · {{ hit.reason }}
          <span v-if="hit.reason === '语义相似'">{{ (hit.score * 100).toFixed(1) }}%</span>
        </p>
      </div>
      <form
        @submit.prevent="
          execute(api => api.save({ title: title.trim(), body: body.trim(), expiresAt: expires(deadline) }, editing))
        "
      >
        <strong>{{ editing ? '编辑事实' : '添加事实' }} · {{ facts.length }}/100</strong>
        <ElInput v-model="title" maxlength="64" placeholder="主题，例如：出差目的地" />
        <ElInput
          v-model="body"
          type="textarea"
          :rows="3"
          maxlength="400"
          show-word-limit
          placeholder="填写已确认的个人事实或偏好"
        />
        <label>
          过期时间（清空则长期保留）
          <input v-model="deadline" type="datetime-local" />
        </label>
        <div>
          <ElButton type="primary" native-type="submit" :disabled="pending || !title.trim() || !body.trim()">
            {{ editing ? '保存修改' : '保存事实' }}
          </ElButton>
          <ElButton v-if="editing" :disabled="pending" @click="edit()">取消编辑</ElButton>
        </div>
      </form>
      <section v-if="!appName">
        <strong>会话摘要</strong>
        <p v-if="!target.threadId">完成问答后可以为本会话生成摘要。</p>
        <template v-else>
          <p>从最近 24 轮提问中去重、摘取最多 12 条，不包含模型回答。手动更新会替换之前的摘要。</p>
          <label>
            过期时间（清空则长期保留）
            <input v-model="summaryDeadline" type="datetime-local" />
          </label>
          <div>
            <ElButton
              :disabled="pending"
              @click="execute(api => api.summarize(expires(summaryDeadline), summary?.revision))"
            >
              {{ summary ? '更新会话摘要' : '生成会话摘要' }}
            </ElButton>
          </div>
        </template>
      </section>
      <p v-if="error" role="alert">{{ error }}</p>
      <strong>已保存 · {{ rows.length }}</strong>
      <p v-if="!rows.length">{{ pending ? '正在加载…' : '当前范围还没有记忆' }}</p>
      <article v-for="row in rows" :key="row.id">
        <div class="line">
          <strong>{{ row.title }}{{ row.turns ? ' · ' + row.turns + ' 条提问' : '' }}</strong>
          <ElTag :type="row.enabled && row.available ? 'success' : 'info'">
            {{ !row.available ? '来源不可用' : row.enabled ? '已启用' : '已停用' }}
          </ElTag>
        </div>
        <div class="text">{{ row.available ? row.body : '部分来源已不可用，摘要已隐藏，请更新或删除。' }}</div>
        <p>{{ row.expiresAt ? new Date(row.expiresAt).toLocaleString() + ' 过期' : '长期保留' }}</p>
        <div>
          <ElButton v-if="row.kind === 'FACT'" link type="primary" :disabled="pending" @click="edit(row)">
            编辑
          </ElButton>
          <ElButton link :disabled="pending || !row.available" @click="execute(api => api.toggle(row))">
            {{ row.enabled ? '停用' : '启用' }}
          </ElButton>
          <ElButton link type="danger" :disabled="pending" @click="remove(row)">删除</ElButton>
        </div>
      </article>
    </div>
  </ElDrawer>
</template>

<style scoped>
.memory-manager,
form,
section,
article {
  display: grid;
  gap: 12px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.memory-manager {
  font-size: 14px;
  line-height: 1.6;
}
.scope,
.results {
  background: var(--el-fill-color-light);
  padding: 12px;
  border-radius: 8px;
}
.line,
label {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
label {
  flex-wrap: wrap;
}
input {
  padding: 4px 6px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  color: inherit;
}
form,
section,
article {
  padding: 12px 0;
  border-top: 1px solid var(--el-border-color-lighter);
}
.text {
  white-space: pre-wrap;
}
p,
label,
.memory-status {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
[role='alert'] {
  color: var(--el-color-danger);
}
</style>
