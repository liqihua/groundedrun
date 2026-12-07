<script setup lang="ts">
import { ref } from "vue";
import { ElMessage } from "element-plus";
import { useRouterPush } from "@/hooks/common/router";
import { baseURL, apiFetch } from "@/service/api/local";
const { toggleLoginModule } = useRouterPush();
const username = ref("");
const password = ref("");
const error = ref("");
const busy = ref(false);
async function register() {
  busy.value = true;
  error.value = "";
  try {
    const response = await apiFetch(baseURL + "/auth/register", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        userName: username.value,
        password: password.value,
      }),
    });
    if (!response.ok)
      throw new Error((await response.json()).detail || "注册失败");
    ElMessage.success("账号已创建，请联系知识库所有者添加成员权限");
    await toggleLoginModule("pwd-login");
  } catch (e) {
    error.value = e instanceof Error ? e.message : "注册失败";
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <form class="grid gap-4" @submit.prevent="register">
    <ElInput
      v-model="username"
      aria-label="用户名"
      autocomplete="username"
      placeholder="用户名（字母、数字、点、横线或下划线）"
    />
    <ElInput
      v-model="password"
      aria-label="密码"
      type="password"
      autocomplete="new-password"
      placeholder="密码至少 12 个字符"
      show-password
    />
    <p v-if="error" role="alert">{{ error }}</p>
    <ElButton type="primary" native-type="submit" :loading="busy"
      >注册</ElButton
    >
    <ElButton link @click="toggleLoginModule('pwd-login')">返回登录</ElButton>
  </form>
</template>
