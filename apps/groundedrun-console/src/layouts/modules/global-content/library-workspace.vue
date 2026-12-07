<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ElMessage, ElMessageBox } from "element-plus";
import {
  createLibrary,
  listLibraries,
  listMembers,
  removeMember,
  saveMember,
} from "@/service/api/libraries";
import type { Library, Member, Role } from "@/service/api/libraries";
import { defaultLibrary } from "@/service/api/local";
import { useAuthStore } from "@/store/modules/auth";

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const libraries = ref<Library[]>([]);
const members = ref<Member[]>([]);
const dialog = ref(false);
const username = ref("");
const role = ref<Role>("READER");
const labels = { OWNER: "所有者", EDITOR: "编辑", READER: "只读" };
const active = computed(() =>
  libraries.value.find((l) => l.id === route.query.libraryId),
);
const storageKey = computed(
  () => "groundedrun.library." + auth.userInfo.userId,
);
const loading = ref(true);
const error = ref("");
let requestId = 0;

async function select(id: string) {
  sessionStorage.setItem(storageKey.value, id);
  await router.replace({ path: route.path, query: { libraryId: id } });
}

async function refresh() {
  const turn = ++requestId;
  try {
    const rows = await listLibraries();
    if (turn !== requestId) return;
    libraries.value = rows;
    error.value = "";
    if (!route.query.libraryId && rows.length) {
      const previous = sessionStorage.getItem(storageKey.value);
      const id = route.query.documentId
        ? defaultLibrary
        : rows.find((l) => l.id === previous)?.id || rows[0].id;
      await router.replace({
        path: route.path,
        query: { ...route.query, libraryId: id },
      });
    }
  } catch (e) {
    if (turn === requestId) {
      libraries.value = [];
      error.value = e instanceof Error ? e.message : "知识库加载失败";
    }
  } finally {
    if (turn === requestId) loading.value = false;
  }
}

async function create() {
  try {
    const { value } = await ElMessageBox.prompt("知识库名称", "新建知识库");
    const library = await createLibrary(value);
    await refresh();
    await select(library.id);
  } catch (e) {
    if (e instanceof Error) ElMessage.error(e.message);
  }
}

async function manage() {
  if (!active.value) return;
  try {
    members.value = await listMembers(active.value.id);
    username.value = "";
    dialog.value = true;
  } catch (e) {
    if (e instanceof Error) ElMessage.error(e.message);
  }
}

async function updateMember(name: string, next?: Role) {
  const id = active.value?.id;
  if (!id) return;
  try {
    if (next) await saveMember(id, { username: name, role: next });
    else {
      await ElMessageBox.confirm(
        `移除「${name}」后，该成员将无法查看本库的文档和历史引用。`,
        "移除成员",
      );
      await removeMember(id, name);
    }
    members.value = await listMembers(id);
    username.value = "";
  } catch (e) {
    if (e instanceof Error) ElMessage.error(e.message);
  }
}

watch(active, (library) => {
  if (library) sessionStorage.setItem(storageKey.value, library.id);
});
watch(
  () => route.query.libraryId,
  () => {
    dialog.value = false;
    members.value = [];
  },
);
watch(
  () => route.fullPath,
  () => {
    if (!route.query.libraryId) refresh();
  },
);
function expire() {
  auth.resetStore();
}
onMounted(() => {
  refresh();
  window.addEventListener("focus", refresh);
  window.addEventListener("groundedrun:access-changed", refresh);
  window.addEventListener("groundedrun:session-expired", expire);
});
onUnmounted(() => {
  requestId++;
  window.removeEventListener("focus", refresh);
  window.removeEventListener("groundedrun:access-changed", refresh);
  window.removeEventListener("groundedrun:session-expired", expire);
});
</script>

<template>
  <div class="flex-grow bg-layout p-4">
    <div class="flex flex-wrap items-center gap-3">
      <label for="library-picker">当前知识库</label>
      <ElSelect
        id="library-picker"
        :model-value="active?.id"
        aria-label="当前知识库"
        style="width: 220px"
        @change="select"
      >
        <ElOption
          v-for="l in libraries"
          :key="l.id"
          :value="l.id"
          :label="l.name"
        />
      </ElSelect>
      <span v-if="active">{{ labels[active.role] }}</span>
      <ElButton
        v-if="route.name === 'knowledge' && active?.role === 'OWNER'"
        @click="manage"
        >管理成员</ElButton
      >
      <ElButton
        v-if="route.name === 'knowledge' && auth.userInfo.userName === 'admin'"
        @click="create"
        >新建知识库</ElButton
      >
    </div>
    <p v-if="error" role="alert">
      {{ error }} <ElButton link @click="refresh">重试</ElButton>
    </p>
    <slot v-else-if="active" :library="active" />
    <p v-else-if="!loading" class="p-4">
      当前账号没有所选知识库的访问权限，请选择已加入的库或联系知识库所有者。
    </p>
    <ElDialog
      v-if="active?.role === 'OWNER'"
      v-model="dialog"
      :title="`${active.name} · 成员管理`"
      width="min(560px, 95vw)"
    >
      <form
        class="flex items-center gap-2"
        @submit.prevent="updateMember(username, role)"
      >
        <ElInput
          v-model="username"
          aria-label="成员用户名"
          placeholder="已注册的用户名"
        />
        <ElSelect v-model="role" aria-label="成员角色" style="min-width: 90px">
          <ElOption label="只读" value="READER" /><ElOption
            label="编辑"
            value="EDITOR"
          />
        </ElSelect>
        <ElButton
          native-type="submit"
          type="primary"
          :disabled="!username.trim()"
          >保存成员</ElButton
        >
      </form>
      <ul class="mt-4">
        <li
          v-for="m in members"
          :key="m.username"
          class="flex items-center justify-between gap-2 py-2"
        >
          <span>{{ m.username }} · {{ labels[m.role] }}</span>
          <ElButton
            v-if="m.role !== 'OWNER'"
            link
            type="danger"
            @click="updateMember(m.username)"
            >移除</ElButton
          >
        </li>
      </ul>
    </ElDialog>
  </div>
</template>
