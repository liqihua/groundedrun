<script setup lang="ts">
import { ref, shallowRef } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import {
  actions,
  addExperience,
  categories,
  editExperience,
  experienceHistory,
  indexStates,
  readExperience,
  removeExperience,
  reviewExperience,
  states
} from '@/service/api/experience';
import type { Content, Decision, Entry, Revision, Source } from '@/service/api/experience';
import { problem } from '@/service/api/evaluation';
import { dateTime } from '@/service/api/quality';
import ExperienceSource from './experience-source.vue';

const emit = defineEmits<{ changed: [item?: Entry]; trace: [run: string] }>();
const visible = ref(false);
const editing = ref(false);
const busy = ref(false);
const error = ref('');
const entry = shallowRef<Entry>();
const source = shallowRef<Source>();
const history = shallowRef<Revision[]>([]);
const initial = (): Content => ({ name: '', category: 'retrieval', scenario: '', guidance: '' });
const form = ref<Content>(initial());
const note = ref('');
const expiry = ref<Date | null>(null);
const labels = { approve: '审核并启用', disable: '停用', submit: '重新送审', restore: '恢复为待审核版本' };
let generation = 0;
function reset() {
  generation += 1;
  error.value = '';
  note.value = '';
  expiry.value = null;
  history.value = [];
  busy.value = false;
  visible.value = true;
}
function create(origin?: Source) {
  reset();
  entry.value = undefined;
  source.value = origin;
  form.value = initial();
  editing.value = true;
}
function edit() {
  if (!entry.value) return;
  form.value = { ...entry.value.current.content };
  editing.value = true;
  error.value = '';
}
async function open(id: string) {
  reset();
  const token = generation;
  entry.value = undefined;
  source.value = undefined;
  editing.value = false;
  busy.value = true;
  try {
    const [item, versions] = await Promise.all([readExperience(id), experienceHistory(id)]);
    if (token !== generation) return;
    if (item.current.version !== versions[0].version) throw new Error('经验已更新，请重新打开');
    entry.value = item;
    source.value = item.source ?? undefined;
    history.value = versions;
  } catch (e) {
    if (token === generation) error.value = problem(e);
  } finally {
    if (token === generation) busy.value = false;
  }
}
async function save() {
  if (busy.value) return;
  const value = form.value;
  if (!value.name.trim() || !value.scenario.trim() || !value.guidance.trim()) {
    error.value = '请补全名称、适用场景和推荐做法';
    return;
  }
  busy.value = true;
  error.value = '';
  try {
    const saved = entry.value
      ? await editExperience(entry.value, value)
      : await addExperience(value, source.value?.ref);
    emit('changed', saved);
    ElMessage.success('已保存为待审核经验');
    await open(saved.id);
  } catch (e) {
    error.value = problem(e);
  } finally {
    busy.value = false;
  }
}
async function decide(action: Decision, restoreVersion?: number) {
  const item = entry.value;
  if (!item || busy.value) return;
  const message =
    action === 'approve' ? '请确认已核对来源，做法可复用且没有将具体答案当作经验。' : `${labels[action]}？`;
  try {
    await ElMessageBox.confirm(message, labels[action], { confirmButtonText: '确认', cancelButtonText: '取消' });
    busy.value = true;
    const expiresAt = action === 'approve' ? expiry.value?.toISOString() : undefined;
    const saved = await reviewExperience(item, action, { note: note.value, restoreVersion, expiresAt });
    emit('changed', saved);
    await open(saved.id);
  } catch (e) {
    if (e instanceof Error) ElMessage.error(e.message);
  } finally {
    busy.value = false;
  }
}
async function remove() {
  const item = entry.value;
  if (!item || busy.value) return;
  try {
    await ElMessageBox.confirm('删除后这条经验和版本历史将不再显示，原始问答和评测记录会保留。', '删除经验', {
      type: 'warning',
      confirmButtonText: '确认删除'
    });
    busy.value = true;
    await removeExperience(item);
    visible.value = false;
    emit('changed');
    ElMessage.success('已删除经验');
  } catch (e) {
    if (e instanceof Error) ElMessage.error(e.message);
  } finally {
    busy.value = false;
  }
}
defineExpose({ create, open });
</script>

<template>
  <ElDrawer
    v-model="visible"
    :title="editing ? (entry ? '编辑经验' : '新增经验') : '经验详情'"
    size="min(640px,96vw)"
    destroy-on-close
    :close-on-click-modal="!busy && !editing"
    :show-close="!busy"
    :close-on-press-escape="!busy"
  >
    <div v-loading="busy" class="evaluation panel">
      <div class="stack">
        <ElAlert v-if="error" type="error" :title="error" :closable="false" />
        <template v-if="editing">
          <ElForm label-position="top" :disabled="busy">
            <ElFormItem label="经验名称" required>
              <ElInput v-model="form.name" maxlength="80" placeholder="例如，差旅住宿标准查询" />
            </ElFormItem>
            <ElFormItem label="经验分类" required>
              <ElSelect v-model="form.category" aria-label="经验分类">
                <ElOption v-for="(label, key) in categories" :key="key" :value="key" :label="label" />
              </ElSelect>
            </ElFormItem>
            <ElFormItem label="适用场景" required>
              <ElInput
                v-model="form.scenario"
                type="textarea"
                :rows="3"
                maxlength="500"
                show-word-limit
                placeholder="什么问题或条件下适用？"
              />
            </ElFormItem>
            <ElFormItem label="推荐做法" required>
              <ElInput
                v-model="form.guidance"
                type="textarea"
                :rows="5"
                maxlength="1500"
                show-word-limit
                placeholder="如何检索、核验或判断应当拒答？"
              />
            </ElFormItem>
            <small>
              问答只读取推荐做法的前 400 个字符。请避免写入具体金额、个人信息或固定答案。保存后需要重新审核。
            </small>
          </ElForm>
          <div class="actions">
            <ElButton type="primary" :loading="busy" @click="save">保存为待审核</ElButton>
            <ElButton :disabled="busy" @click="entry ? (editing = false) : (visible = false)">取消</ElButton>
          </div>
        </template>
        <template v-else-if="entry">
          <div class="row">
            <h2>{{ entry.current.content.name }}</h2>
            <ElTag>{{ states[entry.current.state] }} · v{{ entry.current.version }}</ElTag>
          </div>
          <small>
            {{ categories[entry.current.content.category] }} ·
            {{ entry.model ? '由 ' + entry.model + ' 起草' : '人工编写' }} · {{ dateTime(entry.current.createdAt) }}
          </small>
          <small>
            {{ indexStates[entry.indexState] }} · {{ entry.backend }} · 累计供改写参考 {{ entry.useCount }} 次
            <template v-if="entry.lastUsedAt">· 最近使用 {{ dateTime(entry.lastUsedAt) }}</template>
            <template v-if="entry.current.expiresAt">· 到期时间 {{ dateTime(entry.current.expiresAt) }}</template>
          </small>
          <div>
            <b>适用场景</b>
            <p>{{ entry.current.content.scenario }}</p>
          </div>
          <div>
            <b>推荐做法</b>
            <p>{{ entry.current.content.guidance }}</p>
          </div>
        </template>
        <section v-if="source" class="section provenance">
          <small>提取时的来源</small>
          <ExperienceSource :source="source" @trace="emit('trace', $event)" />
        </section>
        <template v-if="entry && !editing">
          <label v-if="entry.current.state === 'pending'" class="actions">
            有效期至
            <ElDatePicker v-model="expiry" type="datetime" aria-label="有效期至" placeholder="留空长期有效" />
          </label>
          <ElInput v-model="note" maxlength="500" :rows="2" type="textarea" placeholder="审核或状态变更说明（可选）" />
          <div class="actions">
            <ElButton
              v-if="entry.current.state === 'pending'"
              type="primary"
              :disabled="busy"
              @click="decide('approve')"
            >
              审核并启用
            </ElButton>
            <ElButton
              v-if="entry.current.state === 'disabled'"
              type="primary"
              :disabled="busy"
              @click="decide('submit')"
            >
              重新送审
            </ElButton>
            <ElButton v-else :disabled="busy" @click="decide('disable')">停用</ElButton>
            <ElButton :disabled="busy" @click="edit">编辑</ElButton>
            <ElButton type="danger" text :disabled="busy" @click="remove">删除</ElButton>
          </div>
          <h2>版本历史</h2>
          <details v-for="r in history" :key="r.version">
            <summary>
              v{{ r.version }} · {{ actions[r.action] }} · {{ states[r.state] }}
              <small>{{ dateTime(r.createdAt) }} · {{ r.actor }}</small>
            </summary>
            <p v-if="r.expiresAt">到期时间 · {{ dateTime(r.expiresAt) }}</p>
            <p v-if="r.note">说明 · {{ r.note }}</p>
            <p>{{ r.content.name }} · {{ categories[r.content.category] }}</p>
            <p>适用场景 · {{ r.content.scenario }}</p>
            <p>推荐做法 · {{ r.content.guidance }}</p>
            <ElButton
              v-if="r.version < entry.current.version"
              type="primary"
              link
              :disabled="busy"
              @click="decide('restore', r.version)"
            >
              恢复此版本
            </ElButton>
          </details>
        </template>
      </div>
    </div>
  </ElDrawer>
</template>

<style scoped>
.panel {
  padding: 0;
  min-height: 120px;
  overflow-wrap: anywhere;
}
.provenance {
  background: var(--el-fill-color-lighter);
}
.provenance > small {
  margin-bottom: 8px;
}
p {
  white-space: pre-wrap;
  margin-top: 6px;
}
summary {
  cursor: pointer;
}
details {
  border-top: 1px solid var(--el-border-color-light);
  padding-top: 12px;
}
details small {
  margin-top: 4px;
}
</style>
