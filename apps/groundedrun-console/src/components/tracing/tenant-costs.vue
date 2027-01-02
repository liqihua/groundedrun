<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, shallowRef } from 'vue';
import { ApiError } from '@/service/api/local';
import type { Tenant } from '@/service/api/tenants';
import { tenantReport } from '@/service/api/traces';
import type { TenantReport } from '@/service/api/traces';
import { flags, spend, timeText } from './format';

const props = defineProps<{ tenant: Tenant }>();
const emit = defineEmits<{ close: []; revoked: [] }>();
const month = ref(new Date().toISOString().slice(0, 7));
const report = shallowRef<TenantReport>();
const busy = ref(false);
const error = ref('');
const purposes: Record<string, string> = {
  QA: '问答',
  AGENT: 'Agent',
  EVALUATION: '评测',
  EMBEDDING: '本地向量化',
  EXPERIENCE: '经验',
  TEST: '模型测试'
};
let active: AbortController | undefined;

async function load() {
  active?.abort();
  report.value = undefined;
  error.value = '';
  if (!month.value) {
    busy.value = false;
    return;
  }
  active = new AbortController();
  const { signal } = active;
  busy.value = true;
  try {
    const data = await tenantReport(props.tenant.id, month.value, signal);
    if (!signal.aborted) report.value = data;
  } catch (e) {
    if (signal.aborted) return;
    if (e instanceof ApiError && [403, 404].includes(e.status)) emit('revoked');
    else error.value = e instanceof Error ? e.message : '查询租户成本失败';
  } finally {
    if (!signal.aborted) busy.value = false;
  }
}
onMounted(load);
onBeforeUnmount(() => active?.abort());
</script>

<template>
  <ElDrawer :model-value="true" title="租户成本与告警" size="min(1180px, 100vw)" append-to-body @close="emit('close')">
    <section class="trace-panel tenant-costs">
      <header>
        <h3>{{ tenant.name }}</h3>
        <label class="end">
          账期（UTC）
          <input v-model="month" type="month" min="2000-01" max="9999-12" @change="load" />
        </label>
        <ElButton type="primary" :disabled="!month" @click="load">刷新成本</ElButton>
      </header>
      <ElAlert v-if="error" type="error" :title="error" :closable="false" />
      <p v-if="busy" class="empty-note">正在汇总用量…</p>
      <template v-if="report">
        <div class="cards">
          <div>
            模型估算费用
            <strong>{{ spend(report.totals.usage) }}</strong>
            <small>按调用时的单价计算</small>
          </div>
          <div>
            聊天模型调用
            <strong>{{ report.totals.usage.calls }} 次</strong>
            <small>拦截 {{ report.totals.usage.blocked }} · 待结算 {{ report.totals.usage.pending }}</small>
          </div>
          <div>
            已知输入 / 输出 Token
            <strong>{{ report.totals.usage.inputTokens }} / {{ report.totals.usage.outputTokens }}</strong>
            <small>聊天用量缺失 {{ report.totals.usage.missing }} 次</small>
          </div>
          <div>
            问答和 Agent 运行
            <strong>{{ report.totals.runs }} 次</strong>
            <small>失败 {{ report.totals.failures }} · 中断或部分完成 {{ report.totals.partial }}</small>
          </div>
          <div>
            完成耗时 P95
            <strong>{{ timeText(report.totals.p95Ms) }}</strong>
            <small>慢请求 {{ report.totals.slow }} 次</small>
          </div>
        </div>
        <span v-for="flag in report.totals.alerts" :key="flag" class="pill">{{ flags[flag] }}</span>
        <h4>工作空间用量与告警</h4>
        <small>
          慢请求 ≥ {{ timeText(report.thresholds.slowMs) }} · 失败率 ≥ {{ report.thresholds.failurePercent }}%（失败数 /
          已结束数） · 当月已知费用达到工作空间限额的 80% 时提示。历史月份不显示当前限额。
        </small>
        <div class="table-wrap">
          <table>
            <thead>
              <tr>
                <th>工作空间</th>
                <th>运行数 / 慢请求</th>
                <th>失败 / 已结束</th>
                <th>耗时 P95</th>
                <th>聊天调用 / 拦截</th>
                <th>输入 / 输出 Token</th>
                <th>费用 / 月限额</th>
                <th>告警</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="w in report.workspaces" :key="w.workspaceId || ''">
                <td class="wrap">
                  <strong>{{ w.name }}</strong>
                  <small v-if="w.archived">已归档</small>
                </td>
                <td>{{ w.runs }} / {{ w.slow }}</td>
                <td>
                  {{ w.failures }} / {{ w.finished }}
                  <small>中断或部分完成 {{ w.partial }}</small>
                </td>
                <td>{{ timeText(w.p95Ms) }}</td>
                <td>
                  {{ w.usage.calls }} / {{ w.usage.blocked }}
                  <small>模型异常 {{ w.usage.errors }} · 待结算 {{ w.usage.pending }}</small>
                </td>
                <td>
                  {{ w.usage.inputTokens }} / {{ w.usage.outputTokens }}
                  <small>向量化 {{ w.usage.embeddingTokens }} Token</small>
                </td>
                <td>{{ spend(w.usage) }} / {{ w.costLimit === null ? '—' : '¥' + w.costLimit }}</td>
                <td class="wrap">
                  <span v-for="flag in w.alerts" :key="flag" class="pill">{{ flags[flag] }}</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <h4>按调用用途汇总</h4>
        <div v-if="report.workloads.length" class="table-wrap">
          <table>
            <thead>
              <tr>
                <th>用途</th>
                <th>聊天 / 向量化</th>
                <th>输入 / 输出 Token</th>
                <th>向量化 Token</th>
                <th>拦截 / 异常</th>
                <th>待结算 / 用量缺失</th>
                <th>估算费用</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="g in report.workloads" :key="g.purpose">
                <td>{{ purposes[g.purpose] || g.purpose }}</td>
                <td>{{ g.usage.calls }} / {{ g.usage.embeddings }}</td>
                <td>{{ g.usage.inputTokens }} / {{ g.usage.outputTokens }}</td>
                <td>{{ g.usage.embeddingTokens }}</td>
                <td>{{ g.usage.blocked }} / {{ g.usage.errors }}</td>
                <td>{{ g.usage.pending }} / {{ g.usage.missing + g.usage.embeddingMissing }}</td>
                <td>{{ spend(g.usage) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else class="empty-note">本月暂无模型调用记录</p>
        <small>
          运行按开始时间统计，限个人问答和
          Agent。账本按调用时间统计，含评测、模型测试和文档索引。本地向量化按零费用记录。仅汇总已知费用，不含第三方 MCP
          账单。
        </small>
      </template>
    </section>
  </ElDrawer>
</template>

<style scoped src="./trace.css"></style>

<style scoped>
input {
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  padding: 5px 9px;
  background: var(--el-bg-color);
}
</style>
