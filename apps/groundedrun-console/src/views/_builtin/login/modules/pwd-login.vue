<script setup lang="ts">
import { ref } from "vue";
import { useAuthStore } from "@/store/modules/auth";
import { useRouterPush } from "@/hooks/common/router";
const auth = useAuthStore();
const { toggleLoginModule } = useRouterPush();
const username = ref("");
const password = ref("");
</script>

<template>
  <form class="grid gap-4" @submit.prevent="auth.login(username, password)">
    <ElInput
      v-model="username"
      aria-label="用户名"
      autocomplete="username"
      placeholder="用户名"
    />
    <ElInput
      v-model="password"
      aria-label="密码"
      type="password"
      autocomplete="current-password"
      placeholder="密码"
      show-password
    />
    <ElButton type="primary" native-type="submit" :loading="auth.loginLoading"
      >登录</ElButton
    >
    <ElButton link @click="toggleLoginModule('register')">注册账号</ElButton>
  </form>
</template>
