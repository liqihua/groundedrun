<script setup lang="ts">
import { computed } from 'vue';
import { routeLabels, skipLabels, toolLabels } from '@/service/api/agent';
import type { RunAudit } from '@/service/api/agent';
import TraceLink from '@/components/tracing/trace-link.vue';

const props = defineProps<{ detail: RunAudit }>();
const run = computed(() => props.detail.run);
const clarification: Record<string, string> = {
  UNCONFIRMED_SCOPE: '模型未能可靠确认范围，未执行查询。',
  DOCUMENT_REQUIRED: '需要完整的文档名称或 ID。',
  SOURCE_REQUIRED: '需要明确知识源的范围。',
  DOCUMENT_CHOICE: '文档未能唯一匹配。',
  CANDIDATE_CHANGED: '候选文档已发生变化。',
  DOCUMENT_MISSING: '未找到对应的文档。',
  INVALID_PROPOSAL: '模型提出的计划未通过校验，未执行查询。'
};
const selections: Record<string, string> = {
  DOCUMENT: '指定候选文档',
  EACH: '逐份判断',
  ANY_BOTH: '任一份满足就查两份',
  ALL_BOTH: '两份都满足才查两份',
  FIRST: '仅第一份满足时查第一份',
  SECOND: '仅第二份满足时查第二份'
};
const usage = computed(() => {
  const { startedCalls, modelCalls, inputTokens, outputTokens } = run.value;
  if (!startedCalls) return '未调用聊天模型';
  if (startedCalls !== modelCalls || inputTokens === null || outputTokens === null) return '用量不完整';
  const total = run.value.maxTotalTokens;
  const cap = total ? ` / ${total.toLocaleString()}` : '';
  return `${(inputTokens + outputTokens).toLocaleString() + cap} Token`;
});
</script>

<template>
  <section v-if="run.routeReason" class="decision" aria-label="执行决策">
    <p v-if="run.appId">
      {{ run.appDebug ? '草稿调试' : '发布版本' }} v{{ run.appVersion }} · {{ run.model }} · Agent {{ run.appId }}
    </p>
    <p v-for="skill in detail.skills" :key="skill.id">
      已加载技能 {{ skill.name }} · v{{ skill.version }} · {{ skill.reason === 'NAME' ? '技能名匹配' : '关键词匹配' }}
    </p>
    <TraceLink :run-id="run.runId" />
    <p>{{ routeLabels[run.routeReason] }}</p>
    <p v-if="run.clarificationReason && clarification[run.clarificationReason]">
      {{ clarification[run.clarificationReason] }}
    </p>
    <p v-if="run.resumeChoice">已确认 · {{ selections[run.resumeChoice] }}</p>
    <p class="usage">
      <span v-if="run.maxModelCalls">模型请求 {{ run.startedCalls }} / {{ run.maxModelCalls }} 次 ·</span>
      {{ usage }}
      <template v-if="run.maxModelCalls && run.maxInputTokens">
        · 输入上限 {{ run.maxInputTokens.toLocaleString() }} Token
      </template>
      <template v-if="run.timeoutMs">· 限时 {{ run.timeoutMs / 1000 }} 秒</template>
    </p>
    <p v-for="skip in detail.skipped" :key="skip.stepId" class="skip">
      第 {{ skip.stepId }} 步
      <template v-if="skip.targetIndex">· 文档 {{ skip.targetIndex }}</template>
      · 已跳过{{ toolLabels[skip.tool] }}（{{ skipLabels[skip.reason] }}
      <template v-if="skip.conditionLabel">· {{ skip.conditionLabel }}</template>
      ）
    </p>
  </section>
</template>

<style scoped>
.decision {
  padding: 12px 14px;
  margin: 14px 0;
  line-height: 1.75;
  border-left: 3px solid var(--el-color-primary);
  background: var(--el-color-primary-light-9);
  border-radius: 4px 8px 8px 4px;
  overflow-wrap: anywhere;
}
.usage,
.skip {
  color: var(--el-text-color-regular);
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}
</style>
