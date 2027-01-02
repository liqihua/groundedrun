# 第二十三轮 · MCP 接入

GroundedRun 作为 MCP 客户端，让自定义 Agent 查询外部只读服务。以差旅助手为例，空间管理员向一个知识库开放 `handbook / lookup`，库所有者将它绑定到助手。成员提问“查询杭州差旅额度”，ReactAgent 根据工具说明生成城市参数，工作台将服务返回的文本显示在对应步骤。内置诊断助手和问答工作台继续使用原有工具。

## 部署配置

默认服务清单为空。先核对[工作空间与成员](round-20.3.md)和[空间模型](round-21.md)，选择支持工具调用的聊天模型。将以下示例中的域名和工作空间 UUID 换成实际值，通过密钥管理系统为 API 进程注入 `GROUNDEDRUN_MCP_KEY_HANDBOOK`，统一更新并重启所有 API 实例。

```sh
export GROUNDEDRUN_MCP_SERVERS='[
  {
    "id": "handbook",
    "url": "https://handbook.example.org/mcp",
    "keyRef": "GROUNDEDRUN_MCP_KEY_HANDBOOK",
    "workspaces": ["8f482e83-f111-47d1-a4b3-87cd0d15bde4"],
    "readOnlyTools": ["lookup"]
  }
]'
```

| 字段 | 约束 |
| --- | --- |
| `id` | 部署内唯一的服务别名，以小写字母开头，可用小写字母、数字、下划线、连字符，最长 48 个字符。管理界面只接受清单中的别名。 |
| `url` | 固定 HTTPS 地址，禁止用户信息、查询参数、片段和跳转。本机开发可对 `localhost`、`127.0.0.1` 或 `[::1]` 使用 HTTP。 |
| `keyRef` | 可选的 Bearer 环境变量名，前缀为 `GROUNDEDRUN_MCP_KEY_`。省略时匿名访问，配置后缺少密钥会阻断调用。变更地址或密钥引用名需移除后重新注册，原变量下轮换密钥后重启即可。 |
| `workspaces` | 允许注册和使用的工作空间 UUID 列表。`["*"]` 表示所有空间，仅适用于可全局共享的服务或隔离测试。 |
| `readOnlyTools` | 经部署人员核实的只读工具原名。远端标注可能写入、破坏数据或参数结构不受支持的工具无法授权。空列表适合先发现再审核。 |

**外部服务的数据边界由服务凭据决定。** 每个服务别名使用一套凭据。需要隔离上游业务数据时，为各租户或空间分别配置别名、最小权限凭据和上游数据范围。GroundedRun 控制调用资格，无法替上游判断某条业务记录对用户是否可读。请限制 API 的网络出口，核实工具的实际行为、参数和描述。模型会看到工具说明与参数结构。它生成的参数可能含有用户输入。请求不会自动携带平台登录凭据或库内文档。

## 从发现到使用

1. 空间管理员在顶部选择工作空间，打开「MCP 服务」，选择 `handbook`，点击「注册并发现」。系统分页拉取工具清单。查看工具说明、输入参数和不可授权原因。所有新工具默认零授权。
2. 「测试连接」只报告工具数。「刷新工具」成功后一次性更新本地目录，失败时保留原目录。两个管理员并发操作遇到版本冲突时，点击「重新加载」核对现状。
3. 在「知识库授权」选择已加入的目标库和最低角色。默认仅所有者，可选编辑及以上或全部成员。在 `lookup` 上点击「保存授权」。每个库、每个工具独立设置。
4. 库所有者从「Agent 工作台 → Agent 与 Prompt 管理」新建助手，只勾选 `handbook / lookup`。提示词示例为“查询差旅额度时调用差旅查询工具，city 只填城市名，查询一次后完成”。保存并调试，核对外部服务、实际步骤和结果，再按[版本流程](round-22.md)发布。
5. 成员须满足全部绑定工具的角色要求。运行前可见可能接收参数的服务和工具名。结果以纯文本显示，模型只收到状态和条数，无法基于外部原文继续推理或生成知识库引用。管理审计可查授权变更，个人运行记录可查工具别名、状态、条数和耗时。

## 变更与权限

| 情况 | 行为 |
| --- | --- |
| 未加入空间、空间归档或租户停用 | 阻断管理和运行。管理请求在网络发现前和落库前分别验权。 |
| 取消某个库的授权 | 对应 Agent 停止对该库成员可用。重新授权同一个工具后可发起新任务，旧请求不能恢复。 |
| 停用服务 | 所有绑定该服务的助手停止可用，授权保留。先停用再移除，移除会清理工具和授权。 |
| 远端删除工具或变更名称、说明、输入结构、读写风险 | 在发出工具请求前再次发现并比对已批准的定义，不匹配则拦截。刷新时移除失效授权，为变更项生成新 ID。管理员重新授权后，库所有者仍需重新绑定并发布。 |
| 任务运行期间权限或配置变化 | 运行固定授权 ID 和服务修订号，模型、工具调用和返回前复查。即使同一服务只刷新目录或修改其他授权，也可能中止在途任务。撤权可阻断后续步骤并丢弃未交付结果，无法撤回已发送的参数或已展示的内容。 |

[管理接口](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/access/McpController.java)前缀为 `/tenants/{tenantId}/workspaces/{workspaceId}/mcp`，仅当前空间管理员可用。变更记录写入管理审计，包含操作者、范围、目标、结果与变更前后值。工具审计沿用 `runId`。两类审计均不存工具实参、返回正文或密钥。

| 方法及相对路径 | 输入与行为 |
| --- | --- |
| `GET`、`POST` | 查询目录，或用 `{"provider":"handbook"}` 注册并发现。 |
| `POST /{server}/test`、`POST /{server}/sync` | 提交当前 `revision`，测试或刷新。 |
| `PUT /{server}`、`DELETE /{server}?revision=…` | 用 `revision` 和 `enabled` 启停，或通过查询参数指定版本移除。 |
| `PUT /{server}/tools/{tool}/grant` | 提交 `revision`、`libraryId`、`role`。角色为 `READER`、`EDITOR`、`OWNER`，传 `null` 撤销。 |

## 协议和限制

[客户端实现](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/mcp/McpClient.java)采用 [Streamable HTTP](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports)，按[初始化流程](https://modelcontextprotocol.io/specification/2025-11-25/basic/lifecycle)建立短会话，使用 [tools/list 和 tools/call](https://modelcontextprotocol.io/specification/2025-11-25/server/tools)。请求版本为 `2025-11-25`，也接受协商到 `2025-06-18`、`2025-03-26`。支持 POST 返回 JSON 或 SSE，有会话 ID 时尝试通过 DELETE 结束会话。

- 每次发现最多 10 页、100 个工具，单次响应读取上限 256 KiB。连接超时 3 秒，单次 HTTP 请求设置 5 秒超时，整个发现或调用最多等待 8 秒，同时受 Agent 时间预算约束。
- [参数校验](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/mcp/McpSpec.java)支持最多 24 个字段的扁平对象，允许字符串、布尔值、整数和数字，检查必填、枚举、长度和数值范围。拒绝未声明的参数。不支持数组、嵌套对象和组合模式。
- 每个 Agent 合计绑定 1 至 12 个工具，单次任务最多调用 6 次，同一工具最多 2 次。MCP 参数 JSON、返回的非空纯文本分别限制在 4096 个字符内。工具失败不会自动重发。
- 当前不支持定时发现、列表变更订阅、旧版 HTTP+SSE、stdio、本地服务包、OAuth、Resources、Prompts 和写操作。

## 升级与验证

[Flyway V28](../../apps/groundedrun-api/src/main/resources/db/migration/V28__mcp_servers.sql)新增服务、工具和授权三张表及审计触发器。复合外键约束工具和目标库属于同一空间。升级前按[发布检查](round-20.5.md#生产发布与恢复)备份，统一升级 API 和控制台。以下验收使用独立数据库和本机测试服务，未连接生产 MCP 服务。

| 验证项 | 实测结果 |
| --- | --- |
| V27 → V28 | 从 `d087a27` 建库并生成历史数据。停写后对比[业务数据快照](../../tests/tenant_snapshot.sql)，34 张业务表和 2 项汇总逐行一致。快照不含管理配置和 Agent 版本表。 |
| 后端 | Maven 132/132，含[参数边界和工具命名](../../apps/groundedrun-api/src/test/java/io/github/liqihua/groundedrun/mcp/McpSpecTest.java)。 |
| [MCP 集成](../../tests/test_mcp.py) | 本地原件 + pgvector、MinIO + Milvus 各 11/11。真实 ReactAgent 配合本机模拟模型和 HTTP 服务，覆盖认证、分页、异常响应、越权、定义变更、撤权再授权、超时及审计。 |
| 既有功能 | Agent 应用、空间模型、管理审计和权限 39/39，单租户诊断、工具、条件及续跑 23/23，MinIO + Milvus 运行中撤权 10/10。 |
| 控制台 | 变更文件 ESLint、vue-tsc、Vite 生产构建通过。[Chrome 回放](../../tests/workspace_console.cjs)使用本机 Ollama 的 Qwen3 1.7B，验证注册、发现、授权、草稿实际调用、撤权、停用和移除。杭州差旅额度为测试服务提供的示例数据。 |

### 复现测试

按[模型测试环境](round-21.md#验证与复现)准备可丢弃的多租户实例、测试管理员和 `lab` 供应商。启动 API 前额外设置以下环境变量。密钥须在 API、测试进程和模拟服务间一致。

```sh
export GROUNDEDRUN_MCP_KEY_TEST="$(openssl rand -hex 24)"
export GROUNDEDRUN_MCP_SERVERS='[
  {"id":"handbook","url":"http://127.0.0.1:18175/mcp","workspaces":["*"],"keyRef":"GROUNDEDRUN_MCP_KEY_TEST","readOnlyTools":["lookup","blocked","complex"]},
  {"id":"private","url":"http://127.0.0.1:18175/mcp","workspaces":["00000000-0000-0000-0000-000000000003"],"readOnlyTools":["lookup"]}
]'
export PYTHONPATH=tests GROUNDEDRUN_TEST_MULTI_TENANT=1 GROUNDEDRUN_TEST_MCP=1
```

API 启动后在仓库根目录运行 `python3 -B -m unittest -v test_mcp`。测试自行启动 18173 和 18175 端口的模拟服务。完成后再单独运行 `python3 -B tests/mcp_fixture.py`，按[控制台回放环境](round-20.3.md)准备本机 Ollama、浏览器和前端，保留上述测试开关执行 `node tests/workspace_console.cjs`。
