<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { describeRanking, describeTrace } from '@/service/api/retrieval';
import { locationLabel } from '@/service/api/knowledge';
import { libraryId } from '@/service/api/local';
import { ask, listThreads, readRun, readThread } from '@/service/api/chat';
import type { ChatRun, Evidence, RunDetail, ThreadInfo } from '@/service/api/chat';

const threads = ref<ThreadInfo[]>([]);
const turns = ref<ChatRun[]>([]);
const selected = ref('');
const question = ref('');
const rerank = ref(false);
const rewrite = ref(false);
const rewriteStatus = {
  applied: '已改写，保留原问题检索',
  unchanged: '无需改写',
  invalid: '改写未通过校验，已回退',
  unavailable: '改写不可用或超时，已回退'
};
const busy = ref(false);
const progress = ref('');
const transcript = ref<HTMLElement>();
const error = ref('');
const detail = ref<RunDetail>();
const historyDrawer = ref(false);
const detailError = ref('');
const active = computed(() => busy.value || turns.value.some(turn => turn.status === 'running'));
const storageKey = `groundedrun.chat.thread.${libraryId()}`;
let stream: AbortController | undefined;
let poll: ReturnType<typeof setTimeout>;
let selection = 0;
let detailRequest = 0;

function reason(e: unknown) {
  return e instanceof Error ? e.message : '请求失败，请重试';
}

async function refreshThreads() {
  threads.value = await listThreads();
}

async function load(id: string) {
  selection += 1;
  const request = selection;
  clearTimeout(poll);
  busy.value = true;
  if (selected.value !== id) question.value = '';
  selected.value = id;
  localStorage.setItem(storageKey, id);
  error.value = '';
  try {
    const rows = await readThread(id);
    if (request !== selection) return;
    turns.value = rows;
    await nextTick();
    if (transcript.value && request === selection) transcript.value.scrollTop = transcript.value.scrollHeight;
    if (rows.some(row => row.status === 'running')) {
      progress.value = '正在等待运行结果…';
      poll = setTimeout(() => load(id), 1600);
    }
  } catch (e) {
    if (request === selection) error.value = reason(e);
  } finally {
    if (request === selection) busy.value = false;
  }
}

function newThread() {
  selection += 1;
  clearTimeout(poll);
  selected.value = crypto.randomUUID();
  localStorage.setItem(storageKey, selected.value);
  turns.value = [];
  question.value = '';
  error.value = '';
  busy.value = false;
}

async function submit() {
  const text = question.value.trim();
  if (!text || active.value || !selected.value) return;
  const thread = selected.value;
  const controller = new AbortController();
  stream = controller;
  busy.value = true;
  error.value = '';
  progress.value = '正在检索知识库…';
  question.value = '';
  turns.value.push({ runId: '', question: text, answer: '', citations: [], status: 'running' });
  const turn = turns.value[turns.value.length - 1];
  try {
    await ask(
      { thread, question: text, signal: controller.signal, rerank: rerank.value, rewrite: rewrite.value },
      event => {
        switch (event.type) {
          case 'started':
            turn.runId = event.data.runId;
            if (!threads.value.some(t => t.threadId === thread)) {
              threads.value.unshift({ threadId: thread, title: text });
            }
            break;
          case 'rewriting':
            progress.value = '正在补全上下文、拆分检索问题…';
            break;
          case 'rewrite':
            progress.value = rewriteStatus[event.data.status];
            break;
          case 'search':
            progress.value = `正在检索「${event.data.query}」`;
            break;
          case 'reset':
            turn.answer = '';
            break;
          case 'delta':
            turn.answer += event.data.text;
            progress.value = '正在生成，引用待核验…';
            break;
          case 'done':
            Object.assign(turn, event.data);
            break;
          case 'failed':
            turn.answer = event.data.message;
            turn.status = 'failed';
            break;
          default:
            break;
        }
      }
    );
  } catch (e) {
    if (controller.signal.aborted) return;
    if (!turn.runId) question.value = text;
    const message = reason(e);
    await load(thread);
    error.value = message;
  } finally {
    if (!controller.signal.aborted) {
      busy.value = false;
      refreshThreads().catch(e => {
        error.value = reason(e);
      });
    }
  }
}

async function showRun(id: string) {
  detailRequest += 1;
  const request = detailRequest;
  detail.value = undefined;
  detailError.value = '';
  historyDrawer.value = true;
  try {
    const result = await readRun(id);
    if (request === detailRequest) detail.value = result;
  } catch (e) {
    if (request === detailRequest) detailError.value = reason(e);
  }
}

function answerParts(turn: ChatRun) {
  return turn.answer.split(/(\[\d+\])/).map(text => ({
    text,
    citation: text.startsWith('[') ? turn.citations.find(item => `[${item.number}]` === text) : undefined
  }));
}

function location(hit: Evidence) {
  const { documentId, versionId, chunkId } = hit.source;
  return { name: 'knowledge' as const, query: { libraryId: libraryId(), documentId, versionId, chunkId } };
}

function label(hit: Evidence) {
  return [
    hit.source.documentName,
    `v${hit.source.versionNumber}`,
    locationLabel(hit.source.location, hit.source.heading) || `片段 ${hit.source.ordinal}`
  ].join(' · ');
}

watch(
  () => turns.value.at(-1)?.answer,
  async () => {
    const panel = transcript.value;
    if (!panel || panel.scrollHeight - panel.clientHeight - panel.scrollTop > 80) return;
    await nextTick();
    panel.scrollTop = panel.scrollHeight;
  }
);

onMounted(async () => {
  try {
    await refreshThreads();
    const previous = localStorage.getItem(storageKey);
    if (previous && threads.value.some(t => t.threadId === previous)) await load(previous);
    else newThread();
  } catch (e) {
    newThread();
    error.value = reason(e);
  }
});

onUnmounted(() => {
  selection += 1;
  clearTimeout(poll);
  stream?.abort();
});
</script>

<template>
  <main class="workbench">
    <header><h1>问答工作台</h1></header>
    <div class="workspace">
      <aside class="panel">
        <div class="bar">
          <h2>会话</h2>
          <ElButton size="small" :disabled="active" @click="newThread">新会话</ElButton>
        </div>
        <p v-if="!threads.length" class="muted">还没有问答记录</p>
        <button
          v-for="item in threads"
          :key="item.threadId"
          class="thread"
          :class="{ current: item.threadId === selected }"
          :disabled="active"
          @click="load(item.threadId)"
        >
          {{ item.title }}
        </button>
      </aside>

      <section class="panel conversation" aria-label="知识库问答">
        <div v-if="!turns.length" class="intro">
          <h2>向知识库提问</h2>
          <p>
            从
            <RouterLink :to="{ name: 'knowledge' }">知识库</RouterLink>
            上传文档后即可提问。回答中的编号可打开原文。
          </p>
        </div>
        <div ref="transcript" class="transcript">
          <article v-for="turn in turns" :key="turn.runId || 'pending'" class="turn">
            <h3>{{ turn.question }}</h3>
            <div class="answer" :class="{ muted: turn.status === 'failed' }">
              <template v-for="(part, index) in answerParts(turn)" :key="index">
                <RouterLink v-if="part.citation" :to="location(part.citation)" :title="label(part.citation)">
                  {{ part.text }}
                </RouterLink>
                <template v-else>{{ part.text }}</template>
              </template>
            </div>
            <p v-if="turn.status === 'running'" role="status" class="muted">{{ progress }}</p>
            <ElButton v-if="turn.runId && turn.status !== 'running'" size="small" text @click="showRun(turn.runId)">
              运行记录
            </ElButton>
          </article>
        </div>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <div class="rerank-option">
          <ElSwitch v-model="rewrite" :disabled="active" aria-label="查询改写" active-text="查询改写" />
          <ElSwitch v-model="rerank" :disabled="active" aria-label="本地重排序" active-text="本地重排序" />
          <small>改写可补全追问、拆分多项需求。检索词和排名可在运行记录中查看。</small>
        </div>
        <form class="composer" @submit.prevent="submit">
          <ElInput
            v-model="question"
            type="textarea"
            :rows="2"
            maxlength="512"
            resize="vertical"
            aria-label="问题"
            placeholder="输入问题，或继续追问…"
            @keydown.ctrl.enter.prevent="submit"
            @keydown.meta.enter.prevent="submit"
          />
          <ElButton type="primary" native-type="submit" :disabled="!question.trim() || active" :loading="active">
            发送
          </ElButton>
        </form>
      </section>
    </div>

    <ElDrawer v-model="historyDrawer" title="运行记录" size="min(620px, 96vw)">
      <p v-if="detailError" role="alert" class="error">{{ detailError }}</p>
      <template v-else-if="detail">
        <h3>{{ detail.run.question }}</h3>
        <dl>
          <dt>runId</dt>
          <dd>{{ detail.run.runId }}</dd>
          <dt>聊天模型</dt>
          <dd>{{ detail.run.model }}</dd>
        </dl>
        <section v-if="detail.rewrite" class="trace">
          <h3>查询改写</h3>
          <p>原问题 · {{ detail.run.question }}</p>
          <small>
            {{ rewriteStatus[detail.rewrite.status] }} · 参考 {{ detail.rewrite.contextTurns }} 轮提问 ·
            {{ detail.rewrite.ms }} ms
          </small>
        </section>
        <section v-for="step in detail.searches" :key="step.step" class="trace">
          <h3>
            检索 {{ step.step }}
            <template v-if="detail.rewrite">
              ·
              {{
                step.step > detail.rewrite.queries.length
                  ? 'Agent 补充'
                  : step.step === detail.rewrite.queries.length
                    ? '原问检索'
                    : '改写检索'
              }}
            </template>
          </h3>
          <p>{{ step.query }}</p>
          <small v-if="step.trace">{{ describeTrace(step.trace) }}</small>
          <p v-if="!step.hits.length" class="muted">{{ step.finishedAt ? '没有命中片段' : '检索未完成' }}</p>
          <ol>
            <li v-for="hit in step.hits" :key="hit.source.chunkId">
              <RouterLink :to="location(hit)">{{ label(hit) }}</RouterLink>
              <small>{{ describeRanking(hit) }} · {{ hit.number ? `交给 Agent [${hit.number}]` : '仅为候选' }}</small>
            </li>
          </ol>
        </section>
        <section class="trace">
          <h3>最终引用</h3>
          <p v-if="!detail.run.citations.length" class="muted">无</p>
          <p v-for="hit in detail.run.citations" :key="hit.number">
            <RouterLink :to="location(hit)">[{{ hit.number }}] {{ label(hit) }}</RouterLink>
            <small v-if="hit.excerpt" class="excerpt">{{ hit.excerpt }}</small>
          </p>
        </section>
      </template>
      <p v-else>正在读取运行记录…</p>
    </ElDrawer>
  </main>
</template>

<style scoped>
.workbench {
  padding: 24px;
  color: var(--el-text-color-primary);
}
h1 {
  margin-bottom: 16px;
  font-size: 26px;
  font-weight: 650;
}
h2,
h3 {
  font-weight: 600;
}
h2 {
  font-size: 18px;
}
h3 {
  font-size: 16px;
}
.workspace {
  display: grid;
  grid-template-columns: minmax(180px, 1fr) minmax(0, 3fr);
  gap: 18px;
  align-items: start;
}
.panel {
  padding: 18px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-light);
  border-radius: 10px;
}
.bar,
.composer {
  display: flex;
  align-items: center;
  gap: 12px;
}
.bar {
  justify-content: space-between;
  margin-bottom: 12px;
}
.thread {
  display: block;
  width: 100%;
  padding: 10px;
  border-radius: 6px;
  text-align: left;
  overflow-wrap: anywhere;
}
.thread.current,
.thread:hover {
  background: var(--el-fill-color-light);
}
.thread.current,
a {
  color: var(--el-color-primary);
}
.intro {
  padding: 20px 0;
}
.intro p,
.muted,
small,
dt {
  color: var(--el-text-color-secondary);
}
.turn,
.trace {
  padding: 14px 0;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
.excerpt {
  white-space: pre-line;
}
.transcript {
  max-height: 59vh;
  overflow-y: auto;
}
.answer {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  line-height: 1.8;
  margin: 8px 0;
}
a:hover {
  text-decoration: underline;
}
.rerank-option {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 12px;
  margin: 12px 0 8px;
}
.error {
  color: var(--el-color-danger);
}
dl,
.trace p {
  margin: 8px 0;
}
dd {
  margin-bottom: 6px;
  overflow-wrap: anywhere;
}
small {
  display: block;
}
li {
  margin: 8px 0;
}
@media (max-width: 720px) {
  .workbench {
    padding: 12px;
  }
  .workspace {
    grid-template-columns: 1fr;
  }
}
</style>
