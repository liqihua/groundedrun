<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import {
  archiveDataset,
  createDataset,
  deleteCase,
  importCases,
  listCases,
  listDatasets,
  problem,
  renameDataset
} from '@/service/api/evaluation';
import type { Dataset, Item } from '@/service/api/evaluation';
import { libraryId } from '@/service/api/local';
import CaseEditor from '@/components/quality/case-editor.vue';
import RunDrawer from '@/components/quality/run-drawer.vue';
import '@/components/quality/evaluation.css';

const sets = ref<Dataset[]>([]);
const current = ref('');
const selected = computed(() => sets.value.find(d => d.id === current.value));
const items = ref<Item[]>([]);
const loading = ref(false);
const error = ref('');
const editor = ref<InstanceType<typeof CaseEditor>>();
const drawer = ref<InstanceType<typeof RunDrawer>>();
const file = ref<HTMLInputElement>();
const router = useRouter();
const visible = ref(false);
const uploading = ref(false);
const warning = ref('');
let serial = 0;
async function refresh(id = current.value) {
  serial += 1;
  const token = serial;
  loading.value = true;
  error.value = '';
  try {
    const all = await listDatasets();
    if (token !== serial) return;
    sets.value = all;
    current.value = all.find(s => s.id === id)?.id || all[0]?.id || '';
    items.value = [];
    const data = current.value ? await listCases(current.value) : [];
    if (token === serial) items.value = data;
  } catch (e) {
    if (token === serial) error.value = problem(e);
  } finally {
    if (token === serial) loading.value = false;
  }
}
async function nameSet(rename = false) {
  const id = current.value;
  try {
    const { value } = await ElMessageBox.prompt('数据集名称', rename ? '重命名' : '新建数据集', {
      inputValue: rename ? selected.value?.name : '',
      inputValidator: v => Boolean(v?.trim() && v.length <= 100) || '请输入 1 至 100 个字符',
      confirmButtonText: '保存'
    });
    if (rename) {
      await renameDataset(id, value);
      await refresh(id);
    } else {
      const created = await createDataset(value);
      await refresh(created.id);
    }
  } catch (e) {
    if (e instanceof Error) ElMessage.error(e.message);
  }
}
async function remove(key?: string) {
  const id = current.value;
  try {
    await ElMessageBox.confirm(
      key ? '删除此样例？历史任务仍保留原版本。' : '归档此数据集？归档后不能再编辑或发起任务，历史报告仍可查看。',
      key ? '删除样例' : '归档数据集',
      { type: 'warning' }
    );
    if (key) await deleteCase(id, key);
    else await archiveDataset(id);
    await refresh();
  } catch (e) {
    if (e instanceof Error) ElMessage.error(e.message);
  }
}
async function upload() {
  const chosen = file.value?.files?.[0];
  if (!chosen || uploading.value) {
    warning.value = '请先选择文件';
    return;
  }
  warning.value = '';
  uploading.value = true;
  try {
    const result = await importCases(current.value, chosen);
    visible.value = false;
    ElMessage.success(`已导入 ${result.imported} 条样例`);
    await refresh();
  } catch (e) {
    warning.value = problem(e);
  } finally {
    uploading.value = false;
  }
}
function template(format: string) {
  const data =
    format === 'csv'
      ? 'question,context,expectedAnswer,expectedChunkIds,abstain\r\n杭州住宿上限是多少？,,450 元,,false\r\n火星有住宿补贴吗？,,,,true\r\n'
      : JSON.stringify(
          [
            {
              question: '杭州住宿上限是多少？',
              context: [],
              expectedAnswer: '450 元',
              expectedChunkIds: [],
              abstain: false
            },
            { question: '火星有住宿补贴吗？', abstain: true }
          ],
          null,
          2
        );
  const link = document.createElement('a');
  link.href = URL.createObjectURL(new Blob([data], { type: 'text/plain;charset=utf-8' }));
  link.download = `groundedrun-examples.${format}`;
  link.click();
  URL.revokeObjectURL(link.href);
}
onMounted(() => refresh());
</script>

<template>
  <main class="evaluation">
    <div class="stack">
      <header class="row">
        <div>
          <h1>评测数据集</h1>
          <p class="hint">为当前知识库标注预期答案、引用片段和应当拒答的问题。</p>
        </div>
        <ElButton type="primary" @click="nameSet()">新建数据集</ElButton>
      </header>
      <ElAlert v-if="error" type="error" :title="error" :closable="false" />
      <div v-loading="loading" class="workspace">
        <aside class="section">
          <h2>我的数据集</h2>
          <button
            v-for="set in sets"
            :key="set.id"
            type="button"
            :class="{ active: set.id === current }"
            @click="refresh(set.id)"
          >
            <span class="row">
              <b>{{ set.name }}</b>
              <small>{{ set.count }} 条</small>
            </span>
          </button>
          <small v-if="!sets.length">还没有数据集</small>
        </aside>
        <section v-if="selected" class="section stack">
          <div class="row">
            <h2 class="name">{{ selected.name }}</h2>
            <div class="actions">
              <ElButton text @click="nameSet(true)">重命名</ElButton>
              <ElButton text @click="remove()">归档</ElButton>
              <ElButton
                :disabled="!items.length"
                type="primary"
                plain
                @click="router.push({ name: 'quality_jobs', query: { libraryId: libraryId(), dataset: current } })"
              >
                开始评测
              </ElButton>
            </div>
          </div>
          <div class="row">
            <small>共 {{ items.length }} 条 · 修改样例不会改变历史报告</small>
            <div class="actions">
              <ElButton
                @click="
                  warning = '';
                  visible = true;
                "
              >
                批量导入
              </ElButton>
              <ElButton type="primary" @click="editor?.open(current)">新增样例</ElButton>
            </div>
          </div>
          <ElTable :data="items" empty-text="请添加样例，或在用户反馈详情中转入" max-height="580">
            <ElTableColumn label="问题" min-width="190" align="left">
              <template #default="{ row }">
                {{ row.example.question }}
                <small v-if="row.example.context.length">上文 · {{ row.example.context.join(' → ') }}</small>
                <button v-if="row.originRunId" class="link" @click="drawer?.open(row.originRunId)">来源反馈</button>
              </template>
            </ElTableColumn>
            <ElTableColumn label="预期答案" min-width="150">
              <template #default="{ row }">
                <ElTag v-if="row.example.abstain" type="info">资料不足</ElTag>
                <span v-else>{{ row.example.expectedAnswer || '仅校验引用' }}</span>
              </template>
            </ElTableColumn>
            <ElTableColumn label="引用" min-width="94">
              <template #default="{ row }">
                <ElTag v-if="row.stale" type="warning">需更新</ElTag>
                <span v-else>{{ row.example.expectedChunkIds.length }} 个片段</span>
              </template>
            </ElTableColumn>
            <ElTableColumn label="操作" width="110" fixed="right">
              <template #default="{ row }">
                <ElButton type="primary" link @click="editor?.open(current, row)">编辑</ElButton>
                <ElButton link type="danger" @click="remove(row.id)">删除</ElButton>
              </template>
            </ElTableColumn>
          </ElTable>
          <small v-if="items.some(row => row.stale)">有文档更新或下架，请编辑对应样例并重新选择片段。</small>
        </section>
        <ElEmpty v-else class="section" description="新建数据集，或从回答反馈开始标注" />
      </div>
      <CaseEditor ref="editor" @saved="refresh()" />
      <RunDrawer ref="drawer" />
      <ElDialog
        v-model="visible"
        title="批量导入样例"
        :show-close="!uploading"
        :close-on-press-escape="!uploading"
        width="min(540px,94vw)"
        destroy-on-close
        :close-on-click-modal="false"
      >
        <p>上传 UTF-8 编码的 JSON 数组或 CSV，单文件不超过 2 MB，每个数据集最多 200 条。任一行有误时整批取消。</p>
        <p>CSV 中多个片段 ID 用 | 分隔，多轮上文写在同一个带双引号的字段内，每行一问。</p>
        <div class="actions">
          <ElButton link type="primary" @click="template('json')">下载 JSON 模板</ElButton>
          <ElButton link type="primary" @click="template('csv')">下载 CSV 模板</ElButton>
        </div>
        <input ref="file" type="file" accept=".csv,.json" aria-label="选择样例文件" />
        <ElAlert v-if="warning" :title="warning" type="error" :closable="false" />
        <template #footer><ElButton type="primary" :loading="uploading" @click="upload">确认导入</ElButton></template>
      </ElDialog>
    </div>
  </main>
</template>

<style scoped>
input[type='file'] {
  display: block;
  max-width: 100%;
  margin: 20px 0;
}
.el-dialog p {
  margin-bottom: 10px;
}
</style>
