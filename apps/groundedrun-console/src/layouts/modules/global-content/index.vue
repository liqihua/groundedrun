<script setup lang="ts">
import LibraryWorkspace from "./library-workspace.vue";
import { computed } from "vue";
import { LAYOUT_SCROLL_EL_ID } from "@sa/materials";
import { useAppStore } from "@/store/modules/app";
import { useThemeStore } from "@/store/modules/theme";
import { useRouteStore } from "@/store/modules/route";
import { useTabStore } from "@/store/modules/tab";

defineOptions({ name: "GlobalContent" });

interface Props {
  /** Show padding for content */
  showPadding?: boolean;
}

withDefaults(defineProps<Props>(), {
  showPadding: true,
});

const appStore = useAppStore();
const themeStore = useThemeStore();
const routeStore = useRouteStore();
const tabStore = useTabStore();

const transitionName = computed(() =>
  themeStore.page.animate ? themeStore.page.animateMode : "",
);

function resetScroll() {
  const el = document.querySelector(`#${LAYOUT_SCROLL_EL_ID}`);

  el?.scrollTo({ left: 0, top: 0 });
}
</script>

<template>
  <RouterView v-slot="{ Component, route }">
    <Transition
      :name="transitionName"
      mode="out-in"
      @before-leave="appStore.setContentXScrollable(true)"
      @after-leave="resetScroll"
      @after-enter="appStore.setContentXScrollable(false)"
    >
      <KeepAlive
        :include="routeStore.cacheRoutes"
        :exclude="routeStore.excludeCacheRoutes"
      >
        <LibraryWorkspace
          v-if="
            appStore.reloadFlag &&
            (route.name === 'knowledge' || route.name === 'chat' || route.name === 'agent' || route.name === 'sources' || String(route.name).startsWith('quality_'))
          "
          v-slot="{ library }"
        >
          <component
            :is="Component"
            :key="String(route.name) + library.id"
            v-bind="route.name === 'knowledge' || route.name === 'sources' || route.name === 'agent' ? { role: library.role } : {}"
          />
        </LibraryWorkspace>
        <component
          :is="Component"
          v-else-if="appStore.reloadFlag"
          :key="tabStore.getTabIdByRoute(route)"
          :class="{ 'p-16px': showPadding }"
          class="flex-grow bg-layout transition-300"
        />
      </KeepAlive>
    </Transition>
  </RouterView>
</template>

<style></style>
