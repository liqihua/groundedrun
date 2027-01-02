# 第二十一轮 · 工作空间模型与用量管理

在控制台顶部选择租户和工作空间，打开「模型与用量」。空间管理员可以选择聊天模型，设置单价和月度预算，保存后测试连接。切换到「用量与费用」可按月查看统计、模型与用途分组、最近 50 条请求。无需先创建知识库。

## 供应商与权限

- 部署端保管地址、密钥引用、模型清单和允许使用的工作空间。默认供应商 `local` 使用 [Ollama 部署配置](../../apps/groundedrun-api/src/main/resources/application.yaml)，已有空间无需新增环境变量。
- 只有当前有效的 `WORKSPACE_ADMIN` 可以读取和修改该空间的模型配置、测试连接、查看用量。平台管理员、租户管理员和库所有者均需另有该空间的管理权限。切换范围会关闭面板，降权后刷新会清除数据。
- 已获得知识库授权的成员仍按原有权限使用问答等功能，调用计入所属空间。管理员查看的用量明细不包含账号、问题、答案、工具输入、原文和个人运行链接。租户审计可按「设置模型与预算」查变更。
- 每个空间同时选用一个聊天模型。选用外部服务前请确认问题、会话上下文、证据原文、经验和工具结果可以发送到该服务。停用聊天模型不影响文档索引、手动检索和无需模型的工具直查。

### 可选的服务端配置

在 API 启动环境设置 `GROUNDEDRUN_MODEL_PROVIDERS`。下面使用示例地址和空间 ID，部署时替换为受信任的服务与实际授权范围。通过密钥管理系统向 API 进程注入 `GROUNDEDRUN_MODEL_KEY_TEAM`，配置清单只填写环境变量名。

```sh
export GROUNDEDRUN_MODEL_PROVIDERS='[
  {
    "id": "team",
    "protocol": "OPENAI",
    "url": "https://models.example.org/v1",
    "keyRef": "GROUNDEDRUN_MODEL_KEY_TEAM",
    "models": ["team-chat"],
    "workspaces": ["11111111-1111-4111-8111-111111111111"]
  }
]'
```

[供应商目录](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/models/ProviderCatalog.java)支持 `OLLAMA` 服务根地址与 `OPENAI` 兼容的 Chat Completions 基础路径。新增地址要求 HTTPS，本机回环可用 HTTP。OpenAI 兼容服务必须指定 `keyRef`，Ollama 可选。密钥变量名使用 `GROUNDEDRUN_MODEL_KEY_` 前缀，后接大写字母、数字或下划线。不要将密钥写入 URL、仓库或前端变量。

`workspaces` 填写小写 UUID 数组，`["*"]` 会开放给所有现有及未来空间。供应商 ID 不能重复或占用 `local`。各副本使用相同配置，变更后重启。撤销授权或缺少密钥时拒绝调用，避免悄悄改用其他供应商。更换地址时建议登记新的 ID，便于区分历史记录。

测试连接会向**已保存**的模型发送固定短消息，检查非空回复，计入用量。投入使用前还应验证工具调用、流式返回、结构化输出和 Token 回报。不同兼容服务对这些功能的支持可能不同。

## 计量与预算

[模型调用入口](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/models/ModelRun.java)为每次任务保留模型、价格和配置版本，跨线程显式传递。问答的意图分析、改写、证据核验和生成，诊断 Agent 的规划和执行，经验提取、评测和连接测试都使用这份配置。每个阶段按实际发起的 Spring AI 模型调用记一次。一次问答可能有多次调用。工具直查无聊天调用，流式响应的累计用量只结算一次。

[用量与预算检查](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/models/ModelUsage.java)以请求开始时间所属的 UTC 自然月为准。同空间内换模型、改价或调高上限不会清空历史。空上限代表不限，0 代表禁止调用。

| 项目 | 执行方式 |
| --- | --- |
| 调用次数 | 在事务内复核权限和配置版本、锁定空间配置并登记在途调用，然后释放锁再请求模型。失败、取消、中断和测试均计次数，被拦截的请求单独记录。 |
| Token 与费用 | 以已结算量检查下一次请求。启用任一上限后，空间内有在途聊天调用时拦截并发请求，请稍后重试。**最后一次响应可能超过剩余额度**，无法保证账单严格封顶。 |
| 用量缺失 | 输入或输出未取得有效计数时，费用留空，合计只展示已知部分。超过 15 分钟未结算的请求标为中断。设置 Token 或费用上限的空间有缺失记录时，暂停后续调用，直到下月或管理员核对后解除这两类上限。 |
| 费用 | 人民币估算值等于（输入 Token × 输入单价 + 输出 Token × 输出单价）÷ 1,000,000。单价最多 6 位小数，按调用时的单价保留 12 位小数费用。切换供应商或模型会把表单单价归零，请重新填写。 |
| 本地向量化 | 单列本地 ONNX 索引、查询、经验和意图匹配的实际推理及输入 Token，按零费用记录，不占聊天预算。缓存复用和共享示例初始化不计。随所属数据库事务回滚的向量化记录不会留存。 |

例如两次请求均为 10 个输入、4 个输出 Token，第一次单价为 2.5 和 5，第二次调到 1 和 3，累计费用为 0.000045 + 0.000022 = 0.000067 元。价格由管理员维护，暂不计算供应商缓存折扣、阶梯费率、余额或正式账单。应用路由、故障转移、租户级总预算与预警留待后续迭代。

## 接口与升级

[管理接口](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/access/ModelController.java)路径为 `/tenants/{tenantId}/workspaces/{workspaceId}/models`，沿用登录会话和写请求头 `X-GroundedRun: 1`。

| 操作 | 说明 |
| --- | --- |
| `GET` | 返回当前 `policy` 与已授权的 `providers`，包含协议、模型列表、是否需要密钥和就绪状态。 |
| `PUT` | 提交修改后的完整 `policy`，包含原 `revision`。版本过期返回 409。保存成功轮换版本并记录管理审计。 |
| `POST /test` | 请求体为 `{"revision":"当前配置的 UUID"}`。成功返回 204，预算拦截返回 429，供应商调用失败返回 502。 |
| `GET /usage?month=2027-01` | 按 `YYYY-MM` 查月报，省略时取 UTC 当前月。返回 `totals`、`groups` 和 `recent`。 |

[Flyway V26](../../apps/groundedrun-api/src/main/resources/db/migration/V26__workspace_models.sql)为已有和新建空间生成独立配置。首次保存前跟随部署的默认模型，首次保存后固定模型名。初始价格为零，未设限。只计升级后的新调用，不根据历史回答反推费用。

升级时先停写、排空旧任务并按[上一轮发布检查](round-20.5.md#生产发布与恢复)备份，统一切换所有 API 和后台进程。旧进程不会执行新预算检查。核对每个空间恰有一份配置，再测试连接和引用。变更配置不会撤回已发送给供应商的内容。在途调用按旧价格结算，旧任务下一次请求会被拦截，评测发现版本变化后需重新发起。

## 验证与复现

只在可丢弃实例执行。测试会注册用户、创建租户和文档。按[本地启动](../../README.md#本地启动)准备数据库和模型。以下清单用于本机模拟服务，API 与测试进程需共享这组环境变量。端口 18173 由测试脚本监听，请勿填真实密钥。

```sh
export GROUNDEDRUN_MULTI_TENANT=true
export GROUNDEDRUN_MODEL_KEY_TEST="$(openssl rand -hex 24)"
export GROUNDEDRUN_MODEL_PROVIDERS='[
  {"id":"lab","protocol":"OLLAMA","url":"http://127.0.0.1:18173","models":["demo","second","fail","missing","delay"],"workspaces":["*"]},
  {"id":"cloud","protocol":"OPENAI","url":"http://127.0.0.1:18173/v1","models":["demo-gpt"],"keyRef":"GROUNDEDRUN_MODEL_KEY_TEST","workspaces":["*"]},
  {"id":"private","protocol":"OLLAMA","url":"http://127.0.0.1:18173","models":["secret-model"],"workspaces":["00000000-0000-0000-0000-000000000003"]}
]'
# 启动隔离 API 后，从仓库根目录运行。测试地址按实际端口调整。
export GROUNDEDRUN_TEST_API=http://127.0.0.1:8080
export GROUNDEDRUN_TEST_ADMIN_PASSWORD="$GROUNDEDRUN_ADMIN_PASSWORD"
export GROUNDEDRUN_TEST_MULTI_TENANT=1 GROUNDEDRUN_TEST_MODELS=1 PYTHONPATH=tests
python3 -B -m unittest -v test_workspace_models
```

| 验证项 | 本轮结果 |
| --- | --- |
| [模型管理](../../tests/test_workspace_models.py) | 本地原件 + pgvector 与 MinIO + Milvus 各 10/10。验证授权与审计、同租户空间隔离、并发限额、计价快照、缺失回报、运行中切换、两种协议的流式问答和版本引用。使用本机模拟供应商，未调用付费服务。 |
| [权限回归](round-20.5.md#双后端与恢复) | pgvector 下租户、空间、审计和业务权限 21/21，[运行中撤权](round-20.4.md#复现方法) 10/10。 |
| 本地 Ollama | 兼容模式运行 `test_agent_stream`、`test_experience`、`test_evaluation`，12/12。数据库核对到诊断、问答、经验和评测的输入及输出 Token。 |
| V25 → V26 | 在 `4ec0b13` 启动的兼容模式生成双版本原件、历史引用、来源和评测。用 [SQL 指纹](../../tests/tenant_snapshot.sql)核对 34 张业务表及 2 项汇总，逐行一致。[历史链接复查](../../tests/check_tenant_upgrade.py)的 7 项一致。原有 1 个空间自动生成 1 份配置，初始用量 0 条。 |
| 构建与控制台 | Maven 验证 125/125，变更文件 ESLint、vue-tsc 与 Vite 生产构建通过。[Chrome 回放](../../tests/workspace_console.cjs)覆盖配置保存、真实本机 Ollama 测试、第二次调用拦截、月报、租户审计及空间管理员降权后清空用量面板。 |
