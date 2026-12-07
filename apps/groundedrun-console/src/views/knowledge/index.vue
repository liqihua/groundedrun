<script setup lang="ts">
import { computed, nextTick, onMounted, ref, shallowRef } from 'vue';
import { ElMessage } from 'element-plus';
import { importDocument, listDocuments, listVersions, readVersion } from '@/service/api/knowledge';
import type { Chunk, DocumentVersion, KnowledgeDocument } from '@/service/api/knowledge';

const documents = ref<KnowledgeDocument[]>([]);
const current = ref<KnowledgeDocument>();
const versions = ref<DocumentVersion[]>([]);
const versionId = ref('');
const snapshot = shallowRef<Awaited<ReturnType<typeof readVersion>>>();
const drawer = ref(false);
const selected = ref<Chunk>();
const mark = ref<HTMLElement>();
const input = ref<HTMLInputElement>();
const uploading = ref(false);
const loadingList = ref(false);
const loadingDetail = ref(false);
const listError = ref('');
const detailError = ref('');
const page = ref(1);
const pageSize = 12;
const visibleChunks = computed(() => snapshot.value?.chunks.slice((page.value - 1) * pageSize, page.value * pageSize));
let revision = 0;

function errorMessage(error: unknown) {
  return error instanceof Error ? error.message : '操作失败，请重试';
}

async function refreshList() {
  loadingList.value = true;
  listError.value = '';
  try {
    documents.value = await listDocuments();
    if (!current.value && documents.value.length) await openDocument(documents.value[0]);
  } catch (error) {
    listError.value = errorMessage(error);
  } finally {
    loadingList.value = false;
  }
}

async function openDocument(doc: KnowledgeDocument, preferred?: string) {
  const token = ++revision;
  loadingDetail.value = true;
  detailError.value = '';
  current.value = doc;
  versions.value = [];
  versionId.value = '';
  snapshot.value = undefined;
  drawer.value = false;
  try {
    const items = await listVersions(doc.id);
    if (token !== revision) return;
    versions.value = items;
    await openVersion(preferred || items[0].id);
  } catch (error) {
    if (token === revision) detailError.value = errorMessage(error);
  } finally {
    if (token === revision) loadingDetail.value = false;
  }
}

async function openVersion(id: string) {
  const doc = current.value;
  if (!doc) return;
  const token = ++revision;
  versionId.value = id;
  loadingDetail.value = true;
  detailError.value = '';
  drawer.value = false;
  snapshot.value = undefined;
  page.value = 1;
  try {
    const result = await readVersion(doc.id, id);
    if (token === revision) snapshot.value = result;
  } catch (error) {
    if (token === revision) detailError.value = errorMessage(error);
  } finally {
    if (token === revision) loadingDetail.value = false;
  }
}

async function upload(event: Event) {
  const field = event.target as HTMLInputElement;
  const file = field.files?.[0];
  field.value = '';
  if (!file) return;
  if (file.size > 2 * 1024 * 1024) {
    ElMessage.error('单个文档不能超过 2 MiB');
    return;
  }
  uploading.value = true;
  try {
    const result = await importDocument(file);
    ElMessage.success(result.reused ? `内容已存在，打开版本 ${result.number}` : `已切分并保存版本 ${result.number}`);
    await refreshList();
    const doc = documents.value.find((item) => item.id === result.documentId);
    if (doc) await openDocument(doc, result.versionId);
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    uploading.value = false;
  }
}

function locate(chunk: Chunk) {
  selected.value = chunk;
  drawer.value = true;
}

async function scrollToMark() {
  await nextTick();
  mark.value?.scrollIntoView({ block: 'center' });
}

onMounted(refreshList);
</script>

<template>
  <main class="library">
    <header class="toolbar">
      <div>
        <h1>知识库</h1>
        <p>支持 UTF-8 的 Markdown 和 TXT 文件，每份最多 2 MiB。同名文件更新为新版本。</p>
      </div>
      <input ref="input" type="file" accept=".md,.txt" hidden @change="upload" />
      <ElButton type="primary" :loading="uploading" :disabled="loadingList" @click="input?.click()">
        {{ uploading ? '正在导入' : '上传文档' }}
      </ElButton>
    </header>
    <div class="columns">
      <aside v-loading="loadingList" class="panel">
        <h2>
          文档 <small>{{ documents.length }}</small>
        </h2>
        <div v-if="listError" role="alert">{{ listError }} <ElButton link @click="refreshList">重试</ElButton></div>
        <p v-else-if="!documents.length && !loadingList">还没有文档</p>
        <button
          v-for="doc in documents"
          :key="doc.id"
          class="document"
          :class="{ active: current?.id === doc.id }"
          @click="openDocument(doc)"
        >
          <strong>{{ doc.name }}</strong
          ><small>最新 v{{ doc.latestVersion }}</small>
        </button>
      </aside>
      <section v-loading="loadingDetail" class="panel">
        <div v-if="current" class="toolbar">
          <h2>{{ current.name }}</h2>
          <ElSelect
            v-if="versions.length"
            :model-value="versionId"
            aria-label="文档版本"
            style="width: 180px"
            @change="openVersion"
          >
            <ElOption
              v-for="v in versions"
              :key="v.id"
              :value="v.id"
              :label="`v${v.number} · ${new Date(v.createdAt).toLocaleDateString()}`"
            />
          </ElSelect>
        </div>
        <div v-if="detailError && current" role="alert">
          {{ detailError }} <ElButton link @click="openDocument(current, versionId)">重试</ElButton>
        </div>
        <template v-if="snapshot">
          <p>
            本地上传 · {{ snapshot.version.byteSize.toLocaleString() }} 字节 · 已切分 {{ snapshot.chunks.length }} 段
          </p>
          <button v-for="(chunk, i) in visibleChunks" :key="chunk.id" class="chunk" @click="locate(chunk)">
            <small>片段 {{ (page - 1) * pageSize + i + 1 }} {{ chunk.heading && ' · ' + chunk.heading }}</small>
            <span>{{
              snapshot.text.slice(chunk.startOffset, Math.min(chunk.endOffset, chunk.startOffset + 180))
            }}</span>
          </button>
          <ElPagination
            v-if="snapshot.chunks.length > pageSize"
            v-model:current-page="page"
            layout="prev, pager, next"
            :total="snapshot.chunks.length"
            :page-size="pageSize"
          />
        </template>
        <ElEmpty v-else-if="!current && !loadingList" description="上传或选择文档以查看片段" />
      </section>
    </div>
    <ElDrawer
      v-model="drawer"
      :title="`${current?.name} · v${snapshot?.version.number} 原文`"
      size="min(760px, 95vw)"
      @opened="scrollToMark"
    >
      <pre
        v-if="snapshot && selected"
        class="original"
      ><span>{{ snapshot.text.slice(0, selected.startOffset) }}</span><mark ref="mark">{{ snapshot.text.slice(selected.startOffset, selected.endOffset) }}</mark><span>{{ snapshot.text.slice(selected.endOffset) }}</span></pre>
    </ElDrawer>
  </main>
</template>

<style scoped>
.library {
  padding: 24px;
  color: var(--el-text-color-primary);
}
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
h1 {
  font-size: 26px;
  font-weight: 650;
}
h2 {
  font-size: 17px;
  font-weight: 600;
  overflow-wrap: anywhere;
}
p,
small {
  color: var(--el-text-color-secondary);
}
p {
  margin: 8px 0 16px;
  font-size: 14px;
}
.columns {
  display: grid;
  grid-template-columns: minmax(210px, 1fr) minmax(0, 3fr);
  align-items: start;
  gap: 18px;
  margin-top: 14px;
}
.panel {
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-light);
  border-radius: 10px;
  padding: 18px;
  min-height: 160px;
}
.document,
.chunk {
  display: block;
  width: 100%;
  text-align: left;
  overflow-wrap: anywhere;
  padding: 12px;
  border-radius: 6px;
}
.document {
  margin-top: 6px;
}
.document strong,
.document small,
.chunk span {
  display: block;
}
.document.active,
button:hover {
  background: var(--el-fill-color-light);
}
.document.active {
  color: var(--el-color-primary);
}
.chunk {
  border-top: 1px solid var(--el-border-color-lighter);
}
.chunk span {
  margin-top: 5px;
  white-space: pre-line;
}
.original {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  font: inherit;
  line-height: 1.8;
}
mark {
  background: #ffdf85;
  color: #332600;
}
@media (max-width: 720px) {
  .columns {
    grid-template-columns: 1fr;
  }
  .library {
    padding: 12px;
  }
}
</style>
