# 第二十二轮 · Agent 与 Prompt 管理

库所有者可以在「Agent 工作台」创建一个只读助手。每个助手绑定当前知识库、工作空间正在使用的供应商与聊天模型，以及一组内置工具。提示词和工具清单随版本保存。普通成员只能选择已发布且有权使用的版本。

## 从草稿到上线

1. 选择租户、工作空间和知识库，确认库内有一份可读文档。在「Agent 工作台 → Agent 与 Prompt 管理」点击「新建 Agent」。
2. 名称填写「文档巡检」，工具只选「查找文档」。提示词可以写成 `根据用户任务调用 listDocuments 查询{{scope}}文档。列出最近文档时 keyword 传空字符串。`。在变量 `scope` 中填写「当前知识库的」，展开预览核对替换结果。
3. 保存草稿 v1，点击「调试草稿」。输入“列出所有文档”，点击「运行草稿」。核对实际文件名、调用工具、版本和 Token。调试会使用真实数据和模型，计入工作空间用量。
4. 回到管理面板发布 v1。成员在工作台的选择框选中「文档巡检 · v1」并运行。同一知识库可以发布多个助手。
5. 修改提示词，再保存为 v2。线上仍是 v1。点击「版本对比」查看两版的模型、工具、模板原文和渲染文本。可将历史配置载入编辑区，保存为新草稿。
6. 发布 v2 后可以回滚至曾上线的 v1。回滚不改草稿，也不删除 v2。下架后成员无法继续调用，版本、发布记录与个人运行审计保留。

## 范围与权限

| 操作 | 要求 |
| --- | --- |
| 创建、保存、对比、调试、发布、回滚、下架 | 当前知识库所有者。平台或工作空间管理员也需具备该库所有者权限。 |
| 使用线上版本 | 当前知识库成员，且具备全部绑定工具所需的角色。绑定「检查知识源同步」会使该助手仅对库所有者可用。 |
| 选择模型 | 空间管理员通过[模型与用量](round-21.md)管理供应商和模型。草稿固定服务别名与模型名。空间切换模型后，旧绑定停止运行，库所有者可改绑当前模型并发布新版本。 |
| 查看历史 | 个人运行沿用用户与知识库隔离。库所有者可查配置和发布记录。租户审计记录操作人、范围、Agent ID 和版本变化，不复制提示词、变量、提问或工具参数。 |

- 用户任务单独作为用户消息发送。变量是库所有者保存的配置，调用者不能覆盖。变量名以英文字母开头，只含字母、数字或下划线，最长 32 位。最多 12 个不同变量，每个值 1 至 256 字符，模板最多 4,000 字符，展开后最多 6,000 字符。[渲染器](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/AgentDefinition.java)只做一次字面替换，不执行表达式。提示词会发给模型，请勿填入密钥。
- [自定义任务](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/DiagnosticAgent.java)走 Spring AI Alibaba ReactAgent。提示词用于指导模型选工具和参数。服务端限制可用回调，并在调用时再次校验授权。报告展示工具查询到的事实，模型自由文本不能替代工具结果。未调用工具、无结果和超预算都会单独显示。需要带原文引用的多轮回答时请使用「问答工作台」。
- 内置诊断助手继续按任务选择直接执行、规划或 ReactAgent 路径。自定义助手不继承内置条件计划或澄清续跑。检查知识源同步时请指定名称。当前没有跨任务记忆、跨库绑定、独立应用密钥或跨应用共享的提示词库。
- 发布、回滚和下架都会更换发布标识。旧页面即使仍显示同一版本号，也需要重新选择。配置变更后会在模型调用、工具执行和结果交付环节复核。下架无法撤回已发送的内容，已发出的模型请求仍可能产生费用。

## 管理与运行接口

沿用登录会话，查询参数使用当前 `tenantId`、`workspaceId` 和 `libraryId`，写操作带 `X-GroundedRun: 1`。下表路径以 `/chat/agent/apps` 为起点。[控制器](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/AgentAppsController.java)与[控制台 API](../../apps/groundedrun-console/src/service/api/agent-apps.ts)可对照阅读。

| 方法和路径 | 功能 |
| --- | --- |
| `GET /` | 返回当前成员角色可见的已发布条目，包含 `id`、`publication`、名称、版本和工具列表。实际请求路径为 `/chat/agent/apps`。 |
| `GET /manage` | 返回本库名称、当前模型绑定和草稿目录。 |
| `POST /` | 在 `/chat/agent/apps` 提交下方配置创建 v1。 |
| `GET /{appId}` | 返回当前草稿、版本目录、线上版本、发布记录和并发控制字段 `revision`。 |
| `GET /{appId}/versions/{number}` | 读取历史配置。 |
| `PUT /{appId}` | 提交当前 `revision` 及完整 `definition`，生成不可修改的新快照。过期写入返回 409。 |
| `POST /{appId}/releases` | 提交 `revision`、`action`、`version`。发布为 `PUBLISH` 和当前草稿号，回滚为 `ROLLBACK` 和曾发布的版本号，下架为 `OFFLINE` 和空值。 |

创建示例使用默认模型。实际值取自 `GET /manage` 的 `binding`。

```json
{
  "name": "文档巡检",
  "provider": "local",
  "model": "qwen3:1.7b",
  "tools": ["listDocuments"],
  "prompt": "调用 listDocuments 查询{{scope}}文档。列出最近文档时 keyword 传空字符串。",
  "variables": {"scope": "当前知识库的"}
}
```

调试与发布任务复用 `POST /chat/agent/runs` 和 `POST /chat/agent/runs/stream`。正式调用只需要任务与目录返回的两个标识。调试时用 `draftRevision` 替换 `publication`，值为当前草稿的 `revision`。两者互斥。省略整个 `app` 字段沿用内置诊断。

```json
{
  "task": "列出所有文档",
  "app": {"id": "<Agent UUID>", "publication": "<发布时间对应的 UUID>"}
}
```

可通过 `GET /chat/agent/runs/{runId}` 核对 `appId`、`appVersion`、`appDebug`、`appPublication`、模型用量和工具耗时。取消仍使用 `POST /chat/agent/runs/{runId}/cancel`。

## 升级与验证

[Flyway V27](../../apps/groundedrun-api/src/main/resources/db/migration/V27__agent_apps.sql)增加应用、配置版本和发布历史三张表，给既有运行添加可空的版本关联。已有任务保持原有含义。发布前按[升级与恢复说明](round-20.5.md#生产发布与恢复)备份，在隔离副本验证后统一升级 API 和控制台。本轮未变更生产数据库。

| 验证项 | 实测结果 |
| --- | --- |
| V26 → V27 | 从 `f96218b` 建立 pgvector 实例并生成历史数据，停写后对比 [34 张业务表与 2 项汇总](../../tests/tenant_snapshot.sql)，36 行一致。另验证数据库拒绝修改版本和删除发布历史。 |
| 后端构建 | Maven 128/128，含[变量替换、校验与长度边界](../../apps/groundedrun-api/src/test/java/io/github/liqihua/groundedrun/agent/AgentDefinitionTest.java)。 |
| [Agent 生命周期](../../tests/test_agent_apps.py) | 本地原件 + pgvector、MinIO + Milvus 各 8/8。覆盖越权、并发编辑、草稿与线上分离、不同 Prompt 实际发包、版本回滚、未绑定工具、预算和推理中下架。用本机模拟 Ollama 驱动真实 ReactAgent 和工具。 |
| 既有路径 | pgvector 上模型与预算 10/10，管理审计及租户与业务权限 21/21，兼容模式的诊断、工具、条件及续跑 23/23。MinIO + Milvus 上运行中撤权 10/10。 |
| 控制台 | ESLint、vue-tsc、Vite 生产构建通过。[Chrome 回放](../../tests/workspace_console.cjs)使用本机 Qwen3 1.7B，完成配置、变量预览、调试、两次发布、版本对比、回滚、线上执行和下架。 |

复现时使用可丢弃的数据库和独立存储。按[第二十一轮测试说明](round-21.md#验证与复现)配置 `lab` 供应商、测试账号及端口。模型管理和应用测试都使用 18173，依次运行。Chrome 使用本机 Ollama 和[第二十轮控制台回放环境](round-20.3.md)。

```sh
mvn -B -f apps/groundedrun-api/pom.xml clean verify
export PYTHONPATH=tests GROUNDEDRUN_TEST_MULTI_TENANT=1 GROUNDEDRUN_TEST_APPS=1
python3 -B -m unittest -v test_agent_apps
node tests/workspace_console.cjs
```

本轮检验权限、版本一致性、调用与计量。自定义助手的任务完成率仍取决于所选模型、工具与提示词。本轮没有重新评测跨产品问答准确率。
