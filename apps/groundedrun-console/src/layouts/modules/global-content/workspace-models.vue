<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue';
import { ApiError } from '@/service/api/local';
import type { Tenant, Workspace } from '@/service/api/tenants';
import { workspaceModels } from '@/service/api/workspace-models';
import type { ModelPolicy, Provider, Report } from '@/service/api/workspace-models';

const props = defineProps<{ tenant: Tenant; space: Workspace }>();
const emit = defineEmits<{ close: []; revoked: [] }>();
const controller = new AbortController();
const api = workspaceModels(props.tenant.id, props.space.id, controller.signal);
const providers = shallowRef<Provider[]>([]);
const form = ref<ModelPolicy>();
const saved = shallowRef<ModelPolicy>();
const month = ref(new Date().toISOString().slice(0, 7));
const report = shallowRef<Report>();
const busy = ref(false);
const error = ref('');
const notice = ref('');
const provider = computed(() => providers.value.find(p => p.id === form.value?.provider));
const dirty = computed(() => JSON.stringify(form.value) !== JSON.stringify(saved.value));
const stats = computed(() => report.value?.totals);
const statuses: Record<string, string> = {
  RUNNING: '调用中',
  COMPLETED: '已完成',
  FAILED: '失败',
  CANCELLED: '已取消',
  INTERRUPTED: '中断',
  BLOCKED: '已拦截'
};
const purposes: Record<string, string> = {
  QA: '问答',
  EVALUATION: '评测',
  AGENT: '诊断',
  EXPERIENCE: '经验',
  TEST: '连接',
  EMBEDDING: '向量',
  probe: '测试',
  understanding: '意图',
  review: '证据核验',
  agent: '回答',
  rewrite: '改写',
  react: '执行',
  plan: '规划',
  extract: '提取',
  search: '检索',
  document: '文档',
  experience: '经验',
  recall: '召回',
  intent: '意图'
};
const purpose = (name: string) =>
  name
    .split('.')
    .map(key => purposes[key] || key)
    .join(' · ');
const money = (amount: number | null) =>
  amount === null ? '—' : `¥${amount.toLocaleString('zh-CN', { maximumFractionDigits: 12 })}`;

function changeProvider() {
  if (!form.value) return;
  form.value.model = provider.value?.models[0] || '';
  form.value.inputPrice = 0;
  form.value.outputPrice = 0;
}

async function refresh() {
  report.value = undefined;
  const data = await api.usage(month.value);
  if (!controller.signal.aborted) report.value = data;
}

async function execute(action: 'load' | 'save' | 'test' | 'report') {
  if (busy.value) return;
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    if (action === 'load' || action === 'save') {
      const current = form.value;
      const data =
        action === 'save' && current
          ? await api.save({
              ...current,
              callLimit: current.callLimit ?? null,
              tokenLimit: current.tokenLimit ?? null,
              costLimit: current.costLimit ?? null
            })
          : await api.read();
      if (controller.signal.aborted) return;
      saved.value = data.policy;
      form.value = { ...data.policy };
      providers.value = data.providers;
      if (action === 'save') notice.value = '已保存，新任务将使用当前配置。';
    }
    if (action === 'test' && saved.value) {
      await api.test(saved.value.revision);
      notice.value = '测试调用成功';
    }
    await refresh();
  } catch (e) {
    if (controller.signal.aborted) return;
    if (e instanceof ApiError && [403, 404].includes(e.status)) {
      emit('revoked');
      return;
    }
    error.value = e instanceof Error ? e.message : '请求失败，请重试';
    if (action === 'test') await refresh().catch(() => undefined);
  } finally {
    busy.value = false;
  }
}
onMounted(() => execute('load'));
onBeforeUnmount(() => controller.abort());
</script>

<template>
  <ElDrawer :model-value="true" title="模型与用量" size="min(920px, 100vw)" append-to-body @close="emit('close')">
    <section class="models">
      <div class="line">
        <strong>{{ tenant.name }} / {{ space.name }}</strong>
        <ElButton :disabled="busy" @click="execute('load')">重新加载配置</ElButton>
      </div>
      <ElAlert v-if="error" :title="error" type="error" :closable="false" />
      <ElAlert v-if="notice" :title="notice" type="success" :closable="false" />
      <ElTabs v-if="form">
        <ElTabPane label="模型配置">
          <ElForm label-position="top" novalidate @submit.prevent="execute('save')">
            <fieldset :disabled="busy">
              <div class="line">
                <h3>工作空间聊天模型</h3>
                <ElSwitch v-model="form.enabled" active-text="启用" inactive-text="停用" />
              </div>
              <p>用于问答、诊断 Agent、经验提取与评测。切换外部服务后，问题、证据与工具结果可能发送给该供应商。</p>
              <div class="grid">
                <ElFormItem label="供应商">
                  <ElSelect v-model="form.provider" @change="changeProvider">
                    <ElOption v-for="p in providers" :key="p.id" :label="p.id + ' · ' + p.protocol" :value="p.id" />
                  </ElSelect>
                </ElFormItem>
                <ElFormItem label="聊天模型">
                  <ElSelect
                    v-model="form.model"
                    @change="
                      form.inputPrice = 0;
                      form.outputPrice = 0;
                    "
                  >
                    <ElOption v-for="name in provider?.models" :key="name" :label="name" :value="name" />
                  </ElSelect>
                </ElFormItem>
              </div>
              <p>
                {{
                  !provider
                    ? '当前供应商已撤销，请重新选择。'
                    : !provider.ready
                      ? '部署端尚未配置密钥。'
                      : provider.credential
                        ? '密钥由部署端绑定，已配置。'
                        : '此连接无需密钥。'
                }}
              </p>
              <h3>计价与月度预算</h3>
              <p>按每百万 Token 的人民币单价估算。切换模型后请重新核对单价，历史费用沿用调用时的价格。</p>
              <div class="grid">
                <ElFormItem label="输入单价（元）">
                  <ElInputNumber v-model="form.inputPrice" :controls="false" :min="0" :precision="6" />
                </ElFormItem>
                <ElFormItem label="输出单价（元）">
                  <ElInputNumber v-model="form.outputPrice" :controls="false" :min="0" :precision="6" />
                </ElFormItem>
                <ElFormItem label="调用次数上限">
                  <ElInputNumber
                    v-model="form.callLimit"
                    :controls="false"
                    :min="0"
                    :precision="0"
                    placeholder="不限"
                  />
                </ElFormItem>
                <ElFormItem label="Token 上限">
                  <ElInputNumber
                    v-model="form.tokenLimit"
                    :controls="false"
                    :min="0"
                    :precision="0"
                    placeholder="不限"
                  />
                </ElFormItem>
                <ElFormItem label="费用上限（元）">
                  <ElInputNumber
                    v-model="form.costLimit"
                    :controls="false"
                    :min="0"
                    :precision="6"
                    placeholder="不限"
                  />
                </ElFormItem>
              </div>
              <p>
                上限留空表示不限，0 表示禁止调用。按 UTC 自然月累计。设置 Token
                或费用上限后，前一次调用结算前会拦截并发调用，单次调用仍可能超过剩余额度。用量缺失时暂停后续调用。
              </p>
              <p>测试会向已保存的模型发送固定短消息，并计入用量。</p>
              <div class="buttons">
                <ElButton
                  native-type="submit"
                  type="primary"
                  :disabled="
                    !dirty || !provider || !Number.isFinite(form.inputPrice) || !Number.isFinite(form.outputPrice)
                  "
                >
                  保存配置
                </ElButton>
                <ElButton :disabled="dirty || !form.enabled || !provider?.ready" @click="execute('test')">
                  测试连接
                </ElButton>
              </div>
            </fieldset>
          </ElForm>
        </ElTabPane>
        <ElTabPane label="用量与费用">
          <div class="line">
            <ElDatePicker
              v-model="month"
              type="month"
              value-format="YYYY-MM"
              :clearable="false"
              :disabled="busy"
              @change="execute('report')"
            />
            <ElButton :loading="busy" @click="execute('report')">刷新用量</ElButton>
          </div>
          <template v-if="report && stats">
            <div class="stats">
              <div>
                聊天调用
                <strong>{{ stats.calls }}</strong>
              </div>
              <div>
                已知输入 Token
                <strong>{{ stats.inputTokens }}</strong>
              </div>
              <div>
                已知输出 Token
                <strong>{{ stats.outputTokens }}</strong>
              </div>
              <div>
                已知费用
                <strong>{{ money(stats.cost) }}</strong>
              </div>
            </div>
            <p>
              UTC 月度统计 · 进行中 {{ stats.running }} · 失败或中断 {{ stats.failed }} · 拦截 {{ stats.blocked }} ·
              用量缺失 {{ stats.missing }}
            </p>
            <ElAlert
              v-if="stats.missing"
              title="部分调用未返回完整用量，费用合计仅包含已知费用。"
              type="warning"
              :closable="false"
            />
            <h3>按模型与用途汇总</h3>
            <p>本地向量化单独统计，不占用聊天预算。缓存命中不计为新调用。</p>
            <ElTable :data="report.groups" empty-text="本月暂无调用">
              <ElTableColumn label="供应商 / 模型" min-width="166">
                <template #default="{ row }">{{ row.provider }} / {{ row.model }}</template>
              </ElTableColumn>
              <ElTableColumn label="用途" min-width="140">
                <template #default="{ row }">{{ purpose(row.purpose) }}</template>
              </ElTableColumn>
              <ElTableColumn prop="calls" label="次数" width="68" />
              <ElTableColumn prop="inputTokens" label="已知输入" width="94" />
              <ElTableColumn prop="outputTokens" label="已知输出" width="94" />
              <ElTableColumn label="已知费用" min-width="140">
                <template #default="{ row }">{{ money(row.cost) }}</template>
              </ElTableColumn>
            </ElTable>
            <h3>本月最近 50 次请求</h3>
            <ElTable :data="report.recent" empty-text="本月暂无记录">
              <ElTableColumn label="本地时间 / 用途" min-width="174">
                <template #default="{ row }">
                  {{ new Date(row.startedAt).toLocaleString() }}
                  <br />
                  {{ purpose(row.purpose) }}
                </template>
              </ElTableColumn>
              <ElTableColumn label="供应商 / 模型" min-width="158">
                <template #default="{ row }">{{ row.provider }} / {{ row.model }}</template>
              </ElTableColumn>
              <ElTableColumn label="状态" min-width="106">
                <template #default="{ row }">{{ statuses[row.status] }} {{ row.reason }}</template>
              </ElTableColumn>
              <ElTableColumn label="输入 / 输出" min-width="110">
                <template #default="{ row }">{{ row.inputTokens ?? '—' }} / {{ row.outputTokens ?? '—' }}</template>
              </ElTableColumn>
              <ElTableColumn label="单价（入 / 出）" min-width="128">
                <template #default="{ row }">{{ row.inputPrice }} / {{ row.outputPrice }}</template>
              </ElTableColumn>
              <ElTableColumn label="费用" min-width="130">
                <template #default="{ row }">{{ money(row.cost) }}</template>
              </ElTableColumn>
            </ElTable>
          </template>
        </ElTabPane>
      </ElTabs>
    </section>
  </ElDrawer>
</template>

<style scoped>
.models {
  color: var(--el-text-color-primary);
  overflow-wrap: anywhere;
}
.line,
.buttons {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-block: 12px;
}
.line {
  justify-content: space-between;
}
h3 {
  font-size: 16px;
  font-weight: 600;
  margin-block: 18px 6px;
}
p {
  color: var(--el-text-color-secondary);
  line-height: 1.7;
  margin-bottom: 12px;
}
.grid,
.stats {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 210px), 1fr));
  gap: 0 14px;
}
.grid :deep(.el-input-number) {
  width: 100%;
}
.stats {
  grid-template-columns: repeat(auto-fit, minmax(145px, 1fr));
  gap: 10px;
  margin: 18px 0 10px;
}
.stats div {
  padding: 14px;
  border-radius: 10px;
  background: var(--el-fill-color-light);
  color: var(--el-text-color-secondary);
}
.stats strong {
  display: block;
  font-size: 20px;
  margin-top: 6px;
  color: var(--el-text-color-primary);
}
</style>
