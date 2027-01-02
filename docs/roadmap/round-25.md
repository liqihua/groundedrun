# 第二十五轮 · 统一执行追踪与成本管理

## 从一次运行开始排查

1. 在控制台选择知识库，点击「执行追踪」。可按问答或 Agent、状态、完整 `runId` 和「仅看告警」筛选。问答的「运行记录」和 Agent 的「执行决策」也有「查看执行追踪」入口。
2. 先看总耗时、问答首字耗时、实际发出的聊天调用次数、输入与输出 Token、向量化和估算费用。执行中的记录可刷新，尚未结束的模型请求列为待结算。
3. 在时间线中查看起点、耗时、状态与回退。展开模型行可查调用 ID、用途和当时的单价。同一检索阶段可包含多次向量化，模型行标出已记录的所属阶段。阶段可能嵌套或并行，总耗时取运行起止时间或已记录的运行时长。
4. 对于澄清后继续的任务，可跳回上一次任务。每次运行有独立的 ID 和费用。查看命中文段、回答内容、工具结果时回到原有的运行记录或 Agent 工作台。
5. 租户管理员在「租户成本」选择 UTC 月份，按工作空间和用途核对费用，查看 P95、慢请求、失败、用量缺失、预算占用和拦截。查看模型或修改预算仍在「模型与用量」，需要工作空间管理员权限。

| 环节 | 可核对的信息 |
| --- | --- |
| RAG | 上下文、经验召回、改写、检索、核验、ReactAgent、引用校验等实际执行的阶段。检索记录包含后端、命中数以及已采集的向量化、向量查询、BM25、融合与重排耗时。 |
| Agent | 路由、澄清、预算停止原因、模型规划与推理、工具顺序、纠错、结果数。自定义 Agent 包含应用 ID、版本和调试标识。手动执行工具也有运行记录。 |
| 模型 | 每次聊天或本地 Embedding 的用途、模型、状态、耗时、已知 Token 和费用。被预算或配置拦截的尝试单列。 |
| MCP | Agent 调用的服务标识、工具名、耗时和受控错误码。工具起点按结果记录时间减去实际耗时近似还原。 |
| Skills | 首次进入模型调用前记录的技能匹配与加载总耗时、名称、版本、匹配原因。未命中时标为跳过。多个技能一起计时，加载本身不额外请求模型。 |

## 计量边界

- [调用账本](../../apps/groundedrun-api/src/main/resources/db/migration/V26__workspace_models.sql)按请求保存每百万 Token 人民币单价。单次费用为 `(输入 Token × 输入单价 + 输出 Token × 输出单价) / 1,000,000`。数据库以十进制定点数计算，接口用字符串返回金额。改价只影响后续请求。
- [汇总](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/tracing/TraceMetrics.java)只累计账本。阶段记录、流式响应的累计用量、工具上下文和技能正文不重复计费。输入上下文的费用已包含在后续模型请求中。
- 拦截不计入已发出的聊天次数。调用失败、取消或中断时保留模型已上报的用量。未上报完整用量时金额为空，界面区分待核算、部分已知和确定的零费用。纯规则任务可以没有聊天调用。向量化次数、已知输入和缺失次数单列，本地向量化费用记零。
- 运行按开始月份统计，个人问答不含评测线程。账本按调用开始月份统计，含评测、经验、模型测试和文档索引。跨月运行的个人总费用可能分摊到两个月报。已归档空间保留历史账目，历史月份隐藏当前费用上限。
- 使用者配置的单价决定估算结果。当前不计第三方 MCP 独立账单、本地算力或存储费用，也没有供应商自动对账。

## 告警与配置

告警在查询时计算。调整阈值后重新查询即可按新口径查看历史记录。设置以下环境变量后重启 API。现有[工作空间预算](round-21.md)继续独立执行。

| 配置 | 默认值 | 触发条件 |
| --- | --- | --- |
| `GROUNDEDRUN_TRACE_SLOW_MS` | 10000 | 总耗时达到毫秒阈值，含仍在执行的任务。 |
| `GROUNDEDRUN_TRACE_HIGH_COST` | 0.10 | 单次运行已知费用达到人民币阈值。 |
| `GROUNDEDRUN_TRACE_FAILURE_PERCENT` | 5 | 本月失败数占已结束运行数的百分比达到阈值，取值 1 到 100。 |
| 工作空间费用限额 | 由空间管理员设置 | 当月已知费用达到该空间限额的 80%。 |

失败统计包含 `failed`、`blocked`、`no_tool`、`no_tools`。部分完成和取消单列。资料不足和需要澄清不计失败。P95 使用所有已结束运行的耗时。个人追踪还会标记阶段失败、回退、证据未通过、工具异常和历史账本缺失。告警只在站内展示，尚未接入外部监控和消息推送。

## 接口与权限

| 请求 | 范围和返回值 |
| --- | --- |
| `GET /chat/traces` | 当前知识库的个人列表。可选 `kind=RAG` 或 `AGENT`、`status`、`runId`、`alertsOnly`、`page`、`size`。从第 1 页开始，默认 20 条，上限 50 条。 |
| `GET /chat/traces/{runId}` | 同一用户、同一库的 `run`、`stages` 和 `calls`。存在明确父阶段时，`calls[].parentKey` 指向 `stages[].key`。 |
| `GET /tenants/{tenantId}/traces?month=YYYY-MM` | 当前有效租户的租户管理员可取租户总计、工作空间及调用用途汇总。省略月份时取 UTC 当月。 |

[个人接口](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/tracing/RunTraces.java)沿用 `tenantId`、`workspaceId`、`libraryId` 范围和现有成员校验。知识库所有者也不能读取其他用户的追踪。只返回运行元数据，不返回提问、提示词、技能正文、工具参数、结果文本、凭据或供应商原始异常。[租户接口](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/access/TenantTraces.java)不提供用户、运行 ID、应用或知识库明细。切换范围、退出或刷新发现权限变更时清除对应面板。

[Flyway V30](../../apps/groundedrun-api/src/main/resources/db/migration/V30__execution_traces.sql)增加可空的阶段关联、计时字段、MCP 标识、索引和运行视图。历史调用按已有账本展示。旧数据中缺少的计时、所属阶段和工具名称不猜测补写。升级前按[发布检查](round-20.5.md#生产发布与恢复)备份，升级后核对历史运行、用量和原有权限。

## 验证与复现

在隔离实例上，按[模型测试配置](round-21.md#验证与复现)设置多租户、管理员、API 和 `lab`，按[MCP 测试配置](round-23.md)登记 `handbook` 和测试密钥。确保测试实例内已准备对应的向量存储。测试会创建租户、用户、技能、Agent、文档和调用记录。

```sh
export PYTHONPATH=tests GROUNDEDRUN_TEST_MULTI_TENANT=1 GROUNDEDRUN_TEST_TRACES=1
python3 -B -m unittest -v test_traces
```

[追踪测试](../../tests/test_traces.py)自行占用回环端口 18173 和 18175，用模拟 Ollama 和 MCP 固定调用、Token 和错误响应，真实执行检索、ReactAgent 和持久化。验证低阈值时，在 API 进程设置 `GROUNDEDRUN_TRACE_SLOW_MS=1` 和 `GROUNDEDRUN_TRACE_HIGH_COST=0.000001`，在测试进程设置 `GROUNDEDRUN_TEST_TRACE_LIMITS=1`。仅在测试环境使用这些阈值。

执行额外权限回归时，分开运行 `test_runtime_access` 和 `test_release_access`。这两组测试都会在 18172 端口模拟知识源。

接口测试结束后，按[控制台回放环境](round-20.3.md)准备本机 Ollama、Chrome 和前端。另起进程运行 `python3 -B tests/mcp_fixture.py`，保留上述追踪开关并设置 `GROUNDEDRUN_TEST_MCP=1` 和 `GROUNDEDRUN_TEST_SKILLS=1`，执行 `node tests/workspace_console.cjs`。

| 验证 | 结果 |
| --- | --- |
| V29 → V30 | 停写后比较[旧业务表指纹和汇总](../../tests/tenant_snapshot.sql)共 36 项。另核对 61 条模型账本、合计 ¥0.000382 和 5 条技能加载记录，升级前后一致。 |
| 独立集成测试 | 本地原件与 pgvector、MinIO 与 Milvus 各 12/12。覆盖重复流式用量、改价、拦截、待结算、低阈值、空账期、跨空间与归档汇总、权限和脱敏。 |
| 费用样例 | 一次自定义 Agent 加载技能，发出两次模型请求并调用一次 MCP 工具。输入 110、输出 14 Token，单价分别为每百万 ¥2.5 和 ¥5，已知费用 ¥0.000345。 |
| 回归 | 后端单元测试 141/141，Agent、MCP、Skills、模型、管理审计及权限回归 60/60，运行中撤权 10/10。 |
| 单租户兼容 | 按[pgvector 建表脚本](../../infra/pgvector-tables.sql)补齐新建测试库的向量表后，Agent 流式执行、经验库和评测 12/12。另核对 23 次个人运行的已知金额与逐次调用合计，一致。 |
| 控制台 | ESLint 检查改动文件，Vue 类型检查和生产构建通过。[Chrome 回放](../../tests/workspace_console.cjs)使用本机 `qwen3:1.7b` 和模拟 MCP，验证问答、Agent、MCP、技能、按 ID 查询、切换月份、降权和跨标签退出。 |
