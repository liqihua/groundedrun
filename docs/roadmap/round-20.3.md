# 20.3 工作空间管理与控制台切换

[能力清单](../../README.md#能力清单) · [第二十轮设计](round-20.md) · [20.1～20.2 租户与迁移](round-20-validation.md) · [V23 迁移](../../apps/groundedrun-api/src/main/resources/db/migration/V23__workspace_lifecycle.sql)

## 从登录到选库

默认使用单租户兼容模式。升级时先备份，在隔离副本验证 V23，并一起升级控制台和 API。现有空间初始均为未归档。两种模式的内容请求都要显式选库，旧客户端和原件迁移脚本需同步更新。先在隔离环境启用 `GROUNDEDRUN_MULTI_TENANT=true`。服务器如何中断旧任务见 [20.4](round-20.4.md)，审计查询和发布验收见 [20.5](round-20.5.md)。

1. 登录后打开知识库。顶部按「租户 → 工作空间 → 知识库」选择。只有本人已加入且可用的范围会出现在选择器中。重名选项附带 ID 前缀。
2. 平台管理员可在「租户管理」中停启租户、委派管理员。多租户模式还可创建租户，首任租户管理员同时管理默认空间。租户管理员通过「租户成员」添加已注册账号。
3. 租户管理员在「工作空间」中创建空间，指定本租户成员为首任空间管理员。若指定其他人，创建者需另获授权才能进入。管理目录可查看归档状态，不赋予内容权限。
4. 空间管理员可改名、管理「空间成员」及「新建知识库」。库所有者在「知识库成员」授予只读或编辑权限，或向已有成员移交所有权。兼容模式仅在默认空间保留[直接邀请](../../README.md#知识库成员与文档下架)。
5. 删除空间成员会撤销其在该空间下的全部库角色，其他空间的授权不变。重新加入时需重新授予库角色。归档保留成员、文档、历史与原件，恢复时只有仍有效的授权可用。归档前的 Agent 待确认选项失效，其他空间的待确认选项不受影响。

## 切换与权限复核

- [控制台选择器](../../apps/groundedrun-console/src/layouts/modules/global-content/library-workspace.vue)以当前标签页 URL 为准。切换上级清空下级，切换模块只沿用范围。会话选择按账号、租户、空间和库写入本页 `sessionStorage`。退出清理选择，并通知其他标签页重置登录状态。
- [请求封装](../../apps/groundedrun-console/src/service/api/local.ts)为内容请求附加三级 ID，在切换时取消本页的请求和 SSE 读取。重新加载角色后才渲染目标页，迟到响应不能覆盖新页面。浏览器取消读取无法撤回服务端已收到的操作。
- 管理变更只向同源其他标签页发送随机通知，各页独立复核自己的选择。获得焦点、重新可见、可见期间每 30 秒以及内容接口拒绝访问时会复核。其他设备撤权后，已显示的内容可能保留到下次复核。新请求按服务端当前授权判断。
- 旧链接只有 `libraryId` 时，先请求 `GET /libraries/{libraryId}/scope`，对当前账号验权后补入真实父级。父级冲突、无权、停用或归档时清除页面和链接中的资源参数，提示重新选择。不会自动切换到另一个库。
- 两种模式下，`/knowledge/**`、`/chat/**` 缺少 `libraryId` 或等效请求头 `X-Library-Id` 返回 400。目录请求使用 `GET /libraries?tenantId={t}&workspaceId={w}`。控制台发起的 API 请求可带 `X-GroundedRun-User` 校验预期账号，与登录会话不符返回 401，身份始终取自服务端会话。

## 工作空间接口

[WorkspaceController](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/access/WorkspaceController.java) 的路径前缀为 `/tenants/{t}/workspaces`。下表中 `{w}` 为工作空间 UUID，`{u}` 为已注册用户名。沿用[登录 Cookie、写请求标记和租户接口](round-20-validation.md#调用顺序)。

| 方法与后缀 | 操作人 | 行为 |
| --- | --- | --- |
| GET 前缀本身 | 租户成员 | 返回本人已加入的未归档空间和角色 |
| GET `/manage` | 租户管理员 | 查看本租户空间名称、ID 和归档状态 |
| POST 前缀本身 | 租户管理员 | 创建空间，提交 `{"name":"研发部","administrator":"alice"}` |
| PUT `/{w}` | 空间管理员 | 改名，提交 `{"name":"研发一部"}` |
| PUT `/{w}/state` | 租户管理员 | 提交 `{"archived":true}` 归档，设为 `false` 恢复 |
| GET `/{w}/members` | 空间管理员 | 查看本空间成员和角色 |
| PUT `/{w}/members/{u}` | 空间管理员或租户管理员 | 前者可添加 `{"role":"WORKSPACE_MEMBER"}`，后者可指定 `WORKSPACE_ADMIN`。对象须为租户成员 |
| DELETE `/{w}/members/{u}` | 空间管理员 | 撤销该空间及其下属知识库的授权 |

降级或移除空间管理员需要同时具备租户管理员和该空间管理员身份。并发调权按租户串行检查。移除最后一名管理员或库的唯一所有者返回 409，须先指定继任者或移交所有权。归档空间也受这一保护。

## 验证记录

所有测试使用独立实例和合成数据。PostgreSQL 17 配合 MinIO，分别验证 pgvector 与 Milvus。浏览器使用 pgvector、Chrome 和本地 Ollama `qwen3:1.7b`。

| 检查 | 结果 |
| --- | --- |
| [V22](https://github.com/liqihua/groundedrun/tree/fef21974aa30f364d10965b69d3192e60e6fbf49) → V23 | [旧业务列快照](../../tests/tenant_snapshot.sql)覆盖 34 张表、48 行，前后行数与指纹一致。[接口回放](../../tests/check_tenant_upgrade.py)核对授权、知识源、评测、会话、2 条引用、版本和 MinIO 原件，关系约束检查通过。 |
| 后端构建与兼容模式 | Maven 125 项通过，既有 API 回归 57 项通过。文档和会话接口缺少库 ID 均返回 400，显式指定可访问库均返回 200。 |
| [租户](../../tests/test_tenant_access.py)及[空间](../../tests/test_workspace_access.py)接口 | pgvector 11/11，Milvus 11/11。覆盖同名资源、跨租户和跨空间越权、管理与内容分权、归档恢复、撤权、旧确认失效及并发降级。 |
| [浏览器回放](../../tests/workspace_console.cjs) | 两个租户、三个空间，同名库和文件分别写入 450、650、880 元。核对上传、下载、检索、问答与引用，跨租户只读和编辑切换、原页降级、空间改名，双标签页、历史导航、旧书签、撤权、归档恢复及退出。延迟检索、问答和 Agent 的真实响应后切换，验证取消信号、新页面状态和请求范围。覆盖六个质量管理页面。 |
| 前端构建 | 变更文件 ESLint 零警告，vue-tsc 类型检查和 Vite 生产构建通过。 |

### 复现权限与浏览器测试

按[本地启动](../../README.md#本地启动)配置独立数据库、原件与索引、Embedding 和聊天模型。API 启用多租户，在测试环境设置 `GROUNDEDRUN_TEST_ADMIN_PASSWORD`。测试会创建账号、租户和文档。两种向量后端请使用独立的数据目录与数据库。

```sh
export GROUNDEDRUN_TEST_API=http://127.0.0.1:8080
export GROUNDEDRUN_TEST_MULTI_TENANT=1
PYTHONPATH=tests python3 -B -m unittest -v test_tenant_access test_workspace_access
```

另开终端启动控制台，使用开发代理指向该 API。浏览器测试要求本机已安装 Chrome。先完成生产构建再回放，避免路由生成器触发开发页刷新。

```sh
cd apps/groundedrun-console
VITE_SERVICE_BASE_URL=http://127.0.0.1:8080 pnpm exec vite --mode test --port 5173
```

在设置了测试变量的原终端，从仓库根目录运行。Playwright 装在临时目录，不改变应用依赖。

```sh
tmp=$(mktemp -d)
npm install --prefix "$tmp" playwright-core@1.66.1 --no-audit --no-fund
GROUNDEDRUN_TEST_CONSOLE=http://127.0.0.1:5173 NODE_PATH="$tmp/node_modules" node tests/workspace_console.cjs
```
