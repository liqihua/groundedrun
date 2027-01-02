import { baseURL, request } from './local';

export const actions = {
  TENANT_CREATE: '创建租户',
  TENANT_STATE: '启用或停用租户',
  TENANT_DELEGATE: '委派租户管理员',
  TENANT_ADD: '添加租户成员',
  TENANT_CHANGE: '修改租户角色',
  TENANT_REMOVE: '移除租户成员',
  WORKSPACE_CREATE: '创建空间',
  WORKSPACE_RENAME: '空间改名',
  WORKSPACE_STATE: '归档或恢复空间',
  WORKSPACE_GRANT: '设置空间角色',
  WORKSPACE_REMOVE: '移除空间成员',
  LIBRARY_CREATE: '创建知识库',
  LIBRARY_GRANT: '设置知识库角色',
  LIBRARY_REMOVE: '移除知识库成员',
  LIBRARY_TRANSFER: '移交知识库',
  MODEL_CONFIGURE: '设置模型与预算',
  AGENT_CREATE: '创建 Agent',
  AGENT_EDIT: '保存 Agent 草稿',
  AGENT_RELEASE: '发布、回滚或下架 Agent',
  SKILL_UPLOAD: '提交技能版本',
  SKILL_REVIEW: '审核技能版本',
  SKILL_ACTIVATE: '调整技能授权',
  MCP_REGISTER: '注册 MCP 服务',
  MCP_SYNC: '刷新 MCP 工具',
  MCP_GRANT: '调整 MCP 工具授权',
  MCP_STATE: '切换 MCP 服务状态',
  MCP_REMOVE: '移除 MCP 服务',
  AGENT_CONFIGURE: '切换 Agent 工具',
  DATABASE: '数据库变更'
};

export const results = { SUCCESS: '成功', DENIED: '拒绝', FAILED: '失败' };

export interface AuditEvent {
  id: string;
  occurredAt: string;
  actor: string | null;
  requestId: string;
  tenantId: string | null;
  workspaceId: string | null;
  libraryId: string | null;
  action: keyof typeof actions;
  result: keyof typeof results;
  targetType: string;
  targetId: string | null;
  previousValue: string | null;
  nextValue: string | null;
  errorStatus: number | null;
}

export function listAudit(tenantId: string | undefined, filters: URLSearchParams, signal: AbortSignal) {
  const scope = tenantId ? `tenants/${tenantId}` : 'platform';
  return request<{ items: AuditEvent[]; next: string | null }>(`${baseURL}/${scope}/audit?${filters}`, { signal });
}
