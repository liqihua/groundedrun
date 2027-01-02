import { runLabels, stepLabels, toolLabel } from '@/service/api/agent';
import { stages } from '@/service/api/quality';
import type { Stage, Usage } from '@/service/api/traces';

export const flags: Record<string, string> = {
  NO_LEDGER: '缺少历史账本',
  BLOCKED: '请求被拦截',
  MODEL_ERROR: '模型异常',
  MISSING_USAGE: '用量缺失',
  RUN_ERROR: '未完整执行',
  STAGE_ISSUE: '阶段异常或回退',
  SLOW: '慢请求',
  HIGH_COST: '单次费用偏高',
  FAILURE_RATE: '失败率超阈值',
  BUDGET_80: '已达费用预算的 80%'
};
export const statuses: Record<string, string> = {
  ...runLabels,
  ...stepLabels,
  insufficient: '资料不足',
  fallback: '已回退',
  rejected: '未通过',
  skipped: '已跳过'
};
export const statusText = (s: string) => statuses[s.toLowerCase()] || s;
export const timeText = (ms: number | null) => {
  if (ms === null) return '—';
  return ms >= 1000 ? `${(ms / 1000).toFixed(2)} s` : `${ms.toFixed(2)} ms`;
};
export function money(amount: string | null) {
  if (amount === null) return '—';
  const [whole, decimal] = amount.split('.');
  const digits = decimal?.replace(/0+$/, '');
  return `¥${whole}${digits ? `.${digits}` : ''}`;
}
export function spend(u: Usage, alerts: string[] = []) {
  if (alerts.includes('NO_LEDGER')) return '未采集';
  if (u.pending || u.missing) return u.calls === u.pending + u.missing ? '待核算' : `${money(u.knownCost)}（部分）`;
  return money(u.knownCost);
}
const routes: Record<string, string> = {
  direct: '直接执行',
  react: 'ReAct',
  planned: '结构化规划',
  clarify: '请求澄清'
};
const purposes: Record<string, string> = {
  'AGENT.plan': '任务规划',
  'AGENT.react': 'ReAct 推理',
  'EMBEDDING.memory': '记忆召回',
  'EMBEDDING.memory_index': '记忆保存',
  'EMBEDDING.memory_preview': '记忆预览',
  'EMBEDDING.intent': '意图匹配',
  'EMBEDDING.recall': '经验召回',
  'EMBEDDING.search': '检索向量化'
};
export function purposeLabel(purpose: string) {
  return purposes[purpose] || (purpose.startsWith('QA.') && stages[purpose.slice(3)]) || purpose;
}
export function stageLabel(stage: Stage) {
  const name = stage.name || '';
  if (stage.category === 'RAG') return stages[name] || name;
  if (stage.category === 'AGENT') return `执行路由 · ${routes[name] || name}`;
  if (stage.category === 'SKILL')
    return name.replaceAll('(KEYWORD)', '（关键词）').replaceAll('(NAME)', '（技能名）') || '未命中绑定技能';
  return stage.category === 'TOOL' ? toolLabel(name) : name;
}
