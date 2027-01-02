<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue';
import { ElMessageBox } from 'element-plus';
import { skillApi } from '@/service/api/skills';
import type { SkillVersion } from '@/service/api/skills';
import type { Role } from '@/service/api/libraries';

const props = defineProps<{ role: Role }>();
const emit = defineEmits<{ close: []; changed: [] }>();
const abort = new AbortController();
const api = skillApi(abort.signal);
const versions = shallowRef<SkillVersion[]>([]);
const current = shallowRef<SkillVersion>();
const preview = shallowRef<{ manifest: string; instructions: string }>();
const busy = ref(false);
const notice = ref('');
const error = ref('');
const note = ref('');
const query = ref('');
const minimum = ref<Role>('OWNER');
const picker = ref<HTMLInputElement>();
const roles = { OWNER: '仅所有者', EDITOR: '编辑及以上', READER: '全部成员' };
const labels = { PENDING: '待审核', REJECTED: '已驳回', APPROVED: '已通过' };
const filtered = computed(() =>
  versions.value.filter(v =>
    [v.name, v.description, ...v.tags, ...v.keywords].join(' ').toLowerCase().includes(query.value.trim().toLowerCase())
  )
);
const live = computed(() => versions.value.find(v => v.skillId === current.value?.skillId && v.active));

async function perform(action: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  notice.value = '';
  error.value = '';
  try {
    await action();
  } catch (e) {
    if (!abort.signal.aborted) error.value = e instanceof Error ? e.message : '操作失败，请重新加载';
  } finally {
    busy.value = false;
  }
}

async function select(v?: SkillVersion) {
  current.value = v;
  preview.value = undefined;
  note.value = '';
  minimum.value = v?.active ? v.role : 'OWNER';
  if (v) preview.value = await api.preview(v.id);
}
async function refresh(id?: string) {
  versions.value = await api.list();
  await select(versions.value.find(v => v.id === id) || filtered.value[0]);
}
function upload() {
  const file = picker.value?.files?.[0];
  if (!file || !picker.value) return;
  picker.value.value = '';
  perform(async () => {
    if (file.size > 65536) throw new Error('技能包不能超过 64 KiB');
    const result = await api.upload(file);
    query.value = '';
    await refresh(result.id);
    notice.value = '已提交新版本，等待另一位管理员审核。';
  });
}
function saveBlob(blob: Blob, name: string) {
  const link = document.createElement('a');
  link.href = URL.createObjectURL(blob);
  link.download = name;
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}
function download(v: SkillVersion) {
  perform(async () => {
    const file = await api.download(v.id);
    saveBlob(file, v.zip ? `${v.name}-v${v.version}.zip` : 'SKILL.md');
  });
}
function example() {
  const source = `---
name: policy-check
description: 检查差旅手册中的文档版本
metadata:
  keywords: "差旅,制度核查"
  tags: "财务,制度"
---
先用已绑定的文档工具查找手册。没有匹配文档时说明资料不足。
`;
  saveBlob(new Blob([source], { type: 'text/markdown' }), 'SKILL.md');
}
function review(v: SkillVersion, approved: boolean) {
  perform(async () => {
    await api.review(v.id, approved, note.value.trim());
    await refresh(v.id);
    notice.value = approved ? '审核通过，需由库所有者启用。' : '已驳回，修改后可提交新版本。';
  });
}
function activate(v: SkillVersion, role: Role | null) {
  perform(async () => {
    if (live.value) {
      try {
        await ElMessageBox.confirm('此操作可能中止在途任务，绑定旧版本的 Agent 可能暂时不可用。', '更新技能授权', {
          confirmButtonText: '确认更新',
          cancelButtonText: '取消'
        });
      } catch {
        return;
      }
    }
    abort.signal.throwIfAborted();
    await api.activate(v, role);
    emit('changed');
    await refresh(v.id);
    notice.value = role ? '已启用所选版本。请在 Agent 与 Prompt 管理中核对绑定。' : '已停用技能。';
  });
}
onMounted(() => perform(() => refresh()));
onBeforeUnmount(() => abort.abort());
</script>

<template>
  <ElDrawer :model-value="true" title="Skills 管理" size="min(990px, 100vw)" append-to-body @close="emit('close')">
    <section class="skills">
      <div class="line">
        <input ref="picker" type="file" accept=".md,.zip" hidden @change="upload" />
        <ElButton type="primary" :disabled="busy" @click="picker?.click()">上传技能包</ElButton>
        <ElButton @click="example">下载示例</ElButton>
        <ElButton :disabled="busy" @click="perform(() => refresh(current?.id))">重新加载</ElButton>
      </div>
      <p>上传 SKILL.md 或 ZIP，最大 64 KiB。仅支持声明式正文和 references 下最多四份 MD、TXT。相同名称自动新增版本。</p>
      <ElAlert v-if="error" type="error" :title="error" :closable="false" />
      <ElAlert v-if="notice" type="success" :title="notice" :closable="false" />
      <div class="columns">
        <aside>
          <ElInput v-model="query" clearable placeholder="搜索技能、标签或关键词" />
          <button
            v-for="v in filtered"
            :key="v.id"
            type="button"
            :disabled="busy"
            :class="{ selected: v.id === current?.id }"
            @click="perform(() => select(v))"
          >
            <strong>{{ v.name }} · v{{ v.version }}</strong>
            <span>{{ v.active ? '已启用' : labels[v.status] }} · {{ v.author }}</span>
          </button>
          <p v-if="!filtered.length && !busy">
            {{ versions.length ? '没有匹配的版本' : '本库暂无技能，可下载示例后提交。' }}
          </p>
        </aside>
        <article v-if="current">
          <div class="line">
            <h3>{{ current.name }} · v{{ current.version }}</h3>
            <ElTag :type="current.active ? 'success' : 'info'">
              {{ current.active ? '已启用' : labels[current.status] }}
            </ElTag>
            <ElButton :disabled="busy" @click="download(current)">下载原包</ElButton>
          </div>
          <p>{{ current.description }}</p>
          <p>由 {{ current.author }} 提交于 {{ new Date(current.createdAt).toLocaleString() }}</p>
          <p>标签 {{ current.tags.join('、') || '无' }} · 触发词 {{ current.keywords.join('、') || '仅技能名' }}</p>
          <small>SHA-256 {{ current.digest }}</small>
          <template v-if="preview">
            <details>
              <summary>查看 SKILL.md</summary>
              <pre>{{ preview.manifest }}</pre>
            </details>
            <h4>匹配后发送给模型的内容</h4>
            <pre>{{ preview.instructions }}</pre>
            <template v-if="current.canReview">
              <p>请确认指令与参考资料适用于本库，不包含敏感信息或越权要求。审核结论保存后不可改写。</p>
              <ElInput v-model="note" type="textarea" maxlength="500" placeholder="填写审核意见" />
              <div class="line">
                <ElButton type="primary" :disabled="busy || !note.trim()" @click="review(current, true)">
                  审核通过
                </ElButton>
                <ElButton type="danger" plain :disabled="busy || !note.trim()" @click="review(current, false)">
                  驳回
                </ElButton>
              </div>
            </template>
            <p v-else-if="current.reviewer">
              {{ current.reviewer }} 于 {{ new Date(current.reviewedAt!).toLocaleString() }} 审核 · {{ current.note }}
            </p>
            <p v-else>需由提交人以外的库所有者或具备本库编辑权限的空间管理员审核。</p>
            <template v-if="current.status === 'APPROVED' && props.role === 'OWNER'">
              <p>
                当前启用版本 {{ live ? 'v' + live.version + ' · ' + roles[live.role] : '无' }}。切换版本后请重新绑定
                Agent。
              </p>
              <div class="line">
                <ElSelect v-model="minimum" aria-label="技能最低角色" class="w-150px">
                  <ElOption v-for="(label, key) in roles" :key="key" :label="label" :value="key" />
                </ElSelect>
                <ElButton
                  type="primary"
                  :disabled="busy || (current.active && current.role === minimum)"
                  @click="activate(current, minimum)"
                >
                  {{
                    current.active ? '更新授权' : live && live.version > current.version ? '回滚到此版本' : '启用此版本'
                  }}
                </ElButton>
                <ElButton v-if="current.active" type="danger" plain :disabled="busy" @click="activate(current, null)">
                  停用技能
                </ElButton>
              </div>
            </template>
          </template>
        </article>
      </div>
    </section>
  </ElDrawer>
</template>

<style scoped>
.skills {
  color: var(--el-text-color-regular);
  line-height: 1.6;
  overflow-wrap: anywhere;
}
.line {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
  margin: 10px 0;
}
.line > * {
  margin: 0;
}
.columns {
  display: grid;
  grid-template-columns: minmax(190px, 30%) minmax(0, 1fr);
  gap: 22px;
  margin-top: 16px;
}
aside {
  max-height: 70vh;
  overflow: auto;
}
aside button {
  display: block;
  text-align: left;
  width: 100%;
  margin-top: 8px;
  padding: 12px;
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
  cursor: pointer;
}
aside button span,
small {
  display: block;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
aside button.selected {
  background: var(--el-color-primary-light-9);
  border-color: var(--el-color-primary);
}
h3,
h4,
strong {
  color: var(--el-text-color-primary);
  font-weight: 600;
}
p,
h4,
details {
  margin: 10px 0;
}
summary {
  cursor: pointer;
  color: var(--el-color-primary);
}
pre {
  max-height: 32vh;
  overflow: auto;
  white-space: pre-wrap;
  padding: 14px;
  background: var(--el-fill-color-light);
  border-radius: 8px;
  font-size: 13px;
}
@media (max-width: 700px) {
  .columns {
    grid-template-columns: minmax(0, 1fr);
  }
  aside {
    max-height: 24vh;
  }
}
</style>
