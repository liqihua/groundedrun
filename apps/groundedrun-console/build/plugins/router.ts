import type { RouteMeta } from 'vue-router';
import ElegantVueRouter from '@elegant-router/vue/vite';
import type { RouteKey } from '@elegant-router/types';

export function setupElegantRouter() {
  return ElegantVueRouter({
    layouts: {
      base: 'src/layouts/base-layout/index.vue',
      blank: 'src/layouts/blank-layout/index.vue'
    },
    customRoutes: {
      names: [
        'exception_403',
        'exception_404',
        'exception_500',
        'document_project',
        'document_project-link',
        'document_vue',
        'document_vite',
        'document_unocss',
        'document_naive',
        'document_antd',
        'document_element-plus',
        'document_alova'
      ]
    },
    routePathTransformer(routeName, routePath) {
      const key = routeName as RouteKey;

      if (key === 'login') {
        const modules: UnionKey.LoginModule[] = ['pwd-login', 'code-login', 'register', 'reset-pwd', 'bind-wechat'];

        const moduleReg = modules.join('|');

        return `/login/:module(${moduleReg})?`;
      }

      return routePath;
    },
    onRouteMetaGen(routeName) {
      const key = routeName as RouteKey;

      const constantRoutes: RouteKey[] = ['login', '403', '404', '500'];

      const meta: Partial<RouteMeta> = {
        title: key,
        i18nKey: `route.${key}` as App.I18n.I18nKey
      };

      if (constantRoutes.includes(key)) {
        meta.constant = true;
      }

      if (key === 'quality') meta.icon = 'mdi:chart-timeline-variant';
      if (key === 'quality_dashboard') {
        meta.icon = 'mdi:view-dashboard-outline';
        meta.order = 0;
      }
      if (key === 'quality_datasets') {
        meta.icon = 'mdi:database-edit-outline';
        meta.order = 3;
      }
      if (key === 'quality_jobs') {
        meta.icon = 'mdi:flask-outline';
        meta.order = 4;
      }
      if (key === 'quality_experience') {
        meta.icon = 'mdi:book-lightbulb-outline';
        meta.order = 5;
      }
      if (key === 'quality_runs') {
        meta.icon = 'mdi:timeline-text-outline';
        meta.order = 1;
      }
      if (key === 'quality_feedback') {
        meta.icon = 'mdi:comment-text-outline';
        meta.order = 2;
      }
      if (key === 'agent') meta.icon = 'mdi:robot-outline';
      if (key === 'chat') meta.icon = 'mdi:message-text-outline';
      if (key === 'knowledge') meta.icon = 'mdi:bookshelf';
      if (key === 'sources') meta.icon = 'mdi:cloud-sync-outline';

      return meta;
    }
  });
}
