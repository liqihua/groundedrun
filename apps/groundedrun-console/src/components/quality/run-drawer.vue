<script setup lang="ts">
import { computed, ref } from 'vue';
import { useRoute } from 'vue-router';
import { experienceSources } from '@/service/api/experience';
import { scopeQuery } from '@/service/api/local';
import { readRun } from '@/service/api/chat';
import type { RunDetail } from '@/service/api/chat';
import {
  dateTime,
  duration,
  reasons,
  rewriteStatus,
  sourceLabel,
  sourceLink,
  stages,
  statuses,
  tokens
} from '@/service/api/quality';
import type { Feedback } from '@/service/api/quality';
import { describeRanking, describeTrace, modes } from '@/service/api/retrieval';
import TraceLink from '@/components/tracing/trace-link.vue';
import RecallTrace from './recall-trace.vue';
import CaseEditor from './case-editor.vue';
import AnswerFeedback from './answer-feedback.vue';

const emit = defineEmits<{ changed: [id: string, feedback: Feedback | null] }>();
const editor = ref<InstanceType<typeof CaseEditor>>();
const visible = ref(false);
const route = useRoute();
const canExtract = ref(false);
const error = ref('');
const detail = ref<RunDetail>();
const experienceStep = computed(() => detail.value?.spans.find(step => step.stage === 'experience'));
const states = { ok: '完成', failed: '失败', rejected: '未通过', skipped: '跳过', fallback: '回退' };
function searchLabel(run: RunDetail, step: RunDetail['searches'][number]) {
  if (step.trace?.recall?.strategy === 'recovery') return '互补证据补查';
  if (step.trace?.recall?.strategy === 'section') return '章节补查';
  if (
    run.intent &&
    (run.intent.inherited || run.intent.queries.length > 1) &&
    run.intent.queries.includes(step.query)
  ) {
    return '上下文补全';
  }
  if (run.rewrite) {
    if (step.step > run.rewrite.queries.length) return 'Agent 补充';
    return step.step === run.rewrite.queries.length ? '原问检索' : '模型改写';
  }
  if (step.query === run.run.question) return '原问检索';
  return step.step === 1 ? '结合上文' : 'Agent 补充';
}
let requestId = 0;
async function open(id: string) {
  requestId += 1;
  const request = requestId;
  visible.value = true;
  detail.value = undefined;
  canExtract.value = false;
  error.value = '';
  try {
    const data = await readRun(id);
    if (request !== requestId) return;
    detail.value = data;
    if (route.name !== 'quality_experience' && data.run.status !== 'running') {
      const available = await experienceSources(1, '', id).catch(() => null);
      if (request === requestId) canExtract.value = Boolean(available?.total);
    }
  } catch (e) {
    if (request === requestId) error.value = e instanceof Error ? e.message : '读取运行记录失败';
  }
}
async function changed(feedback: Feedback | null) {
  if (!detail.value) return;
  detail.value.run.feedback = feedback;
  emit('changed', detail.value.run.runId, feedback);
  const id = detail.value.run.runId;
  if (route.name === 'quality_experience') return;
  const available = await experienceSources(1, '', id).catch(() => null);
  if (detail.value?.run.runId === id) canExtract.value = Boolean(available?.total);
}
defineExpose({ open });
</script>

<template>
  <ElDrawer v-model="visible" title="运行记录" size="min(720px, 96vw)" destroy-on-close>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <div v-else-if="detail" class="record">
      <div class="meta">
        <ElTag size="small">{{ statuses[detail.run.status] }}</ElTag>
        <span>{{ dateTime(detail.run.createdAt) }}</span>
        <RouterLink
          v-if="canExtract"
          :to="{ name: 'quality_experience', query: { ...scopeQuery(), runId: detail.run.runId } }"
        >
          提取经验
        </RouterLink>
        <TraceLink v-if="!detail.evaluation" :run-id="detail.run.runId" />
        <ElButton v-if="detail.run.status === 'running'" size="small" @click="open(detail.run.runId)">刷新</ElButton>
      </div>
      <h2>{{ detail.run.question }}</h2>
      <p class="answer">{{ detail.run.answer }}</p>
      <ElTag v-if="detail.evaluation" type="info">评测运行</ElTag>
      <AnswerFeedback v-else :run="detail.run" @changed="changed" />
      <div v-if="detail.run.feedback" class="feedback">
        <ElButton type="primary" link @click="editor?.open('', undefined, detail.run)">转为评测样例</ElButton>
        <small>我的反馈 · {{ dateTime(detail.run.feedback.updatedAt) }}</small>
        <p v-if="detail.run.feedback.reason">{{ reasons[detail.run.feedback.reason] }}</p>
        <p v-if="detail.run.feedback.correction">建议答案 · {{ detail.run.feedback.correction }}</p>
        <p v-if="detail.run.feedback.note">补充说明 · {{ detail.run.feedback.note }}</p>
        <RouterLink v-if="detail.run.feedback.source" :to="sourceLink(detail.run.feedback.source)">
          纠错原文 · {{ sourceLabel(detail.run.feedback.source) }}
        </RouterLink>
      </div>
      <dl>
        <dt>Run ID</dt>
        <dd>{{ detail.run.runId }}</dd>
        <dt>聊天模型</dt>
        <dd>{{ detail.run.model }}</dd>
        <dt>提示词版本</dt>
        <dd>{{ detail.metrics.promptVersion || '—' }}</dd>
        <dt>检索策略</dt>
        <dd>
          {{ detail.metrics.searchMode ? modes[detail.metrics.searchMode] : '—'
          }}{{ detail.metrics.rewriteEnabled ? ' · 查询改写' : '' }}
        </dd>
        <template v-if="experienceStep">
          <dt>经验决策</dt>
          <dd>{{ experienceStep.summary || states[experienceStep.status] }}</dd>
        </template>
      </dl>
      <section v-if="detail.intent" class="trace">
        <h3>本轮意图 · {{ detail.intent.inherited ? '沿用并更新上文' : '独立提问' }}</h3>
        <p>
          {{ [detail.intent.topic, detail.intent.subject, ...detail.intent.items, detail.intent.intent].join(' · ') }}
        </p>
        <p v-if="detail.intent.inherited || detail.intent.queries.length > 1">
          补全问题 · {{ detail.intent.queries.join(' / ') }}
        </p>
      </section>
      <div class="metrics">
        <div>
          <small>总耗时</small>
          <b>{{ duration(detail.metrics.durationMs) }}</b>
        </div>
        <div>
          <small>首字耗时</small>
          <b>{{ duration(detail.metrics.firstTokenMs) }}</b>
        </div>
        <div>
          <small>Token 输入 / 输出</small>
          <b>{{ tokens(detail.metrics) }}</b>
        </div>
      </div>
      <section class="trace">
        <h3>执行过程</h3>
        <small v-if="!detail.spans.length">
          {{ detail.run.status === 'running' ? '运行结束后可查看完整追踪' : '此记录没有阶段追踪数据' }}
        </small>
        <template v-else>
          <small>首字耗时截至首个非空回答增量。Agent 耗时含工具调用，Token 只统计模型已上报的用量。</small>
          <div v-for="span in detail.spans" :key="span.sequence" class="span" :class="span.status">
            <div class="meta">
              <strong>{{ stages[span.stage] || span.stage }}</strong>
              <span class="status">{{ states[span.status] }}</span>
              <span class="elapsed">{{ duration(span.durationMs) }}</span>
            </div>
            <div class="track">
              <div
                :style="{
                  marginLeft: (span.startMs / (detail.metrics.durationMs || 1)) * 100 + '%',
                  width: (span.durationMs / (detail.metrics.durationMs || 1)) * 100 + '%'
                }"
              ></div>
            </div>
            <small>
              +{{ duration(span.startMs) }} · {{ span.summary }}
              <template v-if="span.inputTokens !== null || span.outputTokens !== null">
                · {{ tokens(span) }} Token
              </template>
            </small>
            <p v-if="span.argument && span.stage !== 'context'">
              {{ span.stage === 'understanding' ? '理解结果' : '工具参数' }} · {{ span.argument }}
            </p>
            <template v-if="span.stage === 'searchKnowledge' && span.step">
              <p v-for="hit in detail.searches[span.step - 1]?.hits.filter(h => h.excerpt)" :key="hit.source.chunkId">
                <RouterLink :to="sourceLink(hit.source)">[{{ hit.number }}] {{ sourceLabel(hit.source) }}</RouterLink>
                <small class="excerpt">{{ hit.excerpt }}</small>
              </p>
            </template>
            <template v-if="span.stage === 'retrieval' && span.step">
              <small v-if="detail.searches[span.step - 1]?.trace">
                {{ describeTrace(detail.searches[span.step - 1].trace!) }}
              </small>
            </template>
          </div>
        </template>
      </section>
      <section v-if="detail.experiences?.length" class="trace">
        <h3>经验辅助 · {{ detail.experiences.length }} 条</h3>
        <small>以下做法仅供改写参考，实际检索词见下方记录。</small>
        <div v-for="hit in detail.experiences" :key="hit.id">
          <b>{{ hit.name }} · v{{ hit.version }}</b>
          <small>{{ hit.backend }} · 相似度 {{ hit.score.toFixed(3) }}</small>
          <p>{{ hit.guidance }}</p>
        </div>
      </section>
      <section v-if="detail.rewrite" class="trace">
        <h3>查询改写</h3>
        <p>原问题 · {{ detail.run.question }}</p>
        <small>
          {{ rewriteStatus[detail.rewrite.status] }} · 参考 {{ detail.rewrite.contextTurns }} 轮提问 ·
          {{ detail.rewrite.ms }} ms
        </small>
      </section>
      <section v-for="step in detail.searches" :key="step.step" class="trace">
        <h3>检索 {{ step.step }} · {{ searchLabel(detail, step) }}</h3>
        <p>{{ step.query }}</p>
        <small v-if="step.trace">{{ describeTrace(step.trace) }}</small>
        <RecallTrace v-if="step.trace?.recall" :recall="step.trace.recall" />
        <p v-if="!step.hits.length" class="muted">{{ step.finishedAt ? '没有命中片段' : '检索未完成' }}</p>
        <ol>
          <li v-for="hit in step.hits" :key="hit.source.chunkId">
            <RouterLink :to="sourceLink(hit.source)">{{ sourceLabel(hit.source) }}</RouterLink>
            <small>
              <template v-if="step.trace?.recall?.strategy === 'recovery'">同版本互补原文</template>
              <template v-else>
                {{ step.trace?.recall?.strategy === 'section' ? '同版本相邻原文' : describeRanking(hit) }}
              </template>
              ·
              {{ hit.number ? `交给 Agent [${hit.number}]` : '仅为候选' }}
            </small>
            <details v-if="hit.text">
              <summary>查看{{ hit.excerpt ? '核验原句' : '候选片段' }}</summary>
              <p>{{ hit.excerpt || hit.text }}</p>
            </details>
          </li>
        </ol>
      </section>
      <section class="trace">
        <h3>最终引用</h3>
        <p v-if="!detail.run.citations.length" class="muted">无</p>
        <p v-for="hit in detail.run.citations" :key="hit.number">
          <RouterLink :to="sourceLink(hit.source)">[{{ hit.number }}] {{ sourceLabel(hit.source) }}</RouterLink>
          <small v-if="hit.excerpt" class="excerpt">{{ hit.excerpt }}</small>
        </p>
      </section>
    </div>
    <p v-else>正在读取运行记录…</p>
  </ElDrawer>
  <CaseEditor ref="editor" />
</template>

<style scoped>
.record {
  overflow-wrap: anywhere;
  line-height: 1.65;
  color: var(--el-text-color-primary);
}
h2 {
  font-size: 18px;
  font-weight: 600;
  margin: 12px 0 6px;
}
h3 {
  font-size: 16px;
  font-weight: 600;
}
p,
li {
  margin: 7px 0;
}
small,
.status,
dt {
  display: block;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
.answer,
.excerpt,
.feedback p,
details p {
  white-space: pre-wrap;
}
a,
summary {
  color: var(--el-color-primary);
  cursor: pointer;
}
a:hover {
  text-decoration: underline;
}
.feedback,
.metrics {
  background: var(--el-fill-color-light);
  border-radius: 8px;
  padding: 14px;
  margin: 12px 0;
}
dl {
  display: grid;
  grid-template-columns: 96px 1fr;
  gap: 5px;
  margin: 16px 0;
}
.metrics {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.metrics b {
  font-size: 17px;
  font-variant-numeric: tabular-nums;
}
.meta {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  font-size: 14px;
}
.elapsed {
  margin-left: auto;
  font-variant-numeric: tabular-nums;
}
.trace {
  padding: 14px 0;
  border-top: 1px solid var(--el-border-color-lighter);
}
.span {
  margin: 14px 0;
  --accent: var(--el-color-primary);
}
.track {
  overflow: hidden;
  background: var(--el-fill-color);
  border-radius: 5px;
  height: 5px;
  margin: 4px 0;
}
.track div {
  background: var(--accent);
  height: 100%;
  min-width: 3px;
}
.failed,
.error {
  --accent: var(--el-color-danger);
  color: var(--accent);
}
.fallback,
.rejected {
  --accent: var(--el-color-warning);
}
.skipped {
  --accent: var(--el-text-color-placeholder);
}
.status {
  color: var(--accent);
}
</style>
