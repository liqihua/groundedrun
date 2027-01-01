<script setup lang="ts">
import {
  computed,
  nextTick,
  onMounted,
  onUnmounted,
  ref,
  shallowRef,
  watch,
} from "vue";
import { useRoute } from "vue-router";
import { ElMessage, ElMessageBox } from "element-plus";
import {
  importDocument,
  listDocuments,
  listVersions,
  readVersion,
  retryIndex,
  originalUrl,
  readIndexStatus,
  retryTargetIndexes,
  pdfPageUrl,
  retryParse,
  locationLabel,
  withdrawDocument,
} from "@/service/api/knowledge";
import type {
  Chunk,
  DocumentVersion,
  KnowledgeDocument,
  SearchHit,
} from "@/service/api/knowledge";

import LibrarySearch from "./modules/library-search.vue";

const props = defineProps<{ role: string }>();
const canEdit = computed(
  () => props.role === "OWNER" || props.role === "EDITOR",
);
const route = useRoute();
const documents = ref<KnowledgeDocument[]>([]);
const current = ref<KnowledgeDocument>();
const versions = ref<DocumentVersion[]>([]);
const versionId = ref("");
const snapshot = shallowRef<Awaited<ReturnType<typeof readVersion>>>();
const drawer = ref(false);
const selected = ref<Chunk>();
const mark = ref<HTMLElement>();
const input = ref<HTMLInputElement>();
const uploadTarget = ref<string>();
const indexes = ref<Awaited<ReturnType<typeof readIndexStatus>>>();
const uploading = ref(false);
const loadingList = ref(false);
const loadingDetail = ref(false);
const listError = ref("");
const detailError = ref("");
const page = ref(1);
const pageSize = 12;
const visibleChunks = computed(() =>
  snapshot.value?.chunks.slice(
    (page.value - 1) * pageSize,
    page.value * pageSize,
  ),
);
let revision = 0;
let listRevision = 0;
let mounted = true;
let pollTimer: ReturnType<typeof setTimeout>;
const indexLabels = { pending: "索引中", ready: "可检索", failed: "索引失败" };
const activeDoc = computed(() =>
  documents.value.find((d) => d.id === current.value?.id),
);

function errorMessage(error: unknown) {
  return error instanceof Error ? error.message : "操作失败，请重试";
}

async function refreshList(quiet = false) {
  clearTimeout(pollTimer);
  const requestId = ++listRevision;
  if (!quiet) loadingList.value = true;
  listError.value = "";
  try {
    const [items, status] = await Promise.all([
      listDocuments(),
      readIndexStatus(),
    ]);
    if (requestId !== listRevision || !mounted) return;
    documents.value = items;
    indexes.value = status;
    if (
      quiet &&
      snapshot.value &&
      snapshot.value.version.parseState === "pending" &&
      !loadingDetail.value
    ) {
      await openVersion(versionId.value);
    }
    if (!current.value && !route.query.chunkId && items.length)
      await openDocument(items[0]);
  } catch (error) {
    if (requestId === listRevision) listError.value = errorMessage(error);
  } finally {
    if (requestId === listRevision && mounted) {
      loadingList.value = false;
      if (
        snapshot.value?.version.parseState === "pending" ||
        documents.value.some(
          (d) =>
            d.parseState === "pending" ||
            (d.parseState !== "failed" && d.indexState === "pending"),
        ) ||
        indexes.value?.active !== indexes.value?.target
      ) {
        pollTimer = setTimeout(() => refreshList(true), 2000);
      }
    }
  }
}

async function openDocument(
  doc: KnowledgeDocument,
  preferred?: string,
  chunkId?: string,
) {
  const token = ++revision;
  loadingDetail.value = true;
  detailError.value = "";
  current.value = doc;
  versions.value = [];
  versionId.value = "";
  snapshot.value = undefined;
  drawer.value = false;
  try {
    const items = await listVersions(doc.id);
    if (token !== revision) return;
    versions.value = items;
    await openVersion(preferred || items[0].id, chunkId);
  } catch (error) {
    if (token === revision) detailError.value = errorMessage(error);
  } finally {
    if (token === revision) loadingDetail.value = false;
  }
}

async function openVersion(id: string, chunkId?: string) {
  const doc = current.value;
  if (!doc) return;
  const token = ++revision;
  versionId.value = id;
  loadingDetail.value = true;
  detailError.value = "";
  drawer.value = false;
  snapshot.value = undefined;
  page.value = 1;
  try {
    const result = await readVersion(doc.id, id);
    if (token !== revision) return;
    snapshot.value = result;
    if (chunkId) {
      const index = result.chunks.findIndex((chunk) => chunk.id === chunkId);
      if (index < 0) throw new Error("此版本中找不到对应片段");
      page.value = Math.floor(index / pageSize) + 1;
      locate(result.chunks[index]);
    }
  } catch (error) {
    if (token === revision) detailError.value = errorMessage(error);
  } finally {
    if (token === revision) loadingDetail.value = false;
  }
}

function pickFile(documentId?: string) {
  uploadTarget.value = documentId;
  input.value?.click();
}

async function withdraw() {
  const doc = activeDoc.value;
  if (!doc) return;
  try {
    await ElMessageBox.confirm(
      `下架「${doc.name}」后，新问答将停止使用它，历史引用仍可回看。`,
      "下架文档",
      { confirmButtonText: "下架", cancelButtonText: "取消" },
    );
    await withdrawDocument(doc.id);
    await refreshList();
  } catch (error) {
    if (error instanceof Error) ElMessage.error(error.message);
  }
}

async function retryMigration() {
  try {
    await retryTargetIndexes();
    await refreshList(true);
  } catch (error) {
    ElMessage.error(errorMessage(error));
  }
}

async function upload(event: Event) {
  const field = event.target as HTMLInputElement;
  const file = field.files?.[0];
  field.value = "";
  if (!file) return;
  const limit = /\.(md|txt)$/i.test(file.name) ? 2 : 20;
  if (file.size > limit * 1024 * 1024) {
    ElMessage.error(`单个文件不能超过 ${limit} MiB`);
    return;
  }
  uploading.value = true;
  try {
    const result = await importDocument(file, uploadTarget.value);
    ElMessage.success(
      result.reused
        ? `内容已存在，打开版本 ${result.number}`
        : `已保存原件，正在处理版本 ${result.number}`,
    );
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
  mark.value?.scrollIntoView({ block: "center" });
}

async function openHit(hit: SearchHit) {
  if (!documents.value.some((d) => d.id === hit.source.documentId))
    await refreshList();
  const doc = documents.value.find((d) => d.id === hit.source.documentId);
  if (doc) await openDocument(doc, hit.source.versionId, hit.chunkId);
  else ElMessage.error("找不到对应文档");
}

async function reparse() {
  const doc = current.value;
  const version = versionId.value;
  if (!doc) return;
  try {
    await retryParse(doc.id, version);
    if (doc.id === current.value?.id && version === versionId.value)
      await openVersion(version);
    await refreshList(true);
  } catch (error) {
    ElMessage.error(errorMessage(error));
  }
}

async function retry() {
  if (!activeDoc.value) return;
  try {
    const id = activeDoc.value.id;
    const [latest] = await listVersions(id);
    await retryIndex(id, latest.id);
    await refreshList(true);
  } catch (error) {
    ElMessage.error(errorMessage(error));
  }
}

async function openCitation() {
  const { documentId, versionId: version, chunkId } = route.query;
  if (
    typeof documentId !== "string" ||
    typeof version !== "string" ||
    typeof chunkId !== "string"
  )
    return;
  const doc = documents.value.find((item) => item.id === documentId);
  if (doc) await openDocument(doc, version, chunkId);
  else if (!listError.value) ElMessage.error("找不到引用的文档");
}

watch(
  () => route.fullPath,
  () => {
    if (route.name === "knowledge") openCitation();
  },
);
onMounted(async () => {
  await refreshList();
  await openCitation();
});
onUnmounted(() => {
  mounted = false;
  clearTimeout(pollTimer);
});
</script>

<template>
  <main class="library">
    <header class="toolbar">
      <div>
        <h1>知识库</h1>
        <p>
          支持 PDF、Word（DOC/DOCX）、Excel（XLS/XLSX），每份最多 20 MiB；UTF-8
          的 MD/TXT 每份最多 2 MiB。更新已有文档时请选择「上传新版本」。
        </p>
      </div>
      <input
        ref="input"
        type="file"
        accept=".md,.txt,.pdf,.doc,.docx,.xls,.xlsx"
        hidden
        @change="upload"
      />
      <ElButton
        v-if="canEdit"
        type="primary"
        :loading="uploading"
        :disabled="loadingList"
        @click="pickFile()"
      >
        {{ uploading ? "正在导入" : "上传新文档" }}
      </ElButton>
    </header>
    <p v-if="indexes" class="index-status">
      当前检索后端 {{ indexes.active }}
      <template v-if="indexes.active !== indexes.target">
        · 正在迁移至 {{ indexes.target }}，待处理 {{ indexes.pending }}，失败
        {{ indexes.failed }}
        <ElButton
          v-if="indexes.failed && role === 'OWNER'"
          link
          type="primary"
          @click="retryMigration"
          >重试迁移任务</ElButton
        >
      </template>
    </p>
    <LibrarySearch :can-edit="canEdit" @locate="openHit" />
    <div class="columns">
      <aside v-loading="loadingList" class="panel">
        <h2>
          文档 <small>{{ documents.length }}</small>
        </h2>
        <div v-if="listError" role="alert">
          {{ listError }} <ElButton link @click="refreshList()">重试</ElButton>
        </div>
        <p v-else-if="!documents.length && !loadingList">还没有文档</p>
        <button
          v-for="doc in documents"
          :key="doc.id"
          class="document"
          :class="{ active: current?.id === doc.id }"
          @click="openDocument(doc)"
        >
          <strong>{{ doc.name }}</strong
          ><small
            ><template v-if="doc.sourceName">{{ doc.sourceName }} · </template
            >最新 v{{ doc.latestVersion }} ·
            {{
              doc.withdrawnAt
                ? "已下架"
                : doc.searchableVersion
                  ? `检索 v${doc.searchableVersion}`
                  : "尚未发布"
            }}</small
          >
          <small
            >{{
              doc.withdrawnAt
                ? "保留历史版本"
                : doc.parseState === "failed"
                  ? "解析失败"
                  : doc.parseState === "pending"
                    ? "等待解析"
                    : indexLabels[doc.indexState]
            }}<template v-if="doc.indexState === 'pending' && doc.totalChunks">
              · {{ doc.indexedCount }}/{{ doc.totalChunks }} 段</template
            ></small
          >
        </button>
      </aside>
      <section v-loading="loadingDetail" class="panel">
        <div v-if="current" class="toolbar">
          <h2>{{ current.name }}</h2>
          <span v-if="current.sourceType !== 'upload'">
            {{ current.sourceType === "github" ? "GitHub" : "语雀" }} ·
            {{ current.sourceName }}
            <RouterLink
              v-if="role === 'OWNER'"
              class="download"
              :to="{
                name: 'sources',
                query: { libraryId: route.query.libraryId },
              }"
              >管理知识源</RouterLink
            >
          </span>
          <ElButton
            v-if="
              canEdit &&
              activeDoc?.sourceType === 'upload' &&
              !activeDoc.withdrawnAt
            "
            :disabled="uploading"
            @click="pickFile(current.id)"
            >上传新版本</ElButton
          >
          <ElButton
            v-if="role === 'OWNER' && !activeDoc?.withdrawnAt"
            type="danger"
            plain
            @click="withdraw"
            >下架文档</ElButton
          >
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
          {{ detailError }}
          <ElButton link @click="openDocument(current, versionId)"
            >重试</ElButton
          >
        </div>
        <p v-if="activeDoc?.withdrawnAt">
          已由 {{ activeDoc.withdrawnBy }} 于
          {{ new Date(activeDoc.withdrawnAt).toLocaleString() }} 下架。
        </p>
        <p v-else-if="activeDoc?.parseState === 'failed'">
          最新版本解析失败。{{
            activeDoc.searchableVersion
              ? `检索使用 v${activeDoc.searchableVersion}。`
              : "此文档暂未加入检索。"
          }}
        </p>
        <p
          v-else-if="
            activeDoc &&
            activeDoc.parseState !== 'pending' &&
            activeDoc.indexState !== 'ready'
          "
        >
          最新版本{{ indexLabels[activeDoc.indexState] }}。
          <span v-if="activeDoc.indexError" role="alert"
            >{{ activeDoc.indexError }}。</span
          >
          {{
            activeDoc.searchableVersion
              ? `检索使用 v${activeDoc.searchableVersion}。`
              : "此文档暂未加入检索。"
          }}
          <ElButton
            v-if="canEdit && activeDoc.indexState === 'failed'"
            link
            type="primary"
            @click="retry"
            >重试索引</ElButton
          >
        </p>
        <template v-if="snapshot">
          <p>
            {{ snapshot.version.originalName }} ·
            {{
              snapshot.version.storageBackend === "minio" ? "MinIO" : "本地存储"
            }}
            · {{ snapshot.version.byteSize.toLocaleString() }} 字节 ·
            {{ snapshot.chunks.length }} 个片段
            <a
              v-if="current"
              :href="originalUrl(current.id, snapshot.version.id)"
              class="download"
              >下载原件</a
            >
          </p>
          <p v-if="snapshot.version.parseState === 'pending'" role="status">
            正在解析此版本…
          </p>
          <p v-if="snapshot.version.parseState === 'failed'" role="alert">
            此版本解析失败。{{ snapshot.version.parseError }}
            <ElButton v-if="canEdit" link type="primary" @click="reparse"
              >重试解析</ElButton
            >
          </p>
          <button
            v-for="(chunk, i) in visibleChunks"
            :key="chunk.id"
            class="chunk"
            @click="locate(chunk)"
          >
            <small
              >片段 {{ (page - 1) * pageSize + i + 1 }}
              {{ locationLabel(chunk.location, chunk.heading) }}</small
            >
            <span>{{
              snapshot.text.slice(
                chunk.startOffset,
                Math.min(chunk.endOffset, chunk.startOffset + 180),
              )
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
        <ElEmpty
          v-else-if="!current && !loadingList"
          description="上传或选择文档以查看片段"
        />
      </section>
    </div>
    <ElDrawer
      v-model="drawer"
      :title="`${current?.name} · v${snapshot?.version.number} 原文`"
      size="min(760px, 95vw)"
      @opened="scrollToMark"
    >
      <p v-if="selected">
        {{ locationLabel(selected.location, selected.heading) }}
        <a
          v-if="current && snapshot && selected.location.type === 'pdf'"
          class="download"
          target="_blank"
          rel="noopener"
          :href="
            pdfPageUrl(current.id, snapshot.version.id, selected.location.page)
          "
          >打开原 PDF 此页</a
        >
      </p>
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
.download {
  margin-left: 8px;
  color: var(--el-color-primary);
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
