<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { recallStates } from '@/service/api/experience';
import { rewriteStatus, sourceLabel, sourceLink } from '@/service/api/quality';
import type { Feedback } from '@/service/api/quality';
import { scopeQuery, threadKey } from '@/service/api/local';
import { ask, listThreads, readThread } from '@/service/api/chat';
import type { ChatRun, ThreadInfo } from '@/service/api/chat';
import MemoryManager from '@/components/memory/memory-manager.vue';
import RunDrawer from '@/components/quality/run-drawer.vue';
import AnswerFeedback from '@/components/quality/answer-feedback.vue';

const threads = ref<ThreadInfo[]>([]);
const turns = ref<ChatRun[]>([]);
const selected = ref('');
const question = ref('');
const rerank = ref(false);
const rewrite = ref(false);
const experience = ref(false);
const memory = ref(false);
const memoryCount = ref<number>();
watch(selected, () => {
  memory.value = false;
  memoryCount.value = undefined;
});
const drawer = ref<InstanceType<typeof RunDrawer>>();
const busy = ref(false);
const progress = ref('');
const transcript = ref<HTMLElement>();
const error = ref('');
const active = computed(() => busy.value || turns.value.some(turn => turn.status === 'running'));
const storageKey = threadKey();
let mounted = true;
let stream: AbortController | undefined;
let poll: ReturnType<typeof setTimeout>;
let selection = 0;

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
  sessionStorage.setItem(storageKey, id);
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
  sessionStorage.setItem(storageKey, selected.value);
  turns.value = [];
  question.value = '';
  error.value = '';
  busy.value = false;
}

async function submit() {
  const text = question.value.trim();
  if (!text || active.value || !selected.value) return;
  const thread = selected.value;
  memoryCount.value = undefined;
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
      {
        thread,
        question: text,
        signal: controller.signal,
        rerank: rerank.value,
        rewrite: rewrite.value,
        experience: experience.value,
        memory: memory.value
      },
      event => {
        if (controller.signal.aborted) return;
        switch (event.type) {
          case 'started':
            turn.runId = event.data.runId;
            if (!threads.value.some(t => t.threadId === thread)) {
              threads.value.unshift({ threadId: thread, title: text });
            }
            break;
          case 'memory':
            memoryCount.value = event.data.count;
            break;
          case 'experience':
            progress.value = recallStates[event.data.status];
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

function updateFeedback(id: string, feedback: Feedback | null) {
  const turn = turns.value.find(row => row.runId === id);
  if (turn) turn.feedback = feedback;
}

function answerParts(turn: ChatRun) {
  return turn.answer.split(/(\[\d+\])/).map(text => ({
    text,
    citation: text.startsWith('[') ? turn.citations.find(item => `[${item.number}]` === text) : undefined
  }));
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
    if (!mounted) return;
    const previous = sessionStorage.getItem(storageKey);
    if (previous && threads.value.some(t => t.threadId === previous)) await load(previous);
    else newThread();
  } catch (e) {
    if (!mounted) return;
    newThread();
    error.value = reason(e);
  }
});

onBeforeUnmount(() => {
  mounted = false;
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
            <RouterLink :to="{ name: 'knowledge', query: scopeQuery() }">知识库</RouterLink>
            上传文档后即可提问。回答中的编号可打开原文。
          </p>
        </div>
        <div ref="transcript" class="transcript">
          <article v-for="turn in turns" :key="turn.runId || 'pending'" class="turn">
            <h3>{{ turn.question }}</h3>
            <div class="answer" :class="{ muted: turn.status === 'failed' }">
              <template v-for="(part, index) in answerParts(turn)" :key="index">
                <RouterLink
                  v-if="part.citation"
                  :to="sourceLink(part.citation.source)"
                  :title="sourceLabel(part.citation.source)"
                >
                  {{ part.text }}
                </RouterLink>
                <template v-else>{{ part.text }}</template>
              </template>
            </div>
            <p v-if="turn.status === 'running'" role="status" class="muted">{{ progress }}</p>
            <AnswerFeedback :run="turn" @changed="turn.feedback = $event" />
            <ElButton
              v-if="turn.runId && turn.status !== 'running'"
              size="small"
              text
              @click="drawer?.open(turn.runId)"
            >
              运行记录
            </ElButton>
          </article>
        </div>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <div class="rerank-option">
          <MemoryManager
            v-model="memory"
            :target="{ threadId: turns.length ? selected : undefined }"
            :count="memoryCount"
            :disabled="active"
          />
          <ElSwitch v-model="experience" :disabled="active" aria-label="经验辅助" active-text="经验辅助" />
          <ElSwitch v-model="rewrite" :disabled="active" aria-label="查询改写" active-text="查询改写" />
          <ElSwitch v-model="rerank" :disabled="active" aria-label="本地重排序" active-text="本地重排序" />
          <small>按需选用一条经验辅助检索。已补全的追问默认跳过自动改写，回答仍以原文为依据。</small>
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

    <RunDrawer ref="drawer" @changed="updateFeedback" />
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
small {
  color: var(--el-text-color-secondary);
}
.turn {
  padding: 14px 0;
  border-bottom: 1px solid var(--el-border-color-lighter);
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
small {
  display: block;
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
