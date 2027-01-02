# 20.1～20.2 租户 API 与升级验证

[能力清单](../../README.md#能力清单) · [第二十轮设计](round-20.md) · [V22 迁移](../../apps/groundedrun-api/src/main/resources/db/migration/V22__tenant_workspaces.sql) · [租户接口](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/access/TenantController.java)

**适用范围**　V22 假设升级前的一个实例属于一个组织。所有旧库进入默认租户的默认工作空间。如果旧实例混合了多个客户，先在副本按客户核实并拆分数据，勿直接运行这份默认映射。升级前停止旧服务与后台消费者，备份数据库、原件、知识源密钥和外部索引。迁移会锁定库及授权表，检查历史引用并回填授权，需预留停写窗口。

## 选择运行模式

- 默认 `GROUNDEDRUN_MULTI_TENANT=false`。Flyway 仍执行 V22。仅带库 ID 的旧链接仍可用。自 [20.3](round-20.3.md) 起，控制台和脚本访问内容必须显式指定库。仅在默认空间，兼任租户和空间管理员的库所有者可在给注册账号授予库角色时一并加入上级。平台创建第二个租户返回 409。
- 先在隔离测试实例设置 `GROUNDEDRUN_MULTI_TENANT=true` 并重启 API。身份来自登录会话，当前范围由每个请求指定。知识库目录必须指定租户和空间，内容请求必须指定知识库，注册账号需要逐级显式授权。已有其他租户的库若误用兼容模式，管理和业务请求返回 503。
- 20.3 已接入控制台租户和空间切换。[20.4](round-20.4.md) 已加入流式问答、工具及后台发布的授权复核。开放多租户前请执行 [20.5 发布检查](round-20.5.md#生产发布与恢复)。已有多租户写入后，不可将旧服务接回该数据库。

## 调用顺序

通过 `POST /auth/login` 登录，保留 HttpOnly 会话 Cookie。写请求都带 `X-GroundedRun: 1`，JSON 请求带 `Content-Type: application/json`。示例中 `{t}`、`{w}`、`{l}` 分别是租户、空间、库的 UUID，`{u}` 是已注册用户名。名称允许重复。

| 身份 | 方法与路径 | 参数或结果 |
| --- | --- | --- |
| 平台管理员 | `GET /platform/tenants` | 所有租户的 ID、名称和启用状态。无默认内容授权。 |
| 平台管理员 | `POST /platform/tenants` | `{"name":"甲公司","administrator":"alice"}`，同时创建默认工作空间，首任管理员兼任该空间管理员。 |
| 平台管理员 | `PUT /platform/tenants/{t}/administrators/{u}` | 追加租户管理员，不授予空间或库角色。 |
| 平台管理员 | `PUT /platform/tenants/{t}/state` | `{"active":false}` 停用，改为 `true` 恢复。保留成员与历史。 |
| 登录账号 | `GET /tenants`、`GET /tenants/{t}/workspaces` | 只列本人加入且租户有效的范围和角色。 |
| 租户管理员 | `GET /tenants/{t}/members`、`POST /tenants/{t}/members` | 列表或新增 `{"username":"bob","role":"TENANT_MEMBER"}`，重复添加返回 409。 |
| 租户管理员 | `PUT /tenants/{t}/members/{u}`、`DELETE /tenants/{t}/members/{u}` | 调整 `{"role":"TENANT_ADMIN"}` 或移除。移除在同一事务撤销本租户下的空间和库角色。 |
| 空间管理员或租户管理员 | `PUT /tenants/{t}/workspaces/{w}/members/{u}` | 空间管理员添加 `{"role":"WORKSPACE_MEMBER"}`，租户管理员可指定 `WORKSPACE_ADMIN`。只接受本租户成员。 |
| 空间成员 | `GET /libraries?tenantId={t}&workspaceId={w}` | 仅列本人获权的库。空间管理员可用相同地址 POST `{"name":"产品手册"}` 建库并成为所有者。 |
| 库所有者 | `PUT /libraries/{l}/members` | `{"username":"bob","role":"READER"}` 或 `EDITOR`，目标必须已加入该空间。 |
| 库所有者 | `PUT /libraries/{l}/owner` | `{"username":"bob"}`，原子移交给另一位现有库成员，原所有者改为编辑。 |
| 库成员 | `GET /knowledge/documents?libraryId={l}&tenantId={t}&workspaceId={w}` | 按真实归属校验全部范围。只带 `libraryId` 的旧链接仍会反查上级。 |

服务端核对路径、查询参数和请求头 `X-Tenant-Id`、`X-Workspace-Id`、`X-Library-Id`。范围 ID 不写入 JSON 表单。未登录返回 401，缺少必要范围、重复参数、相同 ID 的多个来源冲突或表单无效返回 400。缺少写标记或已知范围内角色不足返回 403。多租户模式下，访问未加入的范围、停用租户或资源父级不匹配返回 404。

成员修改按租户串行校验。移除唯一租户管理员、唯一空间管理员或库的唯一所有者会返回 409，先指定继任者或移交所有权。租户角色和空间、库角色可独立调整。停用后恢复保留尚未撤销的授权。删除后重新加入需要重新授权。库授权 ID 与租户状态变更标识绑定 Agent 待确认选项，原选项无法因恢复或重新授权再次生效。

## 迁移与恢复演练

验证环境使用隔离的 PostgreSQL 17、MinIO、pgvector、本地 Ollama `qwen3:1.7b`。从 [V21 代码](https://github.com/liqihua/groundedrun/tree/35d9ffea873741d97df6a8bfa0c5a40c8afb1c22) 创建测试数据，未读取真实客户资料。另用不带 vector 扩展的 PostgreSQL 空库启动 Milvus 模式。

| 检查 | 结果 |
| --- | --- |
| 备份恢复、V21 → V22 | 34 张原业务表、583 行，原有列按行计算 SHA-256 再按表汇总。恢复后、升级后指纹与行数均相同。 |
| 账号与权限 | 9 个账号、20 个库、24 条库授权。保留 20 个 OWNER、3 个 EDITOR、1 个 READER。4 个账号进入默认租户和空间，另 5 个仍无授权。同名库保持各自 ID。 |
| 文档与运行 | 26 份文档、29 个版本、27 个片段、1 个知识源、11 个会话、13 次问答、8 条引用、27 次 Agent 运行、107 条评测结果。保留原件存储键、向量记录和版本号。 |
| 实际接口回放 | 单租户和多租户模式分别核对库授权、来源、评测结果、旧会话、引用、版本与 MinIO 原件。更新到第 2 版后，第 1 版的引用仍可下载原件。 |
| 故障注入 | 在两个副本中分别移除唯一所有者、改坏引用片段 ID。两次 Flyway 都中止，原业务表指纹不变，未留下租户表。按备份恢复原授权后重试成功。 |
| 关系约束 | 4 次直接写入非法空间或库授权均被 PostgreSQL 外键拒绝。 |
| 权限矩阵 | pgvector 与 Milvus 分别通过 7/7 组。覆盖同名公司、库、文件，跨租户不同角色、管理员无内容权、伪造范围、真实检索与问答、原件与统计隔离、已有会话撤权、停启、旧确认失效和并发降级。 |
| 配置回退 | 已有多个租户时关闭多租户开关，租户列表、平台列表、库目录、文档请求均返回 503。 |

后端 `mvn -o -B clean verify` 通过 125 项测试。升级后的兼容模式通过 57 项回归，包括库授权、文档、检索、问答、反馈、评测、经验、Agent 和模拟 GitHub、语雀上游的同步。控制台已改用服务端返回的 `library:create` 权限展示新建按钮，修改组件的 ESLint、控制台类型检查和生产构建通过。

### 复验方法

仅使用可丢弃的实例。测试脚本会注册用户并写入数据。设置 `GROUNDEDRUN_TEST_API` 和该测试实例专用的 `GROUNDEDRUN_TEST_ADMIN_PASSWORD`，通过标准 PostgreSQL 客户端环境变量指定测试库。保持两版使用相同的存储桶、索引及密钥。私有清单包含测试资源 ID 和指纹，勿提交。

1. 在 V21 上生成样本。实测还先运行 `test_library_access`、`test_evaluation`、`test_run_quality`、`test_agent_resume` 共 13 个旧版用例，以覆盖更多历史状态。用新版仓库中的[回放脚本](../../tests/check_tenant_upgrade.py)记录升级前结果。

   ```bash
   umask 077
   work=$(mktemp -d)
   python3 -B tests/check_tenant_upgrade.py seed "$work/links.json"
   ```

2. 停止写入和消费者，执行[数据快照](../../tests/tenant_snapshot.sql)并备份。在空的隔离副本上用 `pg_restore --exit-on-error` 恢复，核对快照。切换 PostgreSQL 客户端与新版 API 的连接到该副本。

   ```bash
   psql -XqAt -v ON_ERROR_STOP=1 -f tests/tenant_snapshot.sql > "$work/before"
   pg_dump -Fc -f "$work/v21.dump"
   ```

3. 启动新版 API 应用 V22，在新增租户或写新数据前核对。执行[归属与外键检查](../../tests/check_tenant_migration.sql)，脚本中的探测写入自动回滚。

   ```bash
   psql -XqAt -v ON_ERROR_STOP=1 -f tests/tenant_snapshot.sql > "$work/after"
   diff -u "$work/before" "$work/after"
   psql -XqAt -v ON_ERROR_STOP=1 -f tests/check_tenant_migration.sql
   python3 -B tests/check_tenant_upgrade.py verify "$work/links.json"
   # 在隔离副本启用多租户并重启 API 后，以真实租户和空间枚举目录
   python3 -B tests/check_tenant_upgrade.py verify "$work/links.json" --scoped
   ```

4. 分别在独立的 pgvector 和 Milvus 多租户测试实例运行[租户测试](../../tests/test_tenant_access.py)。每个实例使用独立数据库、桶、Lucene 目录及 Milvus 集合。测试需要本地问答模型。

   ```bash
   GROUNDEDRUN_TEST_MULTI_TENANT=1 PYTHONPATH=tests python3 -B -m unittest -v test_tenant_access
   ```

如升级失败，停止新版服务，检查 Flyway 仍停留在 V21，并对比故障注入前后的快照。按备份核实缺失的角色或引用，修复副本后重试。无法确认原始归属时恢复一致的备份，禁止自动给管理员补授全部库的所有权。
