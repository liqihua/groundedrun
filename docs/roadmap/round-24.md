# 第二十四轮 · Skills 管理

技能是一份经审核的任务说明，可选配少量参考资料。比如为差旅制度巡检规定“先查文件名，再核实版本”。工具负责实际查询，技能提供执行步骤。技能不会新增工具权限，也不替代知识库原文或问答引用。

## 从提交到使用

1. 在同一个知识库准备两个账号。编辑负责提交，库所有者负责审核、启用和绑定。如果所有者提交，则需要另一名同时具备本库编辑权限的工作空间管理员审核。
2. 编辑打开「Agent 工作台 → Skills 管理」，下载示例或使用下文的 `SKILL.md`，点击「上传技能包」。核对名称、版本、标签、SHA-256 和预览。相同名称产生递增版本，原包字节完全相同的重复提交会被拒绝。
3. 审核人在同一入口查看清单和会发送给模型的完整内容。确认用途、数据范围、参考资料和所需工具，填写意见后通过或驳回。结论不能覆盖，修改后重新提交。
4. 库所有者选择已通过的版本，设置最低角色并点击「启用此版本」。默认仅所有者。要让全库成员使用，请选择「全部成员」。
5. 进入「Agent 与 Prompt 管理」，创建助手，选择「查找文档」「查看版本历史」对应的工具及 `policy-check` 技能。给助手填写适合任务的提示词，例如“根据用户要求核实当前库的制度文档和历史版本”。保存后点击「调试草稿」。
6. 输入“帮我做一次差旅制度核查”，在「执行决策」中核对命中技能与版本。再输入“列出最近上传的文档”，确认没有加载该技能。按[发布流程](round-22.md)上线。技能可用于多个助手，内置诊断助手与问答工作台保持原有行为。

## 文件格式

本轮支持 [Agent Skills 规范](https://agentskills.io/specification)中的声明式子集。示例文件可直接保存为 UTF-8 编码的 `SKILL.md`。

```markdown
---
name: policy-check
description: 核对差旅制度文档与历史版本
metadata:
  keywords: "差旅,制度核查"
  tags: "财务,制度"
---
先查找差旅制度。只对能够唯一确定的文档查询版本历史。
没有匹配结果时说明缺少哪些材料，不猜测文件名或版本。
```

也可以上传如下 ZIP，根目录可省略 `policy-check/` 这一层。保留外层目录时，目录名必须和 `name` 一致。

```text
policy-check/
├── SKILL.md
└── references/
    ├── terms.md
    └── checklist.txt
```

- 原包和解压后总量各不超过 64 KiB。只读内存解析，核对 ZIP 中央目录、本地条目、大小与 CRC。拒绝重复路径、路径穿越、符号链接、加密条目、嵌套压缩包、脚本和二进制文件。最多 7 个条目，含目录项。
- `SKILL.md` 须包含 YAML 头与非空正文。头部限 4096 字符。名称限 1 至 64 位小写英文字母或数字，可用单个连字符分隔。描述限 1 至 1024 字符。可选字段有 `license`、`compatibility` 和字符串键值对 `metadata`。拒绝 `allowed-tools` 等未支持的顶层声明。
- `metadata.keywords` 和 `metadata.tags` 是 GroundedRun 的约定。每项最多 12 个词，单词最多 48 字符，用中英文逗号分隔。标签仅用于管理页搜索。没有关键词时可直接在任务中写出技能名。
- 可放入最多 4 份 UTF-8 参考资料，文件名主体限 1 至 64 位英文字母、数字、下划线或连字符，扩展名为 `.md` 或 `.txt`。匹配时按文件名排序，追加到正文后。包含分隔标题在内，合计限 4000 字符。不会访问外部链接、执行代码或再次替换提示词变量。
- 原始字节和解析结果保存在 PostgreSQL 的同一个不可变版本中，便于原包下载与审核一致性验证。技能包不写入文档向量库，不依赖 MinIO。大文件请按知识库文档管理。

## 权限与版本

| 操作 | 授权要求 |
| --- | --- |
| 提交、查看清单、预览、下载任一历史版本 | 本库编辑或所有者。只读成员无管理与下载权限。 |
| 审核 | 本库所有者，或同时具备本库编辑权限的空间管理员。提交人不能审核自己的版本。并发审核只能形成一个结论。 |
| 启用、修改最低角色、停用、回滚 | 本库所有者。每个技能同时最多启用一个版本。旧页面提交过期修订号时返回冲突。 |
| 绑定、调试、发布、回滚 Agent | 本库所有者，仅允许绑定本库当前已启用的确切版本。 |
| 运行已发布 Agent | 调用人需满足全部绑定工具和技能的最低角色，即使本次任务未命中某个技能。角色可选 `READER`、`EDITOR`、`OWNER`。 |

**升级顺序**　上传和审核新版本都不影响在用版本。切换技能版本后，绑定旧版本的 Agent 暂时不可用。库所有者需取消失效的绑定，勾选新版本，重新调试并发布。要恢复旧配置，重新启用旧技能版本，必要时回滚 Agent。两个版本切换之间可能短暂中断服务。

服务端在每次运行中固定技能版本及其授权修订号。模型请求、工具调用和交付结果前复核权限。停用后立即重新启用也不能恢复旧任务。已经发送给模型的内容无法撤回。请把技能视为将提供给所选模型的指令，避免写入密钥、个人隐私或未经批准的外部操作。审核不能保证模型完全遵守指令，工具仍由服务端独立鉴权。

## 匹配和记录

[加载器](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/AgentSkills.java)只在自定义 Agent 的绑定清单内匹配。最多绑定 8 个技能，按 Unicode NFKC 及小写归一化，英文词检查边界，可在中文句子中直接使用关键词。技能名优先，其次按命中的关键词数量排序，同分按绑定顺序。最多读取两个匹配版本的正文并加入系统提示词，未命中时不注入。匹配不单独调用模型，正文仍会增加后续请求的输入 Token。

- 执行报告和 `GET /chat/agent/runs/{runId}` 的 `skills` 给出版本 ID、名称、版本号及 `NAME` 或 `KEYWORD`。首次发起模型调用时记录一次，不保存任务原文、触发词或技能正文。模型调用预算为零时不加载。
- 管理审计可查询 `SKILL_UPLOAD`、`SKILL_REVIEW`、`SKILL_ACTIVATE`。审核意见保留在技能版本详情中。
- 当前没有语义路由、脚本执行和独立技能效果评测。加载记录表示技能被加入模型上下文，不能单独证明任务质量提升。

## 接口与升级

[管理接口](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/access/SkillController.java)前缀为 `/chat/agent/skills`。沿用登录会话、知识库范围和写请求的 `X-GroundedRun: 1`。控制台通过 `tenantId`、`workspaceId`、`libraryId` 确认当前范围。ID 均为 UUID。

| 方法和相对路径 | 行为 |
| --- | --- |
| `GET`、`POST` | 列出版本，或用 multipart 字段 `file` 上传一个原包，返回版本 ID。 |
| `GET /{versionId}`、`GET /{versionId}/download` | 查看解析结果或下载此版本的原始字节。 |
| `POST /{versionId}/review` | 提交布尔值 `approved` 和 1 至 500 字的 `note`。 |
| `PUT /{skillId}/activation` | 提交 `revision`、`versionId`、`role`。停用时将后两个字段设为 `null`。 |

Agent 定义新增可选的 `skills` 版本 ID 数组。旧配置无需修改。[Flyway V29](../../apps/groundedrun-api/src/main/resources/db/migration/V29__library_skills.sql)新增技能、版本、审核、加载记录四张表及保护和审计触发器。按[发布检查](round-20.5.md#生产发布与恢复)备份并统一升级 API 和控制台。旧 API 无法复核技能授权，启用技能后请勿混用旧进程。

## 验证与复现

| 检查 | 结果 |
| --- | --- |
| V28 → V29 | 从 `2da48c0` 建立隔离实例并生成历史数据。停写后对比升级前后的[34 张业务表和 2 项汇总](../../tests/tenant_snapshot.sql)快照逐行相同，另对比 23 份历史 Agent 定义，数量与内容摘要一致。 |
| 后端构建 | Maven 138/138，覆盖[文件解析](../../apps/groundedrun-api/src/test/java/io/github/liqihua/groundedrun/skills/SkillPackageTest.java)和[选择顺序与数量限制](../../apps/groundedrun-api/src/test/java/io/github/liqihua/groundedrun/agent/AgentSkillsTest.java)。 |
| [技能集成](../../tests/test_skills.py) | 本地原件 + pgvector、MinIO + Milvus 各 10/10。验证原包一致性、越权、并发审核、驳回、版本回滚、模型实际收到的正文、零预算和推理中撤权。两套数据库均通过[历史不可变和激活约束检查](../../tests/skill_integrity.sql)。 |
| 既有功能 | Agent、MCP、空间模型、管理审计、租户和工作空间权限、知识源等 50/50，运行中撤权回归 10/10。 |
| 控制台 | 变更文件 ESLint、vue-tsc、Vite 生产构建通过。[Chrome 回放](../../tests/workspace_console.cjs)由编辑和库所有者分别提交与审核，核对下载字节、启用、绑定、真实模型按需加载、调用文档工具和停用。 |

使用可丢弃的多租户实例，按[第二十一轮配置](round-21.md#验证与复现)设置 `lab` 供应商、测试 API 和管理员。集成测试在 18173 端口模拟 Ollama，使用真实 ReactAgent，避免与其他占用该端口的测试同时启动。

```sh
mvn -B -f apps/groundedrun-api/pom.xml clean verify
export PYTHONPATH=tests GROUNDEDRUN_TEST_MULTI_TENANT=1 GROUNDEDRUN_TEST_SKILLS=1
python3 -B -m unittest -v test_skills
psql -X -v ON_ERROR_STOP=1 "$TEST_DATABASE_URL" -f tests/skill_integrity.sql
```

其中 `TEST_DATABASE_URL` 指向上述测试数据库。按[第二十轮控制台回放环境](round-20.3.md)配置浏览器、Vite 和本机 Ollama，保留测试开关执行 `node tests/workspace_console.cjs`。本轮浏览器使用 Qwen3 1.7B。未在生产库执行迁移。
