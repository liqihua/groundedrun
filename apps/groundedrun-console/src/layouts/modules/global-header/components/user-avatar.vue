<script setup lang="ts">
import { request, baseURL } from "@/service/api/local";
import { useAuthStore } from "@/store/modules/auth";
import { useRouterPush } from "@/hooks/common/router";
import { $t } from "@/locales";

defineOptions({ name: "UserAvatar" });

const authStore = useAuthStore();
const { toLogin } = useRouterPush();

function loginOrRegister() {
  toLogin();
}

async function logout() {
  try {
    await window.$messageBox?.confirm(
      $t("common.logoutConfirm"),
      $t("common.tip"),
      { type: "warning" },
    );
    await request<void>(baseURL + "/auth/logout", { method: "POST" });
    await authStore.resetStore();
  } catch (e) {
    if (e instanceof Error) window.$message?.error(e.message);
  }
}
</script>

<template>
  <ElButton v-if="!authStore.isLogin" text @click="loginOrRegister">
    {{ $t("page.login.common.loginOrRegister") }}
  </ElButton>

  <ElDropdown v-else class="px-14px" trigger="click" @command="logout">
    <template #dropdown>
      <ElDropdownMenu>
        <ElDropdownItem command="logout">{{
          $t("common.logout")
        }}</ElDropdownItem>
      </ElDropdownMenu>
    </template>
    <div class="flex items-center">
      <SvgIcon icon="ph:user-circle" class="mr-5px text-icon-large" />
      <span :title="authStore.userInfo.userName" class="account-name truncate text-16px font-medium">{{
        authStore.userInfo.userName
      }}</span>
    </div>
  </ElDropdown>
</template>

<style scoped>
.account-name {
  max-width: clamp(0px, 100vw - 310px, 12rem);
}
</style>
