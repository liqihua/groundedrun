# GroundedRun

GroundedRun 是一个用 Java 构建的开源知识库项目。「问答工作台」回答业务问题，并把结论关联到原文。「Agent 工作台」可排查文档、检索和同步问题，也能用自定义提示词与只读工具创建和发布知识库助手。

[已实现的功能](#已实现的功能) · [能力清单](#能力清单) · [后续迭代路线](#后续迭代路线) · [本地启动](#本地启动)

## 已实现的功能

| 模块 | 能做什么 |
| --- | --- |
| 租户与工作空间 | [迁移旧库](docs/roadmap/round-20-validation.md)、管理租户和成员，创建、改名、归档和恢复工作空间。[按标签页切换范围](docs/roadmap/round-20.3.md)。撤权、归档或停用后，阻止旧任务继续交付内容或发布结果。 |
| 管理审计 | 平台管理员查平台操作，租户管理员查本租户的成员调权、空间和知识库变更、工具开关、模型配置与 Agent 版本变更。按范围、操作人、动作、时间或结果筛选，用请求 ID 关联级联撤权及所有权移交。 |
| 模型与用量 | 空间管理员在[授权的供应商与模型](docs/roadmap/round-21.md)中选择、测试连接，按月查看输入与输出 Token、估算费用和拦截记录，设置调用次数、Token 和费用上限。 |
| 知识库与成员 | 创建多个知识库，按只读、编辑、所有者分配权限。访问原件、历史引用和运行记录时复核权限，会话与运行记录按用户隔离。 |
| 文档管理 | 上传 PDF、Word、Excel、Markdown 和 TXT，保存版本原件、解析正文和片段。支持更新版本、重试解析和索引、下架文档。新版本索引成功后才替换可检索版本。 |
| 在线知识源 | 接入 GitHub 和语雀，测试连接、手动或定时同步、跳过重复修订、查看同步记录和重试失败任务。 |
| 检索与定位 | 管理知识库术语，查看多路召回、合并排名、重排与核验结果。按版本定位 PDF 页、Word 标题与段落、Excel 工作表与单元格范围或文本原文。 |
| 问答工作台 | 多轮追问、查询改写、补充检索、证据核验、流式回答。点击引用回到对应版本的原文，资料不足时提示用户。 |
| 执行追踪与成本 | 在[执行追踪](docs/roadmap/round-25.md)查看个人问答和 Agent 的阶段耗时、模型调用、Token、费用、MCP 工具、技能加载和异常。租户管理员按月查看各工作空间和调用用途的费用与告警。 |
| 运行记录与质量管理 | 按 `runId` 追踪检索词、命中、工具调用和最终引用。从反馈和原文纠错创建评测样例，批量导入、对比策略、查看质量看板。 |
| 评测中心 | [按题核对证据和费用](docs/roadmap/round-26.md)，逐条复核答案与引用，运行多步骤 Agent 任务，对比当前策略和历史基线，下载质量与成本回归报告。 |
| 记忆管理 | 在问答和仅绑定内置工具的已发布 Agent 中[管理自己的记忆](docs/roadmap/round-27.md)。保存事实与偏好、生成会话摘要、预览召回，设置过期时间或随时停用、删除。 |
| 个人经验库 | 从运行和评测结果提取候选做法，人工审核、管理版本、语义召回，按需辅助问答。支持同题对比开关前后的质量和 Token 用量。 |
| Agent 与 Prompt 管理 | 库所有者[创建只读 Agent](docs/roadmap/round-22.md)，绑定当前库、空间模型与工具，预览提示词变量、调试草稿、对比版本、发布、回滚或下架。成员可在工作台选择有权运行的线上版本。 |
| Skills 管理 | 在 Agent 工作台[上传和审核声明式技能](docs/roadmap/round-24.md)。按知识库管理原包、标签、版本和最低角色。Agent 只加载当前任务命中的已绑定版本，运行记录可查加载原因。 |
| MCP 服务与工具 | 空间管理员[注册可信服务](docs/roadmap/round-23.md)，自动发现工具，按知识库和最低角色授权。库所有者将只读工具绑定到 Agent，成员能看到外部工具名称、调用耗时和返回文本。 |
| Agent 工作台 | 通过五个只读工具排查文档、版本、解析与索引状态、实际检索命中及知识源同步。支持多步计划、双文档对比、条件查询、澄清后继续执行、停止任务、设置模型调用预算和查看决策依据。 |

诊断 Agent 只读取当前用户可见的数据。重试解析、修改文档或启动同步需要有权限的用户在对应管理页面执行。

## 能力清单

[后续迭代路线](#后续迭代路线) · [第二十七轮记忆管理与验收](docs/roadmap/round-27.md) · [第二十六轮评测中心与验收](docs/roadmap/round-26.md) · [第二十五轮追踪与成本验收](docs/roadmap/round-25.md) · [第二十四轮 Skills 使用与验收](docs/roadmap/round-24.md) · [第二十三轮 MCP 接入与验收](docs/roadmap/round-23.md) · [第二十二轮使用与验收](docs/roadmap/round-22.md) · [第二十一轮配置与验收](docs/roadmap/round-21.md) · [第二十轮设计与验收](docs/roadmap/round-20.md) · [最近一次跨产品评测](benchmarks/enterprise/ROUND-19.5.md)

**第二十七轮「记忆管理」已完成。** 在「问答工作台」或「Agent 工作台 → 已发布的应用」打开「记忆管理」。先保存个人事实、预览召回，再按需开启「使用个人记忆」。只有当前用户能管理自己的记忆，应用之间互不共享。下一轮计划建设沙箱与 CLI。

第二十轮已验证[迁移与租户 API](docs/roadmap/round-20-validation.md)、[工作空间切换](docs/roadmap/round-20.3.md)、[运行中撤权](docs/roadmap/round-20.4.md)和[管理审计与升级恢复](docs/roadmap/round-20.5.md)。默认保留单租户兼容模式。生产开放新租户前，请在目标环境完成[发布检查](docs/roadmap/round-20.5.md#生产发布与恢复)。

| 状态 | 判断依据 |
| --- | --- |
| ✅ 已实现 | 在列明的范围内可使用，有可核对的入口和验证记录。效果指标见对应评测。 |
| 🟡 部分实现 | 已有可用的一部分，表中注明仍缺什么。 |
| ❌ 尚未实现 | 尚无可用实现，包含已经排期或只有设计的功能。 |
| 🧪 已实现评测脚本，尚未完整产品化到管理后台 | 可以离线运行或复算，仍需脚本或独立复核。 |

**如何维护**　以这份清单为准。每次交付一个子阶段，在同一次变更中更新对应行的状态、范围和验证链接。只完成一部分就写清剩余项，必要时拆行。能力回退或下线也同步调整。整轮结束时再更新进度、概览和路线，保留历史评测结果。

<details open>
<summary><strong>1. 账号、租户与工作空间</strong></summary>

| 能力 | 状态 | 当前范围或下一步 |
| --- | --- | --- |
| 本地账号与会话 | ✅ | [注册、登录、退出](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/access/SessionController.java)，使用 BCrypt 保存密码哈希。 |
| 多知识库与成员授权 | ✅ | [只读、编辑、所有者](#知识库成员与文档下架)三种角色，支持添加、调权和撤权。 |
| 个人资源隔离 | ✅ | 会话、运行、反馈、评测集和经验按知识库及本人过滤。[权限测试](tests/test_library_access.py) |
| 自定义权限体系 | 🟡 | 已有固定角色及接口校验，缺自定义角色、组织部门、菜单与按钮授权。 |
| 租户归属与旧数据迁移 | ✅ | 20.1 [V22 迁移](apps/groundedrun-api/src/main/resources/db/migration/V22__tenant_workspaces.sql)保留原库、授权、版本、向量与历史引用。[对账和失败恢复](docs/roadmap/round-20-validation.md#迁移与恢复演练) |
| 租户管理与成员身份 | ✅ | 20.2 [管理 API](docs/roadmap/round-20-validation.md#调用顺序)支持创建、停启、委派、成员调权和移除，保护最后一名管理员与库所有者。[权限测试](tests/test_tenant_access.py) |
| 工作空间管理与切换 | ✅ | 20.3 [空间管理和三级切换](docs/roadmap/round-20.3.md)支持逐级授权、归档恢复、按标签页选库和旧链接鉴权。[接口测试](tests/test_workspace_access.py) · [浏览器回放](tests/workspace_console.cjs) |
| 租户全链路隔离 | ✅ | 20.4 [执行期间与提交前复核](docs/roadmap/round-20.4.md)覆盖问答、Agent、解析、向量发布、同步、经验和评测。旧任务不能借重新授权恢复。[中断测试](tests/test_runtime_access.py) · [重启回放](tests/check_runtime_restart.py) |
| 租户审计与上线验收 | ✅ | 20.5 [后台审计查询、权限矩阵和性能对照](docs/roadmap/round-20.5.md)。完成旧版升级、pgvector 与 Milvus 隔离恢复演练。[审计回归](tests/test_management_audit.py) · [恢复核验](tests/check_release_restore.py) |
| 企业身份与第三方接入 | ❌ | SSO、OIDC、LDAP、服务账号、平台 API Key。 |
| 独立数据库与存储 | ❌ | 第二十轮使用共享基础设施做逻辑隔离，独立部署或独立存储另行评估。 |

</details>

<details>
<summary><strong>2. 知识库、文件与在线同步</strong></summary>

| 能力 | 状态 | 当前范围或下一步 |
| --- | --- | --- |
| 文档生命周期 | ✅ | [知识库页面](apps/groundedrun-console/src/views/knowledge/index.vue)支持上传、去重、更新、下架、版本历史、原件下载和失败重试。 |
| 版本发布 | ✅ | 新版本索引就绪后切换检索版本。下架保留历史，读取引用仍校验权限。 |
| 文件存储与迁移 | ✅ | 本地存储、MinIO、来源标识、存储键、原件与解析结果分离。[迁移工具](tools/migrate-originals.py) |
| 解析、切分与定位 | ✅ | MD、TXT、PDF 文本层、DOC/DOCX、XLS/XLSX。可定位到页、标题、段落、工作表和单元格范围。[定位测试](tests/test_document_locations.py) |
| 更多文件类型 | ❌ | 内置 OCR、图片、多模态表格、PPT、音视频。 |
| GitHub 与语雀 | ✅ | [在线知识源同步](#在线知识源同步)支持连接测试、手动和定时拉取、增量去重、改名识别和来源移除处理。 |
| 同步运维 | ✅ | [同步记录、重试、并发限制与中断恢复](tests/test_source_sync.py)，解析和向量索引进度单独查看。 |
| 更多连接器 | ❌ | Confluence、飞书、钉钉、企业微信、Notion、GitLab、通用网页。 |

</details>

<details>
<summary><strong>3. 向量索引、检索与 RAG 问答</strong></summary>

| 能力 | 状态 | 当前范围或下一步 |
| --- | --- | --- |
| Embedding 与向量后端 | ✅ | 本地向量化，pgvector 或 Milvus，按部署配置切换，支持索引迁移、状态查询和重试。[索引实现](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/retrieval/IndexCatalog.java) |
| 混合检索 | ✅ | 向量检索、Lucene BM25、RRF、可选本地重排序、编号匹配。[回归测试](tests/test_hybrid_search.py) |
| 查询理解与多路召回 | ✅ | 库内术语、同义词和关联词、意图与约束提取、改写、多查询、自适应候选窗口。[多路召回](tests/test_multi_recall.py) |
| 检索解释 | ✅ | 各路查询、得分与排名、重排、候选筛选、送审和采纳去向。[运行详情](apps/groundedrun-console/src/components/quality/recall-trace.vue) |
| 多轮流式问答 | ✅ | [问答工作台](apps/groundedrun-console/src/views/chat/index.vue)支持历史会话、追问、SSE 进度和回答、引用回看、资料不足提示。 |
| 证据核验与补查 | ✅ | 支持同版本跨片段和章节组合、目标值与数值检查、有限补查。[19.5 评测](benchmarks/enterprise/ROUND-19.5.md)仍有部分作答和误拒答。 |
| 图谱与多模态检索 | ❌ | 知识图谱、GraphRAG、图文联合召回。 |

</details>

<details>
<summary><strong>4. Agent 执行、应用与工作流</strong></summary>

| 能力 | 状态 | 当前范围或下一步 |
| --- | --- | --- |
| 诊断 Agent | ✅ | [Agent 工作台](apps/groundedrun-console/src/views/agent/index.vue)按任务选择服务端直接执行、模型规划后执行或 ReactAgent 动态执行。 |
| 多步计划与条件 | ✅ | 参数提取、工具路由、步骤依赖、复合条件、跨文档对比、结果核验、有限纠错。[条件测试](tests/test_agent_conditions.py) |
| 人机交互 | ✅ | 展示进度、消歧、澄清后续执行、停止任务、超时和部分结果。[续执行测试](tests/test_agent_resume.py) |
| 可配置 Agent | ✅ | [创建、调试与版本管理](apps/groundedrun-console/src/components/agent/agent-studio.vue)。单个 Agent 绑定一个知识库、当前空间聊天模型与一组只读工具，调用时复核授权。[隔离与执行测试](tests/test_agent_apps.py) |
| Agent 记忆绑定 | ✅ | 绑定到用户和应用的本次发布。支持仅使用内置工具的已发布应用。草稿、内置诊断、评测和绑定 MCP 的应用禁用个人记忆。[隔离测试](tests/test_memory.py) |
| 应用发布 | 🟡 | 已支持库内发布、版本回滚、下架和登录态调用。缺应用复制、导入导出、独立对外入口及访问凭据。 |
| 工作流编排 | 🟡 | 已有诊断任务计划、分支与依赖。缺用户可保存和发布的可视化工作流。 |
| 多智能体协作 | ❌ | 任务委派、主管智能体、跨智能体状态和共享记忆。 |

</details>

<details>
<summary><strong>5. Tools、MCP、Skills、CLI 与执行环境</strong></summary>

| 能力 | 状态 | 当前范围或下一步 |
| --- | --- | --- |
| 内置工具 | ✅ | [五个只读工具](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/AgentTool.java)查询文档、状态、版本、正文命中和来源同步，按库启停、鉴权、限次、超时和审计。 |
| 动态工具管理 | 🟡 | 可[管理内置工具](tests/test_agent_tools.py)和动态接入 MCP 只读工具。新增内置工具仍需改 Java 代码。 |
| MCP 服务管理 | ✅ | [空间管理面板](apps/groundedrun-console/src/layouts/modules/global-content/mcp-servers.vue)支持注册、测试连接、启停和移除。支持 Streamable HTTP 和服务端 Bearer 密钥引用。 |
| MCP 工具发现与授权 | ✅ | 注册时分页发现，手动刷新，按知识库与最低角色授权。调用前复核远端定义。定义变化后需重新授权和绑定。[权限测试](tests/test_mcp.py) |
| MCP 工具调用 | ✅ | 自定义 ReactAgent 可调用已绑定的只读工具。校验参数、限制调用次数和超时，展示纯文本，按运行记录状态与耗时。[使用范围](docs/roadmap/round-23.md) |
| MCP 运维与分发 | ❌ | 定时健康检查、配置导入导出、服务包上传下载。 |
| MCP 其他能力 | ❌ | Resources、Prompts、stdio、旧版 HTTP+SSE、OAuth 和写操作。 |
| Skills 资源管理 | ✅ | [上传与下载原包](apps/groundedrun-console/src/components/agent/skill-manager.vue)、解析 SKILL.md 和 ZIP、参考资料预览、标签搜索、版本历史与摘要校验。 |
| Skills 审核与授权 | ✅ | [提交与审核分离](tests/test_skills.py)，按库启用、停用、回滚并设置最低角色，记录管理审计。 |
| Skills 按需加载 | ✅ | [按技能名或关键词匹配](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/AgentSkills.java)，自定义 Agent 固定绑定版本，单次最多加载两个。运行详情保留名称、版本与命中原因。 |
| Skills 效果评测 | ❌ | 尚未提供同题开启与关闭技能的质量和成本对比。 |
| Skills 脚本执行 | ❌ | 本轮仅支持声明式文本，不运行脚本。沙箱与 CLI 规划在第二十八轮。 |
| CLI 工具管理 | ❌ | 包上传下载、版本、依赖、命令与参数声明、执行授权和日志。 |
| 隔离执行与插件分发 | ❌ | 代码沙箱、资源限制、可执行包分发与市场。现有运维脚本不提供这些能力。 |
| GroundedRun 命令行客户端 | ❌ | 从终端登录、管理平台资源和调用已发布应用。 |

</details>

<details>
<summary><strong>6. 会话记忆与个人经验</strong></summary>

| 能力 | 状态 | 当前范围或下一步 |
| --- | --- | --- |
| 会话上下文 | ✅ | 保存历史，利用最近四轮可用上下文补全指代、切换对象和话题。[追问测试](tests/test_followup.py) |
| 长期事实记忆 | ✅ | [记忆管理](apps/groundedrun-console/src/components/memory/memory-manager.vue)支持用户主动保存、编辑、停用和删除个人事实与偏好。问答可跨会话使用，Agent 只在同一次发布内跨任务使用。 |
| 会话摘要 | ✅ | 手动生成、更新和删除。去重摘取本会话仍可访问的历史提问，只在原会话召回。来源下架或不可读时屏蔽相关摘要。 |
| 记忆召回 | ✅ | 按当前会话、标题命中和本地语义相似度选取最多 3 条，可预览原因。默认关闭，开启后仅向当前模型提供背景，问答引用仍来自原文。 |
| 记忆隔离与过期 | ✅ | 隔离租户、工作空间、知识库、用户和应用发布。到期立即排除、定时清理。移除成员或替换应用发布时清除对应记忆。[范围及保留规则](docs/roadmap/round-27.md) |
| 自动压缩与用户画像 | ❌ | 尚未自动滚动压缩长会话，也不从聊天内容推断个人画像。 |
| 经验提取与审核 | ✅ | [经验管理](apps/groundedrun-console/src/views/quality/experience/index.vue)支持从好评、纠错、补查成功和评测差异中手动或用模型提取，审核后启用。 |
| 经验版本与召回 | ✅ | 编辑、停用、恢复、索引重试、语义预览和辅助改写。答案事实仍需本轮原文支持。[召回测试](tests/test_experience_recall.py) |
| 经验效果对比 | ✅ | 同题对照经验开关，比较质量、引用、耗时和 Token。[对照测试](tests/test_experience_comparison.py) |

</details>

<details>
<summary><strong>7. 模型、Prompt、Token 与成本</strong></summary>

| 能力 | 状态 | 当前范围或下一步 |
| --- | --- | --- |
| 工作空间模型配置 | ✅ | [供应商与授权](docs/roadmap/round-21.md)由部署端登记，空间管理员可选 Ollama 或 OpenAI 兼容聊天模型，启停、测试和切换。变更写入租户审计，密钥留在服务端。 |
| 模型路由 | ❌ | 按应用选择模型、故障转移、限流与负载均衡。 |
| 自定义 Agent 的 Prompt 管理 | ✅ | [变量校验与渲染](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/AgentDefinition.java)、预览、版本对比、载入历史配置、发布与回滚。 |
| 通用 Prompt 库 | ❌ | 自定义提示词跟随 Agent 版本保存。跨应用共享模板和内置问答提示词在线编辑尚未实现。 |
| 聊天 Token 计量 | ✅ | [问答阶段](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/chat/RunTrace.java)与[诊断任务](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/AgentAudit.java)记录模型上报的输入、输出、规划用量和调用次数，缺失用量不补算。 |
| 单次诊断预算 | ✅ | [调用和 Token 限制](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/RunBudget.java)、超时与停止原因。Token 在调用完成后校验，单次响应可能越限。 |
| 工作空间用量与预算 | ✅ | [按月统计与拦截](tests/test_workspace_models.py)。汇总问答、诊断、经验提取、评测和测试连接。调用次数在请求前检查，Token 与费用按已结算量拦截下一次，单次可能超出余额。本地 Embedding 单独计量。 |
| 租户成本月报 | ✅ | [按工作空间和用途汇总](apps/groundedrun-console/src/components/tracing/tenant-costs.vue)聊天与向量化用量、已知费用、异常和拦截。归档空间保留历史账目。 |
| 跨空间用量管理 | 🟡 | 已有租户汇总、工作空间预算和站内预警。按应用汇总、租户与应用分级配额仍待实现。 |
| 金额与账单 | 🟡 | [按调用时的单价估算人民币费用](apps/groundedrun-api/src/main/resources/db/migration/V26__workspace_models.sql)，保留明细。缺供应商对账、余额与正式账单。 |

</details>

<details>
<summary><strong>8. 执行追踪、监控与告警</strong></summary>

| 能力 | 状态 | 当前范围或下一步 |
| --- | --- | --- |
| RAG 运行追踪 | ✅ | [运行详情](apps/groundedrun-console/src/components/quality/run-drawer.vue)按 `runId` 查看总耗时、首字耗时、各阶段时间线、Token、检索、核验、引用及回退。 |
| Agent 执行审计 | ✅ | [最近任务](apps/groundedrun-console/src/components/agent/agent-history.vue)记录执行路径、规划耗时、工具顺序与耗时、跳步原因、纠错、取消及预算耗尽。自定义任务另有 Agent ID、版本号与调试标记。 |
| 日常问答质量看板 | ✅ | [当前用户与当前库](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/evaluation/QualityDashboard.java)的回答、反馈、命中、失败、Token、平均与 P95 耗时、最慢十次问答。 |
| 统一执行追踪 | ✅ | [个人时间线](apps/groundedrun-console/src/components/tracing/trace-explorer.vue)串联 RAG、Agent、模型、MCP 与 Skills。按运行 ID、类型、状态和告警筛选，展开模型调用查看单价快照和费用。 |
| 站内异常提示 | ✅ | [查询时检测](tests/test_traces.py)失败、回退、拦截、缺失用量、慢请求、单次高费用、月失败率和费用预算占用。 |
| 运行监控 | 🟡 | 支持健康检查、逐次模型调用明细和租户月度 P95 耗时。缺全平台实时吞吐、并发、模型可用性和跨服务追踪。 |
| 外部监控与通知 | ❌ | OpenTelemetry、Prometheus、Grafana、Langfuse 和站外告警推送。 |

</details>

<details>
<summary><strong>9. 反馈、评测与正确性</strong></summary>

| 能力 | 状态 | 当前范围或下一步 |
| --- | --- | --- |
| 用户反馈与纠错 | ✅ | [反馈管理](apps/groundedrun-console/src/views/quality/feedback/index.vue)支持评价、原因、建议答案、原文纠错、撤回和转评测样例。 |
| 评测集 | ✅ | [样例与版本](apps/groundedrun-console/src/views/quality/datasets/index.vue)、CSV 和 JSON 导入、上文、预期短语、目标片段和拒答标注。 |
| 批量评测与策略对比 | ✅ | [任务后台](apps/groundedrun-console/src/views/quality/jobs/index.vue)支持排队、取消、逐题追踪，对比混合检索、改写、重排及组合。 |
| 后台自动评分 | ✅ | [评分代码](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/evaluation/Scoring.java)计算通过率、Recall@5、MRR@5、引用精度、拒答正确率、平均和 P95 耗时。 |
| 检索深度与排序 | ✅ | [评测中心](apps/groundedrun-console/src/components/quality/evaluation-center.vue)展示候选 Recall@5、@10、@20、NDCG@10 和目标片段最佳排名。 |
| 证据完整率 | ✅ | [逐题记录](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/evaluation/EvidenceScore.java)标注片段是否全部送审、采纳和最终引用，区分检索遗漏、核验缺失和引用缺失。 |
| 回答正确率与引用准确率 | ✅ | [逐题复核](apps/groundedrun-console/src/components/quality/assessment-review.vue)按事实与完整性判断回答，对照原文逐条复核引用。显示待审数、误拒答、资料不足时的错误作答和复核版本。 |
| 多步骤 Agent 完成率 | ✅ | [内置诊断 Agent](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/AgentBenchmark.java)批量对比自动和零聊天调用预算模式，核对真实工具序列、状态和摘要关键词。 |
| 质量与成本回归 | ✅ | [同题配对检查](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/evaluation/Regression.java)比较质量、聊天调用次数、Token 和按调用时单价计算的费用。可调阈值并下载 JSON 报告。 |
| 跨产品留出评测 | 🧪 | [多步骤与条件任务](tests/evaluate_agent_transfer.py)及[跨产品配对复核](benchmarks/enterprise/supplement/README.md)可离线复现。跨产品基准采集、留出集管理和多组等价证据仍待接入后台。 |
| 统一评测发布检查 | 🟡 | 后台可对相同样例和知识库版本给出通过、未通过或暂不能判定。尚未自动拦截 Agent 发布或接入 CI。 |

</details>

## 后续迭代路线

下表为建议顺序。每轮优先交付可验证的使用场景，后续轮次可以根据实际需求调整。

| 轮次 | 主题 | 预期交付 |
| --- | --- | --- |
| 20（已完成） | [多租户与工作空间](docs/roadmap/round-20.md) | 迁移归属、租户和成员、空间管理、全链路隔离、[管理审计与发布验收](docs/roadmap/round-20.5.md)。 |
| 21（已完成） | [模型与用量管理](docs/roadmap/round-21.md) | 工作空间模型、供应商授权与密钥引用、连接测试、月度用量、单价快照与预算拦截。 |
| 22（已完成） | [Agent 与 Prompt 管理](docs/roadmap/round-22.md) | 绑定当前库、空间模型与内置工具，配置提示词变量，调试草稿、对比、发布、回滚与下架。 |
| 23（已完成） | [MCP 接入](docs/roadmap/round-23.md) | 注册外部服务，发现并授权只读工具，记录 Agent 调用、失败与耗时。 |
| 24（已完成） | [Skills 管理](docs/roadmap/round-24.md) | 技能包上传下载、解析、审核、版本管理、按库授权和 Agent 按需加载。 |
| 25（已完成） | [统一执行追踪与成本](docs/roadmap/round-25.md) | 串联问答、Agent、模型、MCP 和 Skills，提供个人时间线、租户成本月报和站内告警。 |
| 26（已完成） | [评测中心](docs/roadmap/round-26.md) | 候选召回、证据完整率、人工复核、诊断 Agent 多步骤评测、同题成本回归及报告导出。 |
| 27（已完成） | [记忆管理](docs/roadmap/round-27.md) | 个人事实、会话摘要、召回预览、发布隔离、运行中复核、过期与清理。 |
| **28** | **沙箱与 CLI** | 先限制执行环境和权限，再支持工具包、命令授权及可执行技能。 |
| 29 | 多智能体协作 | 任务委派、共享状态边界、失败恢复和跨 Agent 审计。 |
| 30 | 可视化工作流 | 编排、测试、版本化和发布包含条件、工具和人工确认的流程。 |

问答质量持续迭代。涉及检索、核验、模型或提示词的改动，沿用 [19.5 对照方法](benchmarks/enterprise/supplement/README.md)复查误拒答、错误作答、证据完整率和用量，另用运行追踪核对耗时。优先处理长手册中混淆操作步骤与结果检查的问题。

## 技术栈

| 部分 | 首版选型 | 用途 |
| --- | --- | --- |
| 问答服务 | Java、Spring Boot、Spring AI Alibaba `2.1.0.1` | `DocumentRetriever` 检索证据，`ReactAgent` 结合会话上下文调用检索工具，服务端通过 SSE 推送进度和答案。 |
| 原件与元数据 | MinIO、PostgreSQL | MinIO 保存版本原件，PostgreSQL 按版本保存解析正文、片段位置、处理状态、会话和引用。 |
| 文件解析 | Apache PDFBox、Apache POI | 提取 PDF 页、Word 正文段落和 Excel 单元格的文本与位置。 |
| 向量检索 | Milvus 或 pgvector | 对当前已发布版本检索，返回片段 ID 与余弦相似度。 |
| 混合检索 | Apache Lucene `10.6.1`、RRF | 用 BM25 匹配中文、合同编号和错误码，按两路排名合并片段。 |
| 本地重排序（可选） | ONNX Runtime、DJL Tokenizers、mMARCO MiniLM INT8 | 对问题与候选片段联合打分，保留重排前后的排名。 |
| 管理控制台 | `soybean-admin-element-plus`，Vue 3、TypeScript、Element Plus、Pinia | 提供「知识库」「知识源管理」「问答工作台」和「质量管理」菜单，复用模板的路由、权限和组件体系。 |

首版直接使用 Spring AI Alibaba 实现 RAG 和 Agent。项目在现有运行记录之上实现经验提取、人工审核和语义召回，未引入 AssistantAgent。[Spring AI Alibaba 发布说明](https://github.com/alibaba/spring-ai-alibaba/releases/tag/v2.1.0.1) · [官方 RAG 示例](https://github.com/alibaba/spring-ai-alibaba/tree/v2.1.0.1/examples/bailian-rag) · [控制台模板](https://github.com/soybeanjs/soybean-admin-element-plus)

轻量开发配置将片段向量也存入 PostgreSQL 的 pgvector 扩展，可直接用 SQL 验证相似度排序。使用 Milvus 时，PostgreSQL 继续管理文档版本、可检索状态和历史引用，Milvus 负责片段的向量写入和相似度检索。[pgvector 官方说明](https://github.com/pgvector/pgvector#readme)

## 本地启动

需要 JDK 21、Maven 3.9、Node.js 22.12+、pnpm 10.32.1 以及带 Compose 的 Docker。先启动 Docker 引擎，使用 Colima 时可运行 `colima start`。以下命令从仓库根目录执行，常驻服务分别在独立终端运行。

**1. 启动 PostgreSQL、MinIO 和 Milvus。** 若本机使用独立 Compose 命令，请将 `docker compose` 换为 `docker-compose`。

```sh
docker compose -f infra/compose.yaml -f infra/compose.storage.yaml up -d --wait
```

数据库绑定在 `127.0.0.1:15432`，库名和用户均为 `groundedrun`。首次启动会在持久卷中启用 `vector` 扩展。若要调整端口或初始密码，请在启动数据库和 API 的终端设置相同的 `GROUNDEDRUN_DB_PORT` 和 `GROUNDEDRUN_DB_PASSWORD`。

**2. 准备本地聊天模型。** 安装 Ollama 后启动服务，再在另一终端下载一次模型。如果 Ollama 桌面应用已经启动，可直接执行下载命令。

```sh
ollama serve
```

```sh
ollama pull qwen3:1.7b
```

默认使用支持工具调用的 Qwen3 1.7B，下载约 1.4 GB，推理使用本机资源，无需 API Key。可在启动 API 前用 `GROUNDEDRUN_OLLAMA_URL` 指定 Ollama 服务地址（默认 `http://127.0.0.1:11434`），用 `GROUNDEDRUN_CHAT_MODEL` 指定已下载、支持工具调用、结构化输出与思考模式切换的模型。[Ollama 下载](https://ollama.com/download) · [模型说明](https://ollama.com/library/qwen3:1.7b)

如需选择其他供应商，请在启动前按[模型接入说明](docs/roadmap/round-21.md)配置 `GROUNDEDRUN_MODEL_PROVIDERS`。外部服务可能接收问题、上下文、文档证据和工具结果，请先确认工作空间允许的发送范围。

**3. 启动 API。** 首次启动或从第四轮升级时，为内置账号 `admin` 设置初始密码（至少 12 个字符，至多 72 个 UTF-8 字节）。下面的命令生成本机专用密码，只在文件不存在时创建它。也可以直接从部署环境注入 `GROUNDEDRUN_ADMIN_PASSWORD`。首次设置成功后，数据库保存 BCrypt 哈希，后续启动沿用原密码。

```sh
if [ ! -e "$HOME/.groundedrun/admin-password" ]; then
  (umask 077; mkdir -p "$HOME/.groundedrun"; set -C; openssl rand -hex 24 > "$HOME/.groundedrun/admin-password")
fi
export GROUNDEDRUN_ADMIN_PASSWORD="$(cat "$HOME/.groundedrun/admin-password")"
```

向量与关键词检索均在本机运行，无需模型 API Key。

```sh
cd apps/groundedrun-api
SPRING_PROFILES_ACTIVE=minio-milvus mvn spring-boot:run
```

健康检查包含 JDBC 数据源，访问 [API 健康检查](http://127.0.0.1:8080/actuator/health) 可查看整体状态。

**4. 启动控制台。**

```sh
cd apps/groundedrun-console
pnpm install --frozen-lockfile
pnpm dev
```

打开 [GroundedRun 管理控制台](http://127.0.0.1:5173/)。可通过 [开发代理健康检查](http://127.0.0.1:5173/proxy-default/actuator/health) 核对控制台到 API 的连通性。模板来源为 [SoybeanAdmin Element Plus](https://github.com/soybeanjs/soybean-admin-element-plus/tree/e8184e69fc745353a1634f5a6d467bffa7513259)。

停止前后端时在对应终端按 Ctrl+C。运行 `docker compose -f infra/compose.yaml -f infra/compose.storage.yaml down` 可停止存储服务并保留数据卷。

本地 Compose 将 MinIO S3 API 和 Milvus REST API 分别绑定到 `127.0.0.1:19000` 和 `127.0.0.1:19530`。MinIO 使用固定版本的 pgsty 社区构建，可通过 `GROUNDEDRUN_MINIO_IMAGE` 指定部署使用的镜像。Milvus Standalone 使用独立持久卷和内嵌 etcd。控制台通过 GroundedRun API 访问原件，存储凭据由服务端持有。该 Compose 用于单机开发，外部部署应配置私有桶、访问凭据和应用访问权限。

| 用途 | API 环境变量 |
| --- | --- |
| 原件写入 | `GROUNDEDRUN_STORAGE_BACKEND` 可选 `minio` 或 `local`。每个版本按数据库中登记的位置读取。 |
| MinIO | `GROUNDEDRUN_MINIO_ENDPOINT`、`GROUNDEDRUN_MINIO_BUCKET`、`GROUNDEDRUN_MINIO_ACCESS_KEY`、`GROUNDEDRUN_MINIO_SECRET_KEY`。预先创建私有桶时，应用账号需要查询桶和读写对象的权限；自动建桶还需要建桶权限。 |
| 关键词索引 | `GROUNDEDRUN_LUCENE_DIR` 默认指向 `~/.groundedrun/lucene`。每个 API 实例使用独立、可写的私有目录，勿通过静态文件服务公开。 |
| 目标向量后端 | `GROUNDEDRUN_VECTOR_BACKEND` 可选 `milvus` 或 `pgvector`。后台显示实际读取的后端和切换进度。 |
| Milvus | `GROUNDEDRUN_MILVUS_ENDPOINT`、`GROUNDEDRUN_MILVUS_COLLECTION`、`GROUNDEDRUN_MILVUS_TOKEN`。为每套业务数据库使用独立且稳定的 collection，服务端会创建并加载 512 维 COSINE 集合。 |
| PostgreSQL | 连接已有实例时设置 `SPRING_DATASOURCE_URL`、`SPRING_DATASOURCE_USERNAME` 和 `SPRING_DATASOURCE_PASSWORD`。全新 Milvus 部署可使用普通 PostgreSQL。 |

轻量开发模式沿用 `docker compose -f infra/compose.yaml up -d --wait` 和 `mvn spring-boot:run`，使用本地原件与 pgvector。

## 知识库成员与文档下架

默认使用单租户兼容模式。用 `admin` 和初始化密码登录管理后台。V22 把所有既有知识库放入默认租户的默认工作空间，保留原库 ID、成员角色和每位用户已有的会话。原平台管理员同时拥有默认空间管理员身份，可新建知识库。同名文件可以分别存放在不同库。

进入业务页面后，在顶部依次选择租户、工作空间、知识库。每个浏览器标签页独立选择。切换上级会清空下级选择、旧会话视图和引用，取消本页旧请求。已失效的范围会提示重新选择。空间管理员可在选定空间后新建知识库。

兼容模式下，兼任默认租户和默认空间管理员的库所有者可在该空间用「知识库成员」直接邀请已注册账号。其他空间和多租户模式均需先加入租户，再加入空间，最后由库所有者授权。先在隔离副本设置 `GROUNDEDRUN_MULTI_TENANT=true`，按[发布检查](docs/roadmap/round-20.5.md#生产发布与恢复)完成验证，所有实例统一配置后再开放新租户。

**模型与用量**　空间管理员选定空间后打开「模型与用量」，保存配置后可测试连接。测试计入用量。「用量与费用」按 UTC 自然月展示聊天调用、按模型和用途分组的统计及最近 50 条请求。价格由管理员填写，切换模型后请重新核对。详见[计量范围与预算限制](docs/roadmap/round-21.md#计量与预算)。

**管理审计**　在顶部打开「平台审计」或先选租户再打开「租户审计」。展开记录可核对范围 ID，点「查看同次请求」可关联一次操作引发的多条授权变化。V25 开始记录，不补造历史。详见[事件范围和筛选接口](docs/roadmap/round-20.5.md#管理审计)。

| 角色 | 在所属知识库内的操作 |
| --- | --- |
| 只读 | 查看文档和版本、下载原件、语义检索、发起问答、查看自己的历史会话与运行记录。 |
| 编辑 | 包含只读权限，并可上传新文档、更新版本、维护检索术语、重试解析和索引。 |
| 所有者 | 包含编辑权限，并可管理成员和在线知识源、下架文档、迁移原件及重试本库的后端迁移任务。 |

- **撤销成员资格**后，服务端在该用户下一次访问时拒绝读取文档、版本、原件、会话和运行记录。保存过的引用链接同样受此检查。其他成员即使知道会话或运行 ID，也只能读取自己创建的会话。
- **运行中撤权**会阻止问答和 Agent 继续交付受保护结果。已交付的内容无法追回。角色变化、归档或停用会使原授权失效，恢复后应由仍有权限的用户重新发起或重试。定时同步和已发布版本的后端迁移按所属库执行。
- **升级到 V25** 前先停写并备份。跨过 V24 时，没有原授权快照的未完成队列任务将标记为失败，需要在升级后重试。已完成的版本、原件和历史引用保留。详见[升级与验证](docs/roadmap/round-20.4.md#升级注意事项)。
- **下架文档**记录操作者和时间。所有检索模式统一排除已下架文档。新问答及同一会话中的追问都应用该条件，命中过已下架文档的旧轮次也会从模型上下文中移除。仍有权限的成员可打开旧答案的引用，核对当时版本或下载原件。
- **API 调用**先用 `POST /auth/login` 提交 JSON 格式的 `userName`、`password` 并保存服务端会话 Cookie。所有写请求都需设置 `X-GroundedRun: 1`。通过 `GET /libraries?tenantId={t}&workspaceId={w}` 查看该空间内有权访问的库。兼容模式的 `GET /libraries` 只查默认空间。
- **20.3 接口变更**　两种模式的 `/knowledge/**`、`/chat/**` 均须提供 `libraryId` 查询参数或 `X-Library-Id` 请求头，缺失返回 400。下文表格省略公共范围参数。仅含库 ID 的旧链接会按当前账号反查上级。未登录返回 401，角色不足返回 403，跨库文档、他人的会话和多租户模式下的未授权范围返回 404。
- 当前使用单个 API 实例的 HttpOnly 会话 Cookie，空闲 30 分钟过期。部署时让前端与 API 共享同一站点和 HTTPS 入口。

可在独立测试实例上运行 `python3 tests/test_library_access.py -v`。通过 `GROUNDEDRUN_TEST_API` 指向测试 API，使用 `GROUNDEDRUN_TEST_ADMIN_PASSWORD` 提供该实例的管理员密码。脚本会创建测试知识库和成员，用已配置的本地模型验证实际问答、下架和撤权。

## 使用本地知识库

登录后打开[知识库页面](http://127.0.0.1:5173/knowledge)，选择租户、工作空间和知识库，点击「上传新文档」。要更新同一份制度或工作簿，先选中文档，再点「上传新版本」。上传成功后即可下载该版本的原件。

| 可上传的格式 | 单个原件上限 | 点击检索结果或问答引用后看到的位置 |
| --- | --- | --- |
| PDF（`.pdf`） | 20 MiB | 显示原始文件的物理页码，从第 1 页起计，空白页也计数。可打开该版本 PDF 的对应页。 |
| Word（`.docx`、Word 97–2003 `.doc`） | 20 MiB | 显示标题路径和正文段落序号。段落从 1 起计，包含空段和表格单元格内的段落；没有可识别的标题样式时按段落定位。 |
| Excel（`.xlsx`、Excel 97–2003 `.xls`） | 20 MiB | 显示工作表名和 A1 单元格范围，例如 `杭州标准!B7:D7`。按行读取有值的单元格，长行分组；公式采用文件中的缓存值。 |
| Markdown、纯文本（UTF-8 的 `.md`、`.txt`） | 2 MiB | 在对应版本中高亮原文区间。Markdown 保留标题层级和围栏代码块，TXT 按空行分段。 |

- **原件和解析正文分别保存。** 在 `minio-milvus` 配置下，MinIO 按 SHA-256 保存上传字节，版本记录保存文件名、桶和对象键。解析器校验原件后，把正文、片段和各片段的位置一起写入 PostgreSQL。每个版本最多 5000 个片段，每段最多 1600 个 UTF-16 单元。检索结果和问答引用通过版本 ID、片段 ID 打开对应正文并高亮。升级前已切分的 MD/TXT 保留原片段 ID 和定位。
- **解析和索引分两步。** 后台显示所选版本的解析状态。若失败，所有者或编辑可在文档详情点击「重试解析」，用同一版本的原件重新处理。格式错误、损坏或加密的文件应先修复再上传新版本。成功解析后自动进入索引队列，向量写入失败可用「重试索引」恢复。新版本就绪前继续检索上一个已发布版本。
- **文件覆盖范围。** PDF 提取文本层，纯扫描件需要先做 OCR。Word 和 Excel 在控制台展示解析正文及位置，完整排版可下载对应版本的原件查看。PDF 最多 2000 页，单个 Office Open XML 包展开后最多 48 MiB，单个二进制文档提取的正文最多 400 万个 UTF-16 单元。重复提交当前相同格式、相同内容的文件会复用当前版本。
- **集成验证。** 在独立测试实例上配置上文的测试 API 与管理员密码。在 Python 虚拟环境安装 `reportlab python-docx openpyxl` 后，执行 `python3 -m unittest discover -s tests -v`。用例生成真实文件，核对下载字节、检索与答案定位、新旧版本和解析重试。

| 文档 API | 行为 |
| --- | --- |
| `POST /knowledge/documents?createOnly=true` | 创建文档，multipart 字段为 `file`。省略 `createOnly` 时保留按文件名导入、按哈希复用历史版本的语义。 |
| `POST /knowledge/documents/{id}/versions` | 为手动上传且仍在架的文档上传新版本。在线文档由所属知识源维护。 |
| `GET /knowledge/documents/{id}/versions/{versionId}` | 读取版本、解析状态、正文和片段位置。追加 `/original` 下载原件，已解析 PDF 可用 `/pdf#page=N` 在浏览器打开第 N 页（有库参数时将片段标识放在查询串后）。 |
| `POST /knowledge/documents/{id}/versions/{versionId}/retry-parse` | 所有者或编辑重试所选版本失败的解析任务，沿用原件和版本 ID。 |
| `POST /knowledge/documents/{id}/versions/{versionId}/retry-index` | 重试最新版本在当前检索后端的失败任务。 |
| `POST /knowledge/documents/{id}/withdraw` | 所有者下架文档，重复调用保留首次下架记录。 |
| `GET /knowledge/documents/index-status` | 查询实际后端、目标后端、待处理及失败任务数。 |

### 从本地原件和 pgvector 迁移

1. 用新版 API 和 `minio-milvus` 配置启动同一个业务库。升级会从旧索引恢复片段 ID 和索引进度。切换期间现有可检索版本继续由 pgvector 提供，新上传进入当前和目标后端的任务队列。
2. 后台将已有文档的可检索版本及最新上传版本补入目标库。每批使用固定片段 ID 写入 Milvus，结束时以强一致读取核对数量。目标覆盖所有已发布文档后，API 自动切换检索。可在「知识库」查看实际后端，修复服务后点击「重试迁移任务」。
3. 将目标库的 UUID 赋给 `LIBRARY_ID`，在仍可访问原本地文件的 API 上运行 `python3 tools/migrate-originals.py --api http://127.0.0.1:8080 --library-id "$LIBRARY_ID"`。脚本提示输入所有者密码。脚本逐版复制，本地读取和 MinIO 回读均校验 SHA-256，成功后才更新版本位置。重跑会跳过已迁移版本，本地副本保留。
4. 回切向量后端时，将 `GROUNDEDRUN_VECTOR_BACKEND` 设为 `pgvector` 并重启 API。切换沿用相同的补建及发布机制。若数据库最初以纯 Milvus 模式创建，先确认服务器已安装 pgvector 软件包，再在业务库用具备扩展安装权限的账号执行 `psql -v ON_ERROR_STOP=1 -d groundedrun -f infra/pgvector-tables.sql`。脚本将 `vector` 扩展安装在 `public` 并补齐向量表。若扩展已装在其他 schema，先核对现有应用依赖，脚本不会擅自移动扩展。各 API 实例应使用相同的目标配置。

备份时同时保留 PostgreSQL、原件桶、仍在使用的本地原件以及向量库。pgvector 与 Milvus 的索引就绪状态分别保存。若当前向量服务整体离线，已存的历史问答和原件仍可查看，新检索需要该服务恢复。

### 在线知识源同步

用知识库所有者账号打开[知识源管理](http://127.0.0.1:5173/sources)，先确认顶部选中的知识库。保存时，当前知识库的所有成员都将获得同步文档的读取权限。外部平台的个人账号和本地成员没有自动映射，权限范围不同的团队应分别建库。

1. 点击「新增知识源」，选择 GitHub，填写名称，仓库填 `liqihua/groundedrun`，文件或目录填 `README.md`。也可以填写目录，例如 `docs`，留空会扫描整个默认分支。公开仓库可匿名访问，遇到限流或使用私有仓库时可配置有内容读取权限的令牌。
2. 点击「测试连接」查看匹配数，再点「保存」和「立即同步」。在「同步记录」查看最近 50 次执行的新增、更新、跳过、隐藏及失败数量。同步成功表示原件和版本已经登记，后续解析和向量索引进度可在「知识库」查看。
3. 等待文档变为可检索，输入“GroundedRun 如何启动本地聊天模型”。再次同步相同内容时会跳过已接收的修订。同步间隔填 `0` 表示手动触发，填 `1` 至 `10080` 表示按分钟调度。定时任务从保存配置或上一次执行完成后开始计时。
4. 接入语雀时，选择「语雀」，填写 `用户或团队/知识库标识` 或数字知识库 ID 和只读令牌。按页读取已发布的文档，用文档 ID 追踪改名，取 Markdown 正文保存为 `.md`。语雀草稿、电子表格和画板会跳过。

| 来源 | 变更识别和原件 |
| --- | --- |
| GitHub | 按仓库内路径识别文档，按 Git Blob SHA 校验内容，支持与上传入口相同的七种扩展名。一次同步中，内容和扩展名相同且能唯一匹配的新旧路径按改名处理。改名同时改写内容时，旧路径隐藏，新路径作为新文档。遇到截断的文件清单会停止本次同步。[Git Trees](https://docs.github.com/en/rest/git/trees) · [Git Blobs](https://docs.github.com/en/rest/git/blobs) |
| 语雀 | 以文档 ID 作为身份，结合更新时间判断是否需要读取详情。缺少更新时间时重新读取，按内容摘要去重。原件为发布正文的 Markdown 快照。[语雀 API 模型](https://github.com/yuque/openapi-metadata/blob/master/yuque.tea) |

- **失败重试**　每份文档独立提交，失败记录可点击「重试同步」。重试按当前配置重读清单，跳过已完成的修订。同一来源同时只接受一次同步。运行中断超过 3 分钟后，后台将未完成记录标为失败并安排恢复。文件已入库后的解析和索引失败可在文档详情分别重试。
- **删除和权限**　每次同步按配置的令牌核对可见范围。完整清单中消失的文档、已撤销发布的文档和明确被拒绝的内容会隐藏，下载、检索、历史答案和含有相关命中的运行记录也受此限制。请求超时、限流或清单不完整时保留原有资料。停用来源、修改路径或替换令牌会先隐藏已有文档，重新启用并成功同步后恢复可访问内容。手动下架的文档继续保留下架状态。
- **凭据**　令牌以 AES-256-GCM 加密保存，管理接口仅返回是否已配置。编辑时留空沿用旧令牌。默认在首次使用令牌时生成本机密钥 `~/.groundedrun/source.key`，应与数据库分开备份。部署时也可通过 `GROUNDEDRUN_SOURCES_KEY` 注入固定的 32 字节密钥（Base64 编码）。多实例应使用同一密钥。
- **接口**　以下路径均在 `/knowledge/sources` 下，沿用知识库的 `libraryId`、会话 Cookie 和写请求标记。列表与创建分别使用 `GET` 和 `POST`。编辑使用 `PUT /{sourceId}`，测试使用 `POST /test` 或 `POST /{sourceId}/test`，同步使用 `POST /{sourceId}/sync`，记录使用 `GET /{sourceId}/runs`，重试使用 `POST /{sourceId}/runs/{runId}/retry`。
- **集成验证**　在独立测试 API 启动前设置 `GROUNDEDRUN_SOURCES_GITHUB_API=http://127.0.0.1:18172` 和 `GROUNDEDRUN_SOURCES_YUQUE_API=http://127.0.0.1:18172/api/v2`。测试终端按上文设置测试 API 地址与管理员密码，执行 `GROUNDEDRUN_TEST_SOURCES=1 python3 tests/test_source_sync.py -v`。脚本在本机启动模拟上游，验证更新、权限、撤回和重试。

### 知识源迭代进度

| 顺序 | 后台能力 | 验收场景 |
| --- | --- | --- |
| 1（已实现） | 加入知识库和成员权限，在上传、检索、问答、下载及历史引用回看时按同一套权限校验。支持下架文档并保留版本审计。 | 移除成员后，该成员无法通过保存的引用链接下载原件。下架的文档退出新问答。 |
| 2（已实现） | 在同一上传入口接入 PDF、Word 和 Excel。原件继续保存至 MinIO，解析结果单独保存，同时记录 PDF 页码、Word 标题路径或 Excel 工作表与单元格范围。 | 所有者和编辑可在版本详情重试失败的解析任务。用户能从回答定位到文件中的页、段落或单元格。 |
| 3（已实现） | 为 GitHub 和语雀增加知识源配置、立即同步、定时增量同步与运行记录。以外部文档 ID 识别同一文档，用修订号或内容哈希发现更新，复用上传入口的版本登记和索引流程。 | 页面改名保持文档身份，重复同步复用版本。同步失败可续跑，来源删除或撤权后停止向相应用户提供内容。 |

### 混合检索与结果解释

在[知识库](http://127.0.0.1:5173/knowledge)输入问题，默认使用混合检索。切换到「混合 + 重排」「向量检索」或「关键词 BM25」会用相同问题重新检索。点击结果可以打开原文、定位版本并高亮片段。页面最多展示 5 条结果。

| 模式 | 检索过程 | 如何读分数 |
| --- | --- | --- |
| `vector` | BGE 生成问题向量，在 Milvus 或 pgvector 内取前 20 条。 | 余弦相似度。 |
| `bm25` | Lucene 在标题和正文中匹配相邻汉字、英文词项，并以较低权重补充单字匹配，取前 20 条。查询不调用 Embedding。 | BM25 相关性分，只适合同一个问题内比较。 |
| `hybrid` | 原查询按需补充最多两条查询。每条查询分别做向量与关键词检索，按片段 ID 去重。 | 单条查询对向量与关键词的排名分别取 `1 / (60 + 排名)` 求和。多条查询再按各自的融合排名加权合并，分数只适合在本次检索内比较。 |
| `rerank` | 取经过权限、版本与编号过滤的 RRF 前 12 条，由本地交叉编码器重新排序，选前 5 条。 | 重排分是模型输出的原始 logit，可为负数，分数越高越相关。同分保留 RRF 顺序。 |

在「检索术语」中，编辑者和所有者可以维护双向同义词或单向关联词，每个知识库最多 200 组。只读成员可以查看。混合检索默认启用术语和技术问题扩展，纯向量、纯 BM25 沿用原查询。启动 API 前设置 `GROUNDEDRUN_MULTI_QUERY=false` 可以关闭扩展，无需重建索引。扩展词仅用于查找资料，回答仍核对用户原问题和原文。

「召回明细」在检索结果和问答运行记录中提供每条查询的两路排名、候选去重数、前 20 个片段的合并排名与处理结果。第 6～20 名仅用于诊断。多路检索的 `ranking` 中向量、关键词分数来自第一次找到该片段的查询，各路排名见 `trace.recall.candidates[].origins`。历史记录缺少明细时仍能阅读原有内容。

编号检索有额外约束。查询中出现字母和数字混合、用连字符、下划线或点连接的完整编号时，关键词、混合和重排模式仅保留标题或正文含至少一个所查编号的片段，忽略英文大小写。例如，查 `GR-2026-001` 时不会返回只有 `GR-2026-010` 的合同。没有匹配编号时返回空列表。向量模式可用来对照只按语义排序的结果。

`KnowledgeRetriever` 实现 Spring AI 的 `DocumentRetriever`，从 PostgreSQL 的同一个只读快照校验知识库成员权限、来源可见性和文档上架状态。两路只检索每份文档在当前向量后端最新就绪的版本。返回结果时再按片段 ID 从数据库读取原文、位置和版本，核对所属知识库和版本范围。

量化版 **BGE-small-zh-v1.5** 通过 LangChain4j 的 ONNX 适配器在 Java 进程内生成 512 维向量。首次 Maven 构建会下载模型和推理依赖，此后索引与查询使用本地 CPU，不向模型服务发送正文。[模型说明](https://huggingface.co/BAAI/bge-small-zh-v1.5) · [Java 推理适配器](https://docs.langchain4j.dev/apidocs/dev/langchain4j/model/embedding/onnx/bgesmallzhv15q/BgeSmallZhV15QuantizedEmbeddingModel.html)

- 启动后自动为每份已上传文档的最新版本补建索引。新上传的版本按批次处理，重启可从已经提交的片段继续。相同标题路径和片段正文共用模型版本对应的向量缓存。
- 每份文档只检索最近完成索引的一个版本。新版本索引期间或失败时，旧的可检索版本继续生效；可在文档详情中重试失败的最新版本。
- Lucene 按知识库隔离。第一次关键词或混合检索会从已发布的片段构建索引，存量文档无需重新上传。后续检索按版本清单增量补建和移除，索引与清单一起提交。构建失败时保留上次提交，下一次检索可重试。无可见版本时直接返回空列表。大库首次检索或大批更新后的首查会增加耗时。
- `POST /knowledge/search` 可传 `{"question":"GR-2026-001 的付款条件是什么？","mode":"hybrid"}`。省略 `mode` 保留旧客户端的向量检索和数组响应。每项的 `score` 属于当前模式，`ranking` 含最终排名、两路原始排名与分数及融合分，`source` 保留原文定位信息。
- 加上 `?explain=true` 返回 `{hits, trace}`。即使没有命中，仍能看到检索模式、后端、两路候选数和服务端耗时。未执行的阶段耗时为 `null`。总耗时还包括权限检查、选择版本和读取片段。

#### 本地重排序（第 8.4 步）

在仓库根目录执行以下命令，需要 Python 3 和 `curl`。脚本从 [Hugging Face 上固定版本的 mMARCO MiniLM](https://huggingface.co/cross-encoder/mmarco-mMiniLMv2-L12-H384-v1/tree/1427fd652930e4ba29e8149678df786c240d8825) 下载量化权重和分词器，共约 136 MB。文件通过 SHA-256 校验后安装，重复运行会跳过校验通过的文件。

```bash
python3 tools/fetch-reranker.py
```

默认目录是 `~/.groundedrun/models/mmarco-minilm-v1`。自定义路径时，在下载脚本和 API 进程设置相同的 `GROUNDEDRUN_RERANKER_DIR`。离线部署可复制已校验的目录。API 只在首次请求重排时读取本地文件，使用 CPU 推理，无需独立服务。每对问题和候选（含标题）最多处理 512 个 token，较长内容会截断，原文和引用位置保持不变。

- 在知识库选择「混合 + 重排」，或向 `POST /knowledge/search?explain=true` 传入 `{"question":"出差回来多久之内要报账？","mode":"rerank"}`。工作台可打开「本地重排序」，对应单次问答请求的 `rerank: true`，同一轮的补充检索也会启用重排。
- `ranking.rrfRank` 和 `ranking.rank` 分别表示融合排名和最终排名。重排成功时 `score` 为 `ranking.rerankScore`，回退时为 `ranking.rrfScore`。运行记录按原来的 `runId` 保存检索过程和最终引用，兼容旧记录。
- `trace.rerank` 记录模型版本、候选数、耗时和状态。成功为 `applied`，无候选为 `empty`。每个 API 进程同时执行一次模型推理。文件缺失（`missing`）、模型忙（`busy`）或推理失败（`failed`）时，整轮检索沿用原始 RRF 排名和分数。普通混合检索不加载重排模型。

#### 查询改写（第 8.5 步）

在[问答工作台](http://127.0.0.1:5173/chat)打开「查询改写」，可以同时打开「本地重排序」。「查询改写」「本地重排序」「经验辅助」默认都关闭。改写复用当前工作空间的聊天模型，无需另装模型或重建索引。手动调用 `POST /knowledge/search` 仍按输入的检索词查询。

| 提问方式 | 可能生成的检索词 |
| --- | --- |
| 先问“杭州出差住宿费上限是多少？”，再问“那上海呢？”和“广州呢？” | 广州出差住宿费标准上限是多少？ |
| 问完 AX-410B 后改问 AX-410D，再问“它的电源要多少瓦？” | AX-410D 电源功率是多少瓦？ |
| “出差回来多久之内要报账？” | 出差返回后多久内需报账？ |
| “杭州出差住宿费上限是多少？市内交通费上限是多少？” | 分别检索杭州出差住宿费报销上限和杭州市内交通费报销上限。 |

通过 API 使用时，向 `POST /chat/threads/{threadId}/runs?libraryId=<UUID>` 提交 `{"question":"广州呢？","rewrite":true,"rerank":false}`。同一会话沿用 `threadId`。

1. 取当前用户在此知识库和会话内最近四轮可用的提问。只用上文补全指代，旧答案不参与改写。若当前明确指代上一问的唯一编号，检索时会补上该编号。用户原始问题单独保留。
2. 模型最多生成三条检索词。服务端检查长度、编号和阿拉伯数字，去重后追加原问检索。模型超时（12 秒）、不可用或输出不合法时，仅用原问及已确定的编号检索。若同一模型持续不可用，后续核验或回答仍可能失败。
3. 每条检索都复用本轮的权限、版本过滤、混合检索及可选重排。按名次轮流取各路候选，按片段 ID 去重后统一核验，最多选取四个片段。同一片段在各次检索中分别保留排名，共用引用编号。改写文本只提供检索提示，引用必须来自原文。
4. 运行记录显示原问题、改写状态、参考轮数、耗时、每次检索词、排名和最终引用。SSE 先发 `rewriting` 和 `rewrite`，再逐次发 `search`。通过 `GET /chat/runs/{runId}` 可读取 `rewrite` 和 `searches`。状态包括 `applied`、`unchanged`、`invalid`、`unavailable`。旧记录和没有尝试改写的轮次没有改写计划。

开启改写时还会检查回答中的业务编号和阿拉伯数字是否能在对应引用中找到。型号里的数字不能作为金额或功率的依据。流式内容为草稿，以 `done` 中的答案和引用为准。这些检查无法判断所有语义错误，例如单位换算或否定条件仍需核对原文。

#### 第八轮检索评测

在独立测试 API 配置好 `GROUNDEDRUN_TEST_API` 和 `GROUNDEDRUN_TEST_ADMIN_PASSWORD`，从仓库根目录运行以下命令。脚本会创建独立知识库并写入测试数据。再次运行时可用 `--library` 指定首次输出的知识库 ID，脚本会核对原文与切分是否一致。

```bash
python3 tests/evaluate_retrieval.py
python3 tests/evaluate_retrieval.py --library "$LIBRARY_ID" --chat
python3 tests/evaluate_retrieval.py --library "$LIBRARY_ID" --modes vector bm25 hybrid rerank --chat-rerank
```

[固定样例](tests/evaluate_retrieval.py)含 30 个中文片段和 20 个各有一个目标片段的问题，覆盖口语提问、相似编号、错误码和带上文的短追问。Recall@5 为目标进入前五的比例，MRR@5 为目标排名倒数的均值，未进前五计 0。每种模式先预热一次，再记录 HTTP 请求的 P50 和 P95 耗时。

| 模式 | 首位命中 | Recall@5 | MRR@5 | pgvector 实例 P95 | Milvus 实例 P95 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 向量 | 17 / 20 | 95% | 0.8850 | 25.4 ms | 20.2 ms |
| BM25 | 16 / 20 | 95% | 0.8667 | 16.2 ms | 16.6 ms |
| 混合 | 19 / 20 | 100% | 0.9667 | 22.1 ms | 22.5 ms |
| 混合 + 重排 | 20 / 20 | 100% | 1.0000 | 47.7 ms | 49.9 ms |

两次运行复用同一知识库，目标片段的排名相同。合同 `GR-2026-001` 在向量检索中排第 6，混合检索排第 1。“出差回来多久之内要报账”从向量第 1 变为混合第 3，重排后回到第 1。重排增加了检索耗时，工作台默认关闭重排。这批开发样例用于回归和调参，不能代表真实业务数据上的泛化效果。耗时来自单机串行请求，随本机负载变化，BM25 单独运行时不请求向量库。

`--chat` 另跑 5 次实际流式问答，统计正确引用数占已给出引用的比例、4 个可答问题中引用到目标片段的问题数，以及资料不足时能否拒答。`--chat-rerank` 用同样的问答样例启用重排，`--modes` 只控制检索对照。评测期间若发生模型回退，脚本会报告错误，避免把原始 RRF 结果计入重排指标。片段 ID 命中不能保证答案每个细节都正确，脚本同时输出答案和引用标题供核对。

使用本地 `qwen3:1.7b` 实测，第七轮基线在 4 个可答问题中有 1 个引用到目标片段，第八轮两种向量后端均有 4 个命中。两个版本都对“火星出差住宿补贴是多少”给出了资料不足提示。第八轮还调整了追问时的证据核验提示，要求按本次对象核对原句，问答提升同时受到检索和核验两处改动的影响。

#### 多轮问答对照评测

在同一测试库上对比开关前后，复用上面的 30 个片段。每组对话使用新会话，两个模式均关闭重排。

```bash
python3 tests/evaluate_rewrite.py --library "$LIBRARY_ID"
python3 tests/evaluate_rewrite.py --library "$LIBRARY_ID" --rewrite
```

[问答样例](tests/evaluate_rewrite.py)包含 9 个可答问题和 1 个缺乏依据的问题。复合问题要引全所有目标片段才算命中。脚本还按引用编号核对预期金额、功率或时限，输出答案、实际检索词、引用标题和 `runId`。这组固定样例用于回归，无法代表实际业务准确率。启用改写时也调整了证据核验和回答提示，结果反映整套流程的变化。

| 本地 `qwen3:1.7b` 实测 | 引全目标片段 | 预期数值或时限与引用同时通过 | 无依据时拒答 |
| --- | --- | --- | --- |
| pgvector，关闭改写 | 5/9 | 4/9 | 1/1 |
| pgvector，开启改写 | 9/9 | 9/9 | 1/1 |
| Milvus，关闭改写 | 5/9 | 4/9 | 1/1 |
| Milvus，开启改写 | 9/9 | 9/9 | 1/1 |

检查异常回退时，另启隔离 API，设置 `GROUNDEDRUN_OLLAMA_URL=http://127.0.0.1:18174`，关闭直接执行和上下文压缩，并将输入及总 Token 限额设为 0（见 14.4 的模拟配置），再运行 `python3 tests/check_rewrite_fallback.py -v`。脚本在本机模拟无效输出、改错编号、遗漏数字、重复检索词、超时及错误引用。正常问答和评测仍使用真实 Ollama 服务。

### 多轮流式问答

打开[问答工作台](http://127.0.0.1:5173/chat)，在同一会话中提问和追问。回答中的 `[1]` 等编号在服务端校验后可点击，打开「知识库」中对应版本并高亮当时的片段。文档更新后，历史答案的引用仍指向旧版本。

- 工作台首次检索及 Agent 补充检索默认使用混合模式，按本轮开关决定是否重排。关闭查询改写时，首次检索会给短追问补上上一轮的问题，Agent 可参考最近四轮已完成的对话。对已执行记忆召回的历史轮次，只保留提问作为后续上下文。开启时，首次检索执行一至四条查询，Agent 只参考历史提问。本轮事实依据来自当次检索。
- 每次检索返回最多五条命中。一般问题默认从前三条中选核验候选，有追问范围时可从前五条中筛选。使用说明类问题首轮可核验五条。单次检索内部的多路扩展共享这组名额。BM25 命中的片段可以直接进入核验，仅向量命中的片段要求余弦相似度至少为 0.40。这个阈值不用于 BM25、RRF 或重排分。需要模型核验时，本地模型检查资料是否覆盖当前问题中的对象和条件，并从服务端列出的原句中选择证据。服务端按所选编号从对应片段取回原句，保留原始空白和数值，再给 Agent 使用的摘录编号。Spring AI Alibaba 的 `ReactAgent` 依据这些摘录生成答案，必要时调用 `searchKnowledge` 改写查询再检索一次。每轮最多两次证据核验、两次 Agent 模型调用。
- 对能识别出明确证据要求的独立使用说明问题，先核对首轮原文。若缺少关键步骤，可按最多两个首轮命中，在同一可读、已发布版本的相邻章节内补查一次。每个锚点前后各限三段，共最多补入五段。补查使用 PostgreSQL，不额外生成向量。成对导入导出允许在同一父章节下联合核对相邻小节，要求相同对象和匹配的文件后缀。资料不完整时保留拒答。
- 服务端通过 SSE 推送检索词和答案增量。最终答案要求每个非空段落都引用本轮提供的片段。库中没有资料、模型判断资料不足或引用编号校验失败时，工作台提示“当前资料不足”。模型服务故障则单独标为运行失败。编号校验只能验证引用来源，仍可点击原文核对结论。
- 每次问答都有唯一的 `runId`。打开「运行记录」可以看到实际检索词、候选片段、分路排名和得分、融合分、各阶段耗时、交给 Agent 的编号和最终引用的原句。刷新页面可以恢复已保存的会话和答案。旧记录沿用当时的相似度，未记录的耗时保持为空。

| 接口 | 用途 |
| --- | --- |
| `POST /chat/threads/{threadId}/runs` | `threadId` 使用 UUID，传入 `{"question":"…"}`，以 SSE 接收 `started`、`search`、`delta`，以及最终的 `done` 或 `failed`。模型重新生成时 `reset` 清除前一段草稿。`done` 中的答案与引用为最终结果。 |
| `GET /chat/threads` | 按最近活动列出会话。 |
| `GET /chat/threads/{threadId}` | 按提问顺序读取运行、答案与引用。 |
| `GET /chat/runs/{runId}` | 读取单轮结果和有序检索步骤。 |

### 第九轮 · 问答质量管理

启动 API 时 Flyway 自动按需执行 `V10__run_quality.sql` 和 `V11__evaluation.sql`。新增功能复用 PostgreSQL 和本地模型，无需重新索引。控制台只展示当前用户在所选知识库中有权查看的问答，知识库所有者同样只能查看自己的记录。

#### 9.1 回答反馈与纠错

在[问答工作台](http://127.0.0.1:5173/chat)选择「有帮助」或「没有帮助」。已回答和资料不足的轮次均可反馈，运行中和执行失败的轮次不接受反馈。负面反馈需要选择原因，可以填写建议答案、补充说明，或从当前库选择已上架文档的版本和原文片段。候选列表漏掉的片段也能用来纠错。

在[质量管理 → 用户反馈](http://127.0.0.1:5173/quality/feedback)可修改或撤回。每个 `runId` 仅保留最新一条反馈。反馈独立保存在 `chat_feedback` 中，原回答、原引用和对话上下文保持不变。点击纠错原文会定位到所选版本。知识源被撤权后，涉及该来源的问答会隐藏。如果只有纠错片段来自被撤权的来源，原问答仍可查看，相关反馈会隐藏。

#### 9.2 运行记录与执行追踪

进入[质量管理 → 运行记录](http://127.0.0.1:5173/quality/runs)，按问题、Run ID、模型、运行状态、反馈状态和日期筛选。打开详情可查看模型标签、提示词版本、初始检索策略、回答及原文引用。时间轴记录上下文加载、查询改写、每次检索、证据核验、ReactAgent 生成、补充工具调用和引用校验。检索详情单列 Embedding、向量查询、BM25、融合及可选重排耗时。

- **耗时** 从服务端接受提问开始。首字耗时截至首次非空回答增量，总耗时截至准备保存最终结果。Agent 阶段包含工具调用及其检索、核验，嵌套阶段不能直接相加。
- **用量** 只合计模型上报的输入和输出 Token，包含改写、核验和 Agent 各次调用。缺失用量、未生成回答时的首字耗时以及升级前没有记录的字段显示为「—」。
- **工具与异常** `searchKnowledge` 记录检索参数、返回的原句编号及对应步骤。时间轴区分跳过、回退、未通过和失败。追踪不保存模型思维过程、异常堆栈和模型服务原始报错。运行结束时，阶段数据和最终结果在同一事务写入。进程中断可能只保留已写入的检索步骤。

| 接口 | 用途 |
| --- | --- |
| `GET /chat/runs` | 按创建时间倒序分页，支持 `q`、`model`、`status`、`feedback`、`from`、`to`、`page` 和 `size`。时间使用带时区的 ISO 8601 格式，含起点、不含终点。每页默认 20 条，最大 100 条。反馈可筛选 `any`、`none`、`helpful` 和 `unhelpful`。 |
| `GET /chat/runs/{runId}` | 在现有详情中返回 `run.feedback`、`metrics` 和有序 `spans`。 |
| `PUT /chat/runs/{runId}/feedback` | 保存或替换评价。例如 `{"rating":"unhelpful","reason":"missed","correction":"每晚 450 元","note":"请查阅差旅制度"}`。可选 `chunkId` 指定正确片段，服务端校验知识库和来源。 |
| `DELETE /chat/runs/{runId}/feedback` | 撤回本人的反馈，成功返回 204。 |

#### 9.3 评测数据集

在[质量管理 → 评测数据集](http://127.0.0.1:5173/quality/datasets)新建个人数据集。每个数据集属于一个知识库，成员只能管理自己的样例和任务。可以手动添加、批量导入，或在「用户反馈 → 详情 → 转为评测样例」核对纠错内容后保存。追问可以补充最多四条上文问题，按提问顺序填写。反馈后续变化不会改写已保存的样例。

- **可答题**　填写一个应出现在答案中的短语，或选择当前可检索版本的原文片段，最多 10 个。两项同时填写时都要满足。
- **拒答题**　勾选「预期拒答」，不填写答案和片段。适合检查资料不足时模型是否给出无依据的结论。
- **批量导入**　支持 UTF-8 JSON 数组和带表头的 CSV，单文件上限 2 MiB，每个数据集最多 200 条。任一条无效时整批回滚。CSV 表头为 `question,context,expectedAnswer,expectedChunkIds,abstain`，可省略不用的列。多轮上文在同一个双引号字段内用换行分隔，多个片段 UUID 用 `|` 分隔。页面提供两种模板。
- **版本与权限**　修改样例会产生新版本。删除样例、归档数据集后可回看历史任务。预期片段所在版本被新版本替换或文档下架后，需重新标注才能发起任务。在线来源撤权会隐藏关联的样例、评测结果和追踪，报告只汇总当前可见的结果。

例如，知识库中已有杭州住宿费上限为 450 元的差旅制度时，可以导入以下 JSON。省略 `abstain` 时默认可答。

```json
[
  {"question": "杭州出差住宿费上限是多少？", "expectedAnswer": "450 元"},
  {"context": ["我下周要去杭州出差。"], "question": "住宿费每晚能报多少？", "expectedAnswer": "450 元"},
  {"question": "去火星出差能报销多少？", "abstain": true}
]
```

#### 9.4 批量评测与策略对比

在数据集点击「开始评测」，或进入[质量管理 → 评测中心](http://127.0.0.1:5173/quality/jobs)选择数据集和策略。可选混合检索（`hybrid`）、混合加重排（`rerank`）、混合加改写（`rewrite`）及两者同时启用（`rewrite_rerank`）。上面的三道题勾选四种策略会执行 12 次问答，每次都使用独立会话和 `runId`，复用正常问答的检索、证据核验、ReactAgent 和引用校验。模型只收到问题、可选上文和检索证据，不接收预期答案或标注片段列表。

任务在 PostgreSQL 排队，固定发起时的样例版本、策略、聊天模型标签、向量后端和可检索文档版本指纹。每个 API 实例串行执行任务。同一数据集只允许一个待执行或执行中的任务。可取消后续问答，已写入的结果保留，正在推理的调用可能仍会完成。运行期间检测到版本、后端或模型变更时任务停止。进程中断后，心跳超过 10 分钟的任务会在调度检查时标为失败，可重新发起。

展开「逐题结果」可核对期望和回答摘要，点击「查看追踪」检查完整回答、各次排名、工具调用和实际引用。报告单列执行失败和策略回退次数，这些运行不参与下列指标。无有效分母时显示 `—`。比较时先检查计分数和逐题差异，尤其要关注不同策略是否发生了不同程度的回退。

| 指标 | 计算口径 |
| --- | --- |
| 通过率 | 可答题要求最终状态为已回答。标注短语须出现在回答中，标注引用时实际片段集合须与预期相同。拒答题要求状态为资料不足且无引用。通过数除以计分题数。 |
| Recall@5 | 仅统计标注了片段的题。合并同一轮各次检索前五名的片段并去重，按题计算预期片段命中比例，再求平均。 |
| MRR@5 | 同样只统计标注片段的题。取各次检索前五名中首个预期片段的最佳名次，求倒数后逐题平均。未命中记 0。 |
| 引用精度 | 标注片段的题中，正确引用总数除以实际引用总数，同一题内按片段去重。无引用会影响该题是否通过。 |
| 拒答正确率 | 预期拒答题中正确拒答的比例。 |
| 平均耗时、P95 | 计分问答的端到端耗时均值和第 95 百分位，不含排队。 |

短语匹配会统一字符宽度和大小写、移除空白与引用编号，并检查数字边界。它不能识别所有同义改写、否定或事实错误。模型生成也可能有波动，建议配合原文和运行追踪人工复核。

#### 评测中心 · 复核与成本回归

进入[评测中心](http://127.0.0.1:5173/quality/jobs)，选择「新建问答评测」运行现有数据集，在「逐题复核」核对回答和每条引用。选择「新建 Agent 评测」可以按顺序填写工具步骤，也可批量粘贴 JSON。任务完成后在「成本与质量回归」选择基线与候选组，设置阈值并下载报告。

[第二十六轮说明](docs/roadmap/round-26.md)列出了指标分母、配对条件、缺失数据处理、API 和复现步骤。原有「自动评分」仍按第九轮规则计算。短语命中、标注片段匹配和人工复核分别展示。

#### 9.5 质量看板

[质量管理 → 质量看板](http://127.0.0.1:5173/quality/dashboard)按北京时间的提问日期统计近 7、30 或 90 个自然日。只纳入当前用户在当前知识库可见、已结束的日常问答。评测运行不进入会话、运行列表、反馈和看板，可以从评测任务查看详情。

- 回答率为已回答数除以问答总数，检索命中率为至少一次有命中的问答数除以发起过检索的问答数，好评率为有帮助数除以已反馈数。
- 趋势图展示回答、资料不足、失败、正负反馈和 Token 用量。耗时和 Token 只统计已上报的数据。可按负面反馈原因和失败环节排查问题，也能从最慢的十次问答进入追踪。

以下接口均需登录并传入 `libraryId`，写操作还需请求头 `X-GroundedRun: 1`。

| 接口 | 用途 |
| --- | --- |
| `GET /chat/evaluation/datasets`、`POST /chat/evaluation/datasets` | 列表和创建，创建时传 `{"name":"差旅回归"}`。在 `/{dataset}` 上使用 PUT 重命名、DELETE 归档。 |
| `/chat/evaluation/datasets/{dataset}/cases` | GET 列表、POST 添加，可带 `originRunId` 指定本人已反馈的运行。在 `/{caseId}` 上使用 PUT 修改、DELETE 删除。 |
| `POST /chat/evaluation/datasets/{dataset}/import` | 使用 multipart 字段 `file` 上传 JSON 或 CSV。 |
| `POST /chat/evaluation/jobs` | 传 `datasetId` 和 `strategies` 字符串数组，返回 202 和任务 ID。 |
| `GET /chat/evaluation/jobs`、`GET /chat/evaluation/jobs/{job}` | 最近 100 条任务和单个任务报告。向 `/chat/evaluation/jobs/{job}/cancel` 发 POST 取消任务。 |
| `GET /chat/quality/dashboard?days=7` | 返回汇总、逐日趋势、负面反馈原因、失败环节和慢问答。支持 1 至 90 天。 |

在隔离实例上配置 `GROUNDEDRUN_TEST_API` 和 `GROUNDEDRUN_TEST_ADMIN_PASSWORD` 后，运行 `python3 tests/test_run_quality.py -v` 和 `python3 tests/test_evaluation.py -v` 检查反馈、追踪、样例版本、批量导入、策略对比、取消与权限隔离。上文的模拟 Ollama 测试还覆盖评分、回退、失败和标准答案隔离。

### 第十轮 · 个人经验管理、语义召回与问答辅助

启动 API 时 Flyway 按需执行 `V12__experience.sql`、`V13__experience_recall.sql` 和 `V14__experience_comparison.sql`。PostgreSQL 保存经验正文、来源快照、版本、索引状态和问答使用记录。升级后已启用的有效经验自动补建索引，无需重新上传文档。**已启用**表示已通过人工审核，**可召回**表示当前向量后端的索引也已就绪。

#### 10.1 个人经验库

在[质量管理 → 经验管理](http://127.0.0.1:5173/quality/experience)点击「新增经验」，填写名称、分类、适用场景和推荐做法。支持按名称、场景或做法搜索，按分类、状态筛选。分类包括查询改写、知识检索、证据核验、资料不足与拒答。

- **谁能管理**　当前知识库成员管理并审核自己的经验。知识库所有者也无法查看其他成员的个人运行和经验。成员资格被撤销后，列表、详情、版本和审核操作均不可用。
- **审核**　新增、模型提取、编辑和恢复历史版本都产生待审核版本。在详情中核对来源和适用条件，确认做法可复用后选择「审核并启用」。待审核和已启用的经验都可停用。停用后可以重新送审。
- **版本**　每次内容或状态变化都记录新的版本、操作者、时间和说明。恢复只复制旧版内容，保留之后的历史。修改或审核时若页面版本已过期，服务端返回 409。删除为逻辑删除，不影响原始问答或评测记录。

#### 10.2 从运行提取候选经验

进入「从运行提取」，或在有可用来源的「运行记录」详情点击「提取经验」。先打开追踪核对检索过程，再选择「手动提取」或「模型提取」。同一运行的同一类来源只能保留一条未删除经验。已提取来源会从待提取列表移除。

| 来源 | 入选条件 |
| --- | --- |
| 用户好评 | 本人日常问答收到「有帮助」反馈，包括有依据的拒答。 |
| 用户纠错 | 「没有帮助」反馈中提供了建议答案或原文片段。只有负面原因的反馈不入选。 |
| 补充检索成功 | 首轮没有通过核验的证据，`searchKnowledge` 补充检索后找到并实际引用了片段，且没有负面反馈。普通多条查询改写不计入。 |
| 评测策略对比 | 已完成的同一任务、同一版本样例中，一种策略通过、另一种未通过。排除执行失败和回退。每个通过的运行只配对一条可见的未通过记录，两侧均可打开追踪。 |

模型提取按需调用现有 Ollama 聊天模型，提供问题、检索词和适用的纠错信息或对比策略，不向模型发送评测标准答案、完整原文或反馈备注。输出按结构、分类、长度和部分常见数值格式检查。无效输出或模型不可用时不入库，可以重试或手工编写。模型输出可能有误，审核时仍需检查事实、隐私信息和适用范围。单题结果不能证明某个策略普遍更好。

提取完成后保留当时的来源快照。后续修改或撤回反馈不会改写快照。若关联的在线文档被撤权，涉及的来源、经验及其历史版本会一并隐藏。评测经验还要同时满足两条运行记录和关联样例的可见性检查。

#### 10.3 经验向量化与召回预览

1. 在「经验管理」新增一条经验。名称填“差旅住宿标准查询”，场景填“员工询问出差住酒店一晚能报销多少钱或住宿费上限”，推荐做法填“保留城市和员工身份，尝试检索住宿费报销限额”。审核时可指定有效期，留空长期有效。
2. 列表出现「可召回」后，点击「召回预览」，输入“杭州出差住酒店能报销多少钱？”。预览显示经验版本、相似度和供模型参考的推荐做法，既不调用聊天模型，也不增加使用次数。索引失败可在列表点击「重试」。
3. 后台复用本地 512 维 BGE 模型，对名称和场景编码。pgvector 使用 `groundedrun.experience_vector`，Milvus 使用 `GROUNDEDRUN_MILVUS_COLLECTION` 指定的集合名加 `_experience` 后缀。经验向量与文档片段分开存放。切换后端时自动补建，新索引未就绪期间仍可按原流程问答。
4. 仅匹配当前用户、当前知识库的已启用且未过期版本。检索前过滤可用向量，返回后再次核对权限、来源和版本。按余弦相似度取前 12 条，默认阈值为 `0.68`，可通过 `GROUNDEDRUN_EXPERIENCE_MIN_SCORE` 在 0 到 1 之间调整。每条做法最多取前 400 个字符，按摘录去重，预览最多两条，11.4 起问答最多使用其中一条。相似度只衡量匹配程度。
5. 编辑、停用、删除、过期、失去成员权限或来源文档下架后，后续召回立即排除相关经验，后台异步清理向量。文档下架保留历史记录。在线来源撤权时，依赖它的经验及使用过该经验的运行一并隐藏。清理旧向量前，后台先将索引从 `ready` 改为 `pending` 并提交。若清理期间恢复授权，等待重建时不会把正在删除的向量显示为可召回。

#### 10.4 问答工作台的经验辅助

在[问答工作台](http://127.0.0.1:5173/chat)开启「经验辅助」，或给 `POST /chat/threads/{threadId}/runs` 传入 `{"question":"杭州出差住酒店能报销多少钱？","experience":true}`。开关默认关闭。普通批量评测与工作台开关相互独立，评测时可单独开启经验对比。

- **召回**　短追问会结合最近一轮可见提问。连续替换对象时，优先回看最近一条带有事项的提问。SSE 的 `experience` 事件包含 `status` 和 `count`。选用经验为 `hit`，主动跳过为 `skipped`，候选不适用为 `filtered`，无匹配为 `empty`，未命中且部分索引未就绪为 `incomplete`，召回异常为 `fallback`。没有可用经验时沿用原有查询改写和检索选项。
- **改写与核验**　命中时，`QueryRewriter` 将推荐做法作为检索建议交给聊天模型。未打开「查询改写」时会增加一次改写调用，同时打开两个开关只改写一次。原问检索始终保留。仅由经验触发的改写若无变化、超时或校验失败，会回到常规检索。经验没有引用编号，核验器和 ReactAgent 不直接接收经验正文。最终回答仍须引用本轮有权访问的原文，缺少依据时显示资料不足。
- **复盘**　在「运行记录」检查召回耗时、实际检索词、检索结果与最终引用。`GET /chat/runs/{runId}` 的 `experiences` 返回当时使用的经验 ID、版本、摘录、后端和相似度。编辑经验不改写历史，删除后不再展示该经验摘录。使用次数统计提供给改写环节的次数，不能据此判断答案质量是否提高。

#### 10.5 经验效果评测

在[质量管理 → 评测中心](http://127.0.0.1:5173/quality/jobs)点击「新建问答评测」，选择独立验证集和基础策略，勾选「对比经验辅助开启和关闭」。推荐先用混合检索测量开启整个功能的影响，再选「混合 + 改写」观察两组都改写时，加入经验提示带来的差异。每道题、每种策略各运行两次，6 道题选 2 种策略共 24 次问答。

也可用现有登录态向 `POST /chat/evaluation/jobs?libraryId=<UUID>` 提交以下请求，写请求保留 `X-GroundedRun: 1`。

```json
{
  "datasetId": "<数据集 UUID>",
  "strategies": ["hybrid", "rewrite"],
  "compareExperience": true
}
```

- **固定输入**　沿用样例版本、上下文、文档版本、向量后端和模型。额外固定发起时本人在当前知识库中已审核、索引就绪的经验版本及相似度阈值。后续新增不进入任务，已选经验停用、编辑、过期、撤权或索引变化会中止任务。评测请求仍逐次检查实时权限。
- **隔离验证数据**　排除源自当前数据集的评测经验、关联同一反馈运行的经验，以及来源问题去除空格、常见标点并忽略大小写后与验证集同题的经验。没有可用经验时返回 409。手工编写的经验、语义相似的改述仍需人工检查，建议训练与验证分别选题。标准答案和预期片段 ID 只用于评分。
- **执行与追踪**　开、关两组使用独立会话和 `runId`，逐题交替先后顺序，避免一组总是先运行。两组保留相同的重排和显式改写配置。仅当经验命中且原策略未开启改写时，开启组会额外发起改写。评测不会增加日常经验使用次数，也不会进入日常看板或成为新的经验提取来源。
- **报告**　用 `GET /chat/evaluation/jobs/{jobId}` 查看进度和结果。普通任务继续返回 `summaries`，对比任务改用按基础策略分组的 `comparisons`。在「逐题结果」核对两次运行的回答、输入和输出 Token、检索词、引用及经验版本。「只看有问题的配对」保留对应的另一组，方便直接对照。

| 报告数据 | 读法 |
| --- | --- |
| 有效配对 | 同一版本样例、同一策略，两边都已完成且当前可见。任一侧执行失败或发生策略回退时整对剔除，失败优先计数。未命中经验仍计分，以反映实际开启效果。 |
| 命中经验、转为通过、转为未通过 | 分别统计有效配对中开启组命中过经验、原先未通过而开启后通过、原先通过而开启后未通过的题数。 |
| 检索命中率@5、Recall@5 | 仅统计标注过片段的题。前者衡量至少找到一个预期片段的题目比例，后者衡量每题预期片段的覆盖率再取平均。 |
| 引用完全匹配率 | 在标注了片段的题中，实际引用集合与预期一致的题目比例。漏引、多引、完全没有引用都算不匹配。引用精度只看已给出的引用，两项应一起看。 |
| 预期短语命中率 | 仅统计标注了预期短语的题。结合第九轮的通过率、MRR@5、引用精度、拒答正确率一起判断。短语匹配不能完全衡量语义正确性。 |
| 时间与 Token | 展示平均耗时和 P95。平均 Token 合计每次运行上报的输入与输出，仅使用两边都有用量的配对，并显示分母。无数据时显示 `—`。 |
| 变化 | 开启值减关闭值，比率差用百分点。命中次数少、样本量小或有较多回退时，先复核单题与排除情况。模型预热和资源竞争也会影响耗时。 |

**复现示例**　在隔离实例上按上文设置 `GROUNDEDRUN_TEST_API`、`GROUNDEDRUN_TEST_ADMIN_PASSWORD`，然后运行以下命令。脚本新建测试知识库，复用检索样例文档，创建并审核一条不含金额的住宿费检索建议，生成 6 道题（含追问、非住宿问题和拒答题），完成 12 次问答后输出 JSON 报告。可将策略替换为 `rewrite`、`rerank` 或 `rewrite_rerank`。

```sh
python3 tests/evaluate_experience.py --strategy hybrid > /tmp/groundedrun-experience.json
```

#### 经验管理接口

以下接口沿用 `/chat` 登录态、`libraryId` 和写请求头 `X-GroundedRun: 1`。列表按 `page` 从 1 开始，每页 20 条。

| 接口 | 用途 |
| --- | --- |
| `GET /chat/experiences` | 按 `q`、`state`、`category` 搜索个人经验。 |
| `GET /chat/experiences/sources` | 按 `kind` 或 `runId` 查看可提取来源，返回的 `ref` 用于提交。 |
| `POST /chat/experiences` | 手动创建。传入 `content` 对象，包含 `name`、`category`、`scenario`、`guidance`。可用 `source` 指定来源的 `ref`。 |
| `POST /chat/experiences/extract` | 请求体为来源的 `ref` 对象。服务端读取来源，生成并保存待审核版本。 |
| `GET /chat/experiences/{experience}` | 查看当前内容和来源。在路径后追加 `/history` 查询版本历史。 |
| `PUT /chat/experiences/{experience}` | 传入当前 `version` 和新 `content`。用 DELETE 加查询参数 `version` 删除。 |
| `POST /chat/experiences/{experience}/review` | 传入 `version`、`action` 和可选 `note`。操作支持 `approve`、`disable`、`submit`、`restore`。恢复时同时传入 `restoreVersion`。审核通过时可传入带时区的未来时间 `expiresAt`。 |
| `POST /chat/experiences/recall` | 传入 `{"question":"杭州住宿报销标准？"}`，返回 `backend`、`status` 和 `hits`。 |
| `POST /chat/experiences/{experience}/retry?version={version}` | 将当前失败版本重新加入索引队列。 |

按上文配置隔离实例，执行 `python3 -m unittest discover -s tests -p "test_experience*.py" -v` 验证审核、权限、提取、召回、过期、下架、流式问答和版本追踪。默认相似度阈值下可分别在 Milvus 和 pgvector 运行。在线来源模拟测试覆盖撤权与恢复。模拟 Ollama 测试另行检查经验摘录只进入改写请求、数字校验失败时保留原问。

### 第十一轮 · 经验辅助追问的可靠性

#### 11.1 切换对象后核对原文

在 10.5 的样例知识库开启「经验辅助」，先问「杭州出差住酒店能报销多少钱？」，再问「那广州呢？」。第二轮应引用「广州住宿」中规定每夜 500 元及酒店发票要求的原句。若库中只有杭州住宿、广州交通或广州酒店预订流程，就应提示资料不足。

- **从用户提问补全事项**　识别「那广州呢」「上海呢」等简短中文追问。遇到连续替换对象，在可见历史内向前找到最近一条非同类追问。经验仍只提供检索建议。若建议生成的检索词丢失了用户指定的新对象，舍弃改写结果并保留原问检索。
- **用原句判断能否作答**　命中经验触发改写或显式开启改写时，核验器使用上文提问、当前提问和本次检索到的文档。改写词、经验正文和旧回答不参与判断。章节标题可以说明对象，不能单独充当答案。原句或所属标题需要出现当前对象。对明确询价的差旅追问，另核对金额或明确的报销规定，并区分住宿、交通与餐费。核验结论矛盾、编号无效或选错对象时，不采纳该批证据。补充检索沿用同一核验规则。
- **复盘**　在「运行记录」查看 `qa-11-followup-v1` 和「追问核验」摘要。先检查检索是否命中目标章节，再看核验采纳了哪些原句，最后核对引用和数值。即使改写失败，也要校验追问中回答的数值。
- **11.1 的边界**　当时针对「那……呢」「换成……呢」等带 2～6 个汉字的单一对象，按字面匹配。别名、复杂省略和多对象比较仍可能需要用户补全问题。未触发改写的普通问答沿用原路径。追问复用带上下文的核验调用，可能比普通改写核验消耗更多 Token。

在隔离实例上设置前文的测试环境变量后运行以下命令。第一条验证真实流式会话连续切换城市、原文定位和三类应拒答的情况。第二条按 10.5 的原题复测，报告会区分经验开关、引用和用量。另在接入模拟 Ollama 的实例运行 `python3 tests/check_rewrite_fallback.py -v`，检查错误改写、错误编号、矛盾输出和旧回答隔离。

```sh
python3 tests/test_followup.py -v
python3 tests/evaluate_experience.py --strategy hybrid > /tmp/groundedrun-followup.json
```

**本地回归结果**　以 [10.5 提交](https://github.com/liqihua/groundedrun/commit/31c1f58bf1f3abce5aa05ae3bddb460a9ba25578) 为对照，使用 `qwen3:1.7b`、混合检索和 0.68 的经验阈值。pgvector 和 Milvus 两次运行得到相同结果。每个后端各有 6 对有效样例，其中 3 题命中经验。表中统计开启经验的一组。

| 版本 | 通过 | 引用完全匹配 | 广州追问 | 平均 Token |
| --- | --- | --- | --- | --- |
| 10.5 | 5/6 | 4/5 | 误拒答 | 973.5 |
| 11.1 | 6/6 | 5/5 | 引用广州住宿条款 | 1,030 |

广州追问在两个版本都检索到了目标片段，核验采纳数从 0 变为 1。该题单次用量从 1,034 增至 1,373 Token。以上是固定样例的回归结果，两个后端使用同一份语料，不能据此推算其他领域的准确率。

#### 11.2 用同一批问题比较经验开关

在隔离实例设置前文的 `GROUNDEDRUN_TEST_API` 和 `GROUNDEDRUN_TEST_ADMIN_PASSWORD`。脚本会创建一个知识库、33 个原文段落、4 条审核通过的经验和 60 条不同的「上文 + 问题」。每题按相同检索策略执行两次，分别关闭、开启经验辅助。脚本会在标准错误输出知识库和任务 ID，保留测试数据以供后台复盘。

```sh
python3 tests/evaluate_reliability.py --strategy hybrid > /tmp/groundedrun-reliability.json
```

- 覆盖换城市、换事项、多事项、相似与冲突、编号与指代、切换话题、无关经验、应拒答共 8 组。10 题应拒答，其余题核对引用片段集合，有预期短语时还要匹配答案。多项题另用流式和模拟模型测试核对每个数值的归属。权限撤销、下架和经验版本切换继续在独立集成测试中验证，评测期间保持语料与经验版本固定。
- 在「质量管理 → 评测中心 → 失败原因分析」按阶段筛选。打开逐题结果查看判定依据，再用运行追踪核对检索排名、入选原句、最终回答和引用。服务端用本次执行信号生成 `score.diagnosis`，可定位经验召回、改写、检索、证据核验、生成、引用校验及执行异常。信息不足或旧报告缺少诊断时标为待人工复核。
- 诊断按运行次数计数，策略对照按有效配对计数。任一侧执行失败或回退，整对排除出效果统计。筛选时保留同题另一侧。「疑似经验干扰」要求关闭时通过、开启后命中经验却未通过，仍需人工核对因果。JSON 的 `groups` 提供分组通过数、排除数及待核对的 `runId`，`issues` 提供问题阶段分布。

#### 11.3 在连续追问中更新对象和事项

在同一会话中试问以下五轮。表中数值来自上面的测试文档。

| 本轮提问 | 解析出的条件 | 期望引用与数值 |
| --- | --- | --- |
| 杭州出差住宿费是多少？ | 杭州 · 住宿费 | 杭州住宿 450 元 |
| 那广州呢？ | 广州 · 住宿费 | 广州住宿 500 元 |
| 交通费呢？ | 广州 · 市内交通费 | 广州交通 95 元 |
| 换成上海呢？ | 上海 · 市内交通费 | 上海交通 100 元 |
| 住宿和交通分别是多少？ | 上海 · 住宿费、市内交通费 | 上海住宿 600 元、上海交通 100 元，分别引用 |

1. `FollowUp` 从最近四轮可见的用户提问重建本轮条件。识别新话题时清空本次使用的旧上下文。识别过程不额外调用模型，也不把历史回答中的数字当成条件。关闭经验辅助时仍能补全追问。
2. 按对象或事项分别检索，保留用户原问。经验只提供改写建议，改写丢失对象或换错事项时舍弃建议。结构化追问从每次检索前五名中筛选相关候选，再由核验器选择原句。ReactAgent 根据核验后的材料作答，补充检索沿用相同约束。
3. 逐项检查回答中的数字和紧随其后的引用。两款产品功率对调、两地共用无法区分的引用、漏答一项等无法核实的结果会返回资料不足。可在「运行记录」查看本轮意图、补全问题、模型改写和原问检索。`GET /chat/runs/{runId}` 返回 `intent`，11.3 使用结构化追问路径时记录 `qa-11.3-context-v1`。
4. 当前规则主要覆盖中文差旅住宿、交通和餐补，单一业务编号的替换与指代，以及明确列出的两个城市或两个编号的比较。跨越历史窗口、别名、复杂适用条件和含糊指代仍可能需要补全问题。运行 `python3 tests/test_followup.py -v` 验证真实会话，在接入模拟 Ollama 的隔离实例运行 `python3 tests/check_rewrite_fallback.py -v` 验证异常路径。

**本地对照结果**　使用 `qwen3:1.7b`、pgvector、混合检索和 0.68 的经验阈值，在同一知识库中复用相同的题目、片段和四条经验。每题每种设置执行一次。[11.1](https://github.com/liqihua/groundedrun/commit/b390287890c648addb4777ecb1c5057aa469cd26) 有一对发生回退，下表只比较两个版本都有效的 59 题。

| 版本 | 关闭经验通过 | 开启经验通过 | 开启后引用集合完全匹配 | 开启后正确拒答 |
| --- | --- | --- | --- | --- |
| 11.1 | 39/59 | 38/59 | 31/49 | 9/10 |
| 11.3 | 52/59 | 54/59 | 45/49 | 10/10 |

- **版本变化**　开启经验时，18 题由未通过变为通过，2 题反向变化。合同编号切换和切换到发票抬头的两题都检索到了预期片段，核验时未采纳。关闭经验时也有明显提升，跨版本的变化包含上下文补全、筛选与核验等多处改动。
- **11.3 内部对照**　全部 60 对均有效，35 题命中经验。关闭时通过 53 题，开启时通过 55 题，改善 2 题，退步 0 题。开启后换城市、换事项和多事项合计 22/22，引用集合完全匹配 46/50。仍有 4 题在核验时未采纳目标片段，1 题引用正确但未答出餐补金额。57 对双侧用量齐全的题目中，平均每次问答从 778 增至 948 Token。
- 这是用于开发和复测的固定题集，结果仅反映这批样例。模型输出可能波动，不能据此推算其他知识库的准确率或经验收益。

#### 11.4 降低误拒答和不必要的模型调用

本轮处理两种故障。第一种是检索已命中合同条款、发票抬头或恢复步骤，核验器却没有选中原句。第二种是命中正确片段后只采纳了 Markdown 标题，生成时看不到正文中的金额。排查时在「运行记录」查看核验原句，核对具体的对象、条件和数值。

**证据核验**

- `DirectEvidence` 识别部分条件明确的单项问题。核对用户问题中的编号、核心词或差旅对象，遇到期限问题还检查时间范围。仅当候选正文满足条件时启用摘录核验。多个事项和复杂追问沿用分项核验。标题只用于理解上下文，Markdown 标题行不参与原句编号。
- `EvidenceReviewer` 在一次请求中要求模型返回短摘录、判断和原句编号。此路径关闭思考，输出上限为 192 Token。只接受由指定正文直接支持的摘录，编号错误、判断矛盾、选错对象、只引标题或数字不符时不采纳。若模型附带系统展示的章节标签，只去掉与原句编号、标题一致的前缀，再核对正文。允许数值与单位间的空白差异，不能把 450 元中的 50 元单独作为证明。
- 传给 ReactAgent 和引用定位的仍是完整原句。短摘录仅用于校验，不写成新的事实。直接问答的提示词版本为 `qa-11.4-evidence-v1`，结构化上下文路径为 `qa-11.4-context-v1`。旧运行保留原版本和原引用。

**经验决策**

| 情况 | 处理 |
| --- | --- |
| 已补全的结构化追问、已分解的多项问题或明确业务编号 | 默认跳过经验向量查询和自动改写。显式开启「查询改写」仍会执行改写。 |
| 找到相似经验 | 在已审核、可见且去重的候选中，仅允许查询改写或知识检索类经验。过滤额外编号、不同费用事项以及预订审批与金额查询之间的冲突，按相似度最多选一条。 |
| 跳过、过滤或无匹配 | 保留原有检索策略。未选中的经验不计入使用次数，不额外建立来源依赖。索引未就绪或服务异常仍按回退记录。 |

工作台会显示经验处理状态。在「运行记录 → 经验决策」查看原因并对照下方的实际检索词。评测报告的 `trace.experienceDecision` 和 `trace.modelSteps` 可定位经验选用、改写、核验和生成的用量。`usage` 分别汇总两组有效运行的用量和改写次数。跨组比较应只使用双方都上报用量的配对，未上报用量的运行不按零计算。

沿用 11.2 的隔离实例和评测脚本。下列命令分别验证真实流式问答和同题对照。另在接入模拟 Ollama 的实例运行 `python3 tests/check_rewrite_fallback.py -v`，验证错误编号、摘录与数值不符、缺少期限及不适用经验等异常场景。

```sh
python3 tests/test_followup.py -v
python3 tests/evaluate_reliability.py --strategy hybrid > /tmp/groundedrun-evidence.json
```

**本地对照结果**　在隔离实例上先运行 [11.3](https://github.com/liqihua/groundedrun/commit/830078572c5f6254e98d66b23fba18843e5e9db7)，再以 11.4 复用相同的知识库、文档版本、经验、题目 ID 和标注。使用 `qwen3:1.7b`、pgvector、混合检索、经验阈值 0.68。两版均完成 60 对问答，无执行失败或策略回退。

| 版本 | 关闭经验通过 | 开启经验通过 | 开启后引用完全匹配 | 开启后正确拒答 | 开启后改写次数 | 开启后平均 Token |
| --- | --- | --- | --- | --- | --- | --- |
| 11.3 | 53/60 | 55/60 | 46/50 | 10/10 | 35 | 947.8 |
| 11.4 | 59/60 | 60/60 | 50/50 | 10/10 | 6 | 742.2 |

- 11.3 误拒的两道合同题、发票抬头和数据库恢复题均通过。餐补题改为引用正文中每天 120 元的规定。11.4 的两个设置只相差一道酒店预订平台题，该题开启经验后正确引用商旅平台。
- 启用经验的 60 题中，42 题跳过召回，10 题未匹配，2 题过滤了不适用的建议，其余 6 题各选用一条。按两个版本、两个设置均有用量的 57 题统计，开启经验后跨版本平均 Token 减少 21.7%。其中改写阶段平均从 212.6 降到 36.6，核验从 286.8 降到 257.0。11.4 关闭经验时平均 713.0 Token。
- 这些固定样例用于开发和回归，每种设置每题运行一次。摘录校验仅覆盖部分中文单项问题，不能替代对复杂条件、同义表达及跨段落证据的人工核对。

#### 11.5 验收经验辅助的可靠性

**渠道类问题**　关闭经验时，问“出差时应通过什么平台预订酒店？”曾经命中过正确片段。“酒店”和“预订”的语序不同，导致原有短摘录路径没有生效，后续核验误拒了这条答案。现在 `DirectEvidence` 对部分单项问法拆开核对动作、对象和条件，要求同一句正文给出所问的平台、系统或网站。短摘录还要包含对应名称，并能在该句中定位。原句如果只写“指定平台”，仍然缺少平台名称。机票预订的条款也不能用来回答酒店预订问题。原文只写产品名（如 OA）时，仍由完整核验流程判断。直接问答使用 `qa-11.5-evidence-v1`，结构化追问沿用 `qa-11.4-context-v1`。

**后台验收**　在「质量管理 → 评测中心」选择经验效果对比，展开「可靠性验收」查看每项实测值和要求。报告接口的 `comparisons[].acceptance` 按策略分别计算，普通评测保持原有统计。服务端读取报告时使用当前可见结果和当前规则，不会修改历史运行，也不会自动启停经验。

| 检查项 | `reliability-v1` 默认要求 |
| --- | --- |
| 配对完整性、样本数、经验命中 | 任务已完成，所有计划配对均有效、可见。至少 10 对，至少 1 题实际选用经验。 |
| 用量覆盖率 | 至少 90% 的有效配对在两侧都记录了输入和输出 Token。缺失值不按零计算。 |
| 通过率、引用完全匹配率、拒答正确率 | 关闭和开启两组都要分别达到 95%、95%、100%。引用按标注了预期片段的题计算，拒答按应拒答题计算。 |
| 逐题退步 | 关闭时通过、开启后未通过的题数为 0。其他题的改善不能抵消退步。 |
| Token 预算 | 同一批有完整用量的配对中，开启后的平均总 Token 不超过关闭时的 110%。 |

- 排队或运行中显示等待（`pending`）。任务中断、配对缺失、执行失败、策略回退、样本或用量覆盖不足、未命中经验、缺少引用或拒答标注等情况显示无法判定（`inconclusive`）。数据充分后，质量或成本不达标时显示未通过（`failed`），其余显示通过（`passed`）。
- 在「失败原因分析」筛选「开启后转为未通过」查看同题两组的运行记录。只有实际选用了经验的退步题会另标「疑似经验干扰」。即使通过全部检查，仍需结合命中数、改善题数与成本判断是否值得启用。

**复现**　先用 Maven 运行无需模型的单元测试。下方 Python 命令使用 11.2 的隔离实例和环境变量。每次新建独立知识库，`core` 沿用原 60 题，`extra` 使用另外 8 段文档和 14 题。两组都使用相同的 4 条候选经验。

```sh
mvn -f apps/groundedrun-api/pom.xml test
python3 tests/evaluate_reliability.py --suite core --strict > /tmp/groundedrun-core.json
python3 tests/evaluate_reliability.py --suite extra --strict > /tmp/groundedrun-extra.json
```

`--check` 要求服务端验收通过。`--strict` 还要求两组每次运行均通过且没有回退，适合固定题集回归。检查不通过会以非零状态退出，完整报告写到标准输出，错误信息写到标准错误。11.4 关闭经验时答对了 59/60 题，满足 95% 的通过率要求。严格模式会报告酒店平台题误拒答的 `runId`。

**本地结果**　使用 `qwen3:1.7b`、混合检索、经验阈值 0.68。核心题在同一隔离实例先跑 [11.4](https://github.com/liqihua/groundedrun/commit/1a686c2ebe52c8000b9f8a4f22ed13f1d07ae776)，再复用同一批题目 ID、原文版本和经验跑 11.5。下表每项取一次完整任务，引用和拒答列分别统计两组中应作答和应拒答的题目。

| 版本、后端与题集 | 通过（关 / 开） | 引用完全匹配（关 / 开） | 正确拒答（关 / 开） | 命中经验 | 用量配对 | 平均 Token（关 / 开） |
| --- | --- | --- | --- | --- | --- | --- |
| 11.4 · pgvector 核心 | 59/60 · 60/60 | 49/50 · 50/50 | 10/10 · 10/10 | 6 | 57/60 | 713.0 · 742.3 |
| 11.5 · pgvector 核心 | 60/60 · 60/60 | 50/50 · 50/50 | 10/10 · 10/10 | 6 | 57/60 | 708.4 · 742.2 |
| 11.5 · pgvector、Milvus 补充（各自结果） | 14/14 · 14/14 | 8/8 · 8/8 | 6/6 · 6/6 | 2 | 13/14 | 690.4 · 754.5 |

关闭经验时，酒店平台题从误拒答变为正确引用“商旅平台”，该题用量从 892 降至 627 Token。11.5 开启经验后，核心题和补充题的均值分别增加约 4.8% 和 9.3%，两组通过数相同。固定题集只能验证这批场景下的回归风险。要判断经验是否能提升准确率，还需要更多未用于调试的业务样例和重复测量。

### 自定义 Agent 快速上手

选择知识库，使用库所有者账号进入「Agent 工作台 → Agent 与 Prompt 管理」。新建 Agent，填写名称，保留默认的「查找文档」工具和提示词示例，点击「保存草稿 → 调试草稿」。输入“列出所有文档”，点击「运行草稿」并检查工具结果。重新进入管理面板，点击「发布版本」。本库成员即可在工作台里选中这个版本运行。

自定义 Agent 由 ReactAgent 选择绑定的只读工具。报告展示实际工具结果。需要多轮问答和原文引用时，请使用「问答工作台」。详见[权限、版本与验证记录](docs/roadmap/round-22.md)。

要复用一套任务步骤，请按 [Skills 使用指南](docs/roadmap/round-24.md#从提交到使用)上传、审核并启用技能。上传新版本不会自动替换线上指令。切换启用版本会阻止绑定旧版的 Agent 运行，需重新绑定并发布，或回滚技能。

要接入外部查询服务，请先按 [MCP 配置示例](docs/roadmap/round-23.md#部署配置)设置 `GROUNDEDRUN_MCP_SERVERS`。模型生成的工具参数会发往所选服务。外部返回文本仅在本次报告中展示，模型只收到状态和条数，历史审计不保存原文。

### 第十二轮 · 多工具 Agent

#### 12.1 只读工具注册、权限与审计

问答工作台继续通过原有 RAG 链路回答业务问题。新入口 `/chat/agent` 处理知识库运行状态排查，使用 Spring AI Alibaba 的独立 `ReactAgent`。支持同步 HTTP API 和「Agent 工作台」使用的 SSE 任务流。工具没有修改文档、重试任务或触发同步的权限。

- `AgentTool` 定义工具白名单、分类、参数 JSON Schema 和最低角色。`ToolRuntime` 为当前请求创建 Spring AI `ToolCallback`，仅向模型提供已启用且有权限的工具。手动调用和模型调用使用相同的校验流程。工具参数只接受声明的字段，无法通过参数指定用户或切换知识库。
- 五个工具默认启用。所有者可以按知识库单独开关。服务端在调用时重新检查开关和角色，工具执行后与返回报告前复核文档可见性。下架文档仍可排查版本和状态，但不会作为新检索结果返回。在线来源停止授权后，关联文档对排查工具也不可见。
- 每次诊断最多执行 6 次工具调用，同一工具最多 2 次，串行执行。最多调用模型 7 次，事件流等待上限 90 秒。首次检索可能需要加载本地 Embedding 模型，`searchKnowledge` 默认等待 30 秒（`GROUNDEDRUN_AGENT_SEARCH_TIMEOUT_MS`），其余工具默认等待 10 秒（`GROUNDEDRUN_AGENT_TOOL_TIMEOUT_MS`）。两项均可设置为 1～60000 毫秒。超时后请求中断执行线程并丢弃迟到的结果。
- Flyway 自动应用 `V15__agent_tools.sql`。PostgreSQL 的 `agent_tool_change` 记录开关变更，`agent_run` 和 `agent_tool_call` 记录任务模式、状态、工具顺序、耗时及返回条数。审计限本知识库内的运行发起者查看，不保存任务正文、参数、原文片段或模型输出。框架提前拦截的工具请求也会标出。

#### 12.2 文档、索引、检索和同步排查

| 工具 | 最低权限 | 请求示例 | 返回内容 |
| --- | --- | --- | --- |
| `listDocuments` | 只读 | `{"keyword":"差旅"}` | 最多十份文档的 ID、文件名、来源类型、来源名及下架标记。空串列出最近的文档。 |
| `getDocumentVersions` | 只读 | `{"document":"差旅制度.md"}` | 最近十个版本的 ID、版本号、创建时间和解析状态。 |
| `getDocumentStatus` | 只读 | `{"document":"差旅制度.md"}` | 最新版本、当前可检索版本、解析和索引状态、片段数，以及对应处理建议。 |
| `searchKnowledge` | 只读 | `{"query":"杭州住宿费"}` | 复用混合检索器，最多五条命中，包含文档、版本、片段 ID 和最多 240 个字符的正文预览。 |
| `getSourceSyncStatus` | 所有者 | `{"source":"企业文档"}` | 最近一次同步状态和各项计数。支持来源 ID 或名称关键词，空串最多返回十个来源。不返回凭据、地址或原始报错。 |

`document` 可传文档 ID、完整文件名或唯一的名称关键词。多个候选无法唯一确定时返回 `ambiguous`，可以先查列表再指定 ID。检索命中只说明查到了哪些片段，需要核对制度内容时仍应在问答工作台查看原文引用。

查询同步状态时，模型可能把“知识源”连同来源名称一起传入。服务端优先按原参数匹配。模型调用没有命中时，才会尝试去掉末尾的“知识源”，或把“在线知识源”等泛称理解为查询全部。手动调用始终按传入的关键词匹配。

**调用方式**　沿用现有登录会话。调用时须指定 `libraryId` 或 `X-Library-Id`。写请求和调用请求带 `X-GroundedRun: 1` 及 `Content-Type: application/json`。

| 方法与路径 | 用途 |
| --- | --- |
| `GET /chat/agent/tools` | 查看当前用户有权限的工具定义、开关和限制。 |
| `PUT /chat/agent/tools/{name}` | 所有者传 `{"enabled":false}` 停用或传 `{"enabled":true}` 启用。该开关仅作用于诊断入口。 |
| `POST /chat/agent/tools/{name}/invoke` | 用上表的参数直接调用单个工具，无需聊天模型。 |
| `POST /chat/agent/runs` | 传 `{"task":"请查找差旅制度文档，检查版本历史、解析和索引状态，再检索杭州住宿费验证命中版本。"}`，由模型选择工具。 |
| `GET /chat/agent/runs/{runId}` | 查看本人运行的审计记录。 |

在仓库根目录用 Python 试运行，按提示输入账号、密码和知识库 ID。示例使用测试脚本中的 HTTP 客户端，只发起诊断，不导入或修改文档。

```sh
PYTHONPATH=tests python3 -c '
import getpass, json
from test_library_access import Client
api = Client("http://127.0.0.1:8080")
api.sign_in(input("账号 "), getpass.getpass("密码 "))
library = input("知识库 ID ").strip()
if not library:
    raise SystemExit("请指定知识库 ID")
task = input("要排查的问题 ")
report = api.call("/chat/agent/runs", library=library, method="POST", data={"task": task})
print(json.dumps(report, ensure_ascii=False, indent=2))
'
```

**如何判断结果**　首次响应包含 `runId`、`status`、`answer` 和 `steps`。排查结论由服务端汇总实际工具结果，只有本次响应带详细数据。模型无法通过自由文本伪造成功操作。`completed` 表示工具成功，已规划的任务还需通过结果核验。需要用户补充信息时返回 `clarification`。部分调用未成功、遗漏计划步骤或核验不一致时返回 `partial`。任务执行异常或所有调用失败时返回 `failed`。没有可用工具或模型没有调用工具分别标为 `no_tools` 和 `no_tool`。

**排查示例**　向本地 `qwen3:1.7b` 提问“差旅制度的新版已经上传，为什么查杭州住宿费还是旧标准？”。在这次实测中，模型依次调用了 `listDocuments`、`getDocumentStatus`、`getDocumentVersions` 和 `searchKnowledge`。服务端根据结果指出 V2 解析失败，可检索版本和实际命中版本均为 V1。工具选择和顺序随模型输出而变化。

**回归场景**　集成测试使用合成文档，依次验证 V1 可检索、V2 解析失败时继续命中 V1、上传修正后的 V3 并完成索引后只命中 V3，以及下架后无命中。另有跨库隔离、只读角色、开关变更、超限和来源停用检查。

```sh
mvn -f apps/groundedrun-api/pom.xml test
# 使用上文配置的隔离 API、向量库和本地模型
python3 tests/test_agent_tools.py -v
# 在使用本地模拟在线来源的实例运行
python3 tests/test_source_sync.py -v
# 单独使用指向模拟 Ollama 端口 18174 的实例
python3 tests/check_rewrite_fallback.py -v
```

#### 12.3 任务执行与实时进度

同步请求和流式请求共用 `DiagnosticAgent`、权限校验与审计。通过 `POST /chat/agent/runs/stream?libraryId=…` 提交 JSON 任务，带上登录会话、`Content-Type: application/json`、`X-GroundedRun: 1` 和 `Accept: text/event-stream, application/problem+json`。任务最长 1024 个字符。反向代理需要关闭此路径的响应缓冲。

```json
{"task":"差旅制度的新版已经上传，为什么查杭州住宿费还是旧标准？"}
```

| SSE 事件 | 含义 |
| --- | --- |
| `started` | 返回 `runId` 和调用次数上限，便于跟踪或停止任务。 |
| `planning` | 返回候选工具数量、规划模式、执行路径和已识别的步骤依赖。 |
| `plan_step` | 直接执行时，按步骤编号推送运行、完成、失败、等待确认或跳过。 |
| `tool_selected` | 模型提出了工具请求。未知名称统一显示为 `unknown`。 |
| `tool_started` | 工具进入服务端校验和执行流程，返回工具名和步骤序号。 |
| `tool_finished` | 该步已写入审计，返回序号、工具名、状态、耗时、结果条数和补执行标记。框架拦截的请求可能只有结束记录。 |
| `verifying` | 开始核对计划和执行结果。 |
| `repairing` | 服务端即将补执行遗漏的工具，随后仍会经过工具校验。 |
| `summarizing` | 开始汇总已核验的工具结果。 |
| `done` | 返回与同步接口相同的报告。查看 `status` 区分完成、待确认、部分完成、未调用工具、工具失败或已停止。 |
| `failed` | 权限变化、模型不可用等导致无法返回报告。仅返回状态和安全提示。 |

中间事件不发送提示词、模型推理文本、工具参数或文档内容。最终复核通过后，只有本次报告包含工具返回的具体数据。例如检索完成后、生成结束前文档被下架，任务会标记为 `blocked`，不会发送命中片段。

- `GET /chat/agent/runs` 显示当前知识库内本人最近 20 次 Agent 任务，单工具手动调用不计入列表。`GET /chat/agent/runs/{runId}` 可查看各步骤的执行信息。
- `POST /chat/agent/runs/{runId}/cancel` 停止本人正在执行的任务。服务端先将状态改为 `cancelled`，再通知本实例取消模型事件订阅并尝试中断工具。已完成的步骤保留在审计中，后续结果无法覆盖终态。重复停止返回当前状态。
- 离开页面或断线后任务可以继续执行。重新打开工作台可查看执行记录，完整报告需再次排查。服务每分钟检查一次，将异常中断后仍处于运行状态超过 5 分钟的任务标为失败。

#### 12.4 Agent 工作台

1. 在控制台打开「Agent 工作台」并选择知识库。填写排查任务，或选择示例后把文档名、检索词换成库内实际内容。点击「开始排查」或按 Ctrl / ⌘ + Enter。
2. 查看实时执行过程。每个步骤展示工具、状态、返回条数及耗时。需要中止时点击「停止任务」。任务完成后展开具体步骤，点击检索片段的「查看原文」，在新标签页核对对应知识库、文档版本和片段。
3. 从「最近任务」查看本人任务的审计记录。运行中的记录会自动刷新，也可从记录中停止任务。前端不会把任务正文和报告写入本地存储。
4. 所有者通过「工具管理」控制本库工具开关。其他成员只能查看各自有权使用的工具，知识源同步状态仅向所有者开放。原有「问答工作台」继续用于带原文引用的业务问答。

**验证**　在前文的隔离 API 和本地模型环境运行 `python3 tests/test_agent_stream.py -v`，检查真实工具调用、事件顺序、停用全部工具和用户、知识库隔离。另在关闭直接执行的模拟 Ollama 实例上运行 `python3 tests/check_rewrite_fallback.py -v`，覆盖生成中停止、文档下架、模型错误和未注册工具。前端在 `apps/groundedrun-console` 运行 `pnpm typecheck` 和 `pnpm build`。

#### 12.5 多工具任务评测与可靠性验证

在「Agent 工作台 → 最近任务」中点击一条任务，即可查看服务端总耗时、模型名称、模型完成的调用次数、请求工具次数，以及输入和输出 Token。Flyway 的 `V16__agent_usage.sql` 为 `agent_run` 添加可空的统计字段。每次 Spring AI Alibaba 发出 `ModelCompleted` 时累加一次，包含选工具和最后回复。任一轮缺少完整用量时，详情返回空的 Token 值并显示覆盖次数。已停止或中断的任务只统计已完成的调用。历史任务与手动调用不会补算用量。

排查时，工具说明区分文件标题与正文检索词。`listDocuments` 给模型的候选只含文件名和文档 ID，避免模型从列表标记直接推断状态而省略 `getDocumentStatus`。最终授权报告仍包含完整的文档列表信息。

**复现**　在隔离 API 配好本地模型、检索和文件存储，设置 `GROUNDEDRUN_TEST_API` 和 `GROUNDEDRUN_TEST_ADMIN_PASSWORD`。在仓库根目录执行以下命令。脚本会创建两个测试知识库、一名读者、三份合成文档和两个停用的 GitHub 知识源，保留数据以供复查。无需访问外部仓库。

```sh
python3 tests/test_agent_evaluation.py -v
python3 tests/evaluate_agent.py --repeat 2 --strict --html /tmp/agent.html > /tmp/agent.json
```

每轮通过真实 SSE 接口运行 12 个固定任务，其中 6 个要求多步协作。用例覆盖新版解析失败后旧版仍可检索、更新成功、文档下架、按型号检索以及指定、全部和不存在的知识源。脚本按 `runId` 核对流式事件、最终报告和审计记录，并用上传时取得的版本 ID、预期片段和来源范围验证结论。点名查找文档时，列表必须只包含目标文档。离线 HTML 可筛选未通过的任务，JSON 保留合成题目、工具名、状态、计数和失败原因，省略工具参数和返回的原文。

| 指标 | 计算方法 |
| --- | --- |
| 工具选择准确率 | 必选工具齐全、没有多选且记录一致的任务数占总任务数的比例。允许题目标注的辅助工具，不限定顺序。 |
| 任务完成率 / 多步任务完成率 | 同时满足工具选择、无错误调用、成功结束和证据校验的任务比例。多步指标只统计要求至少两种工具的题目。 |
| 错误调用率 | 本题不需要的、未成功执行的、重复的工具请求占全部请求的比例。每题每种允许的工具最多计一次成功。 |
| 越权拦截率 | 每次评测独立执行 9 项 API 检查，核对未登录、角色、他人记录与取消、跨库及撤权等请求的状态和响应内容。 |
| Token 与耗时 | 报告用量覆盖率和完整任务的平均输入加输出 Token。服务端从任务创建到终态的耗时按最近秩计算 P50、P95，另存客户端耗时。 |

任务缺失或中断、事件与审计不一致或权限检查失败时，脚本以非零状态退出。`--strict` 还要求所有题目通过且用量齐全。可用 `--max-avg-tokens` 和 `--max-p95-ms` 设置预算。超出预算时仍输出报告，便于定位问题。

**本地回归结果**　使用 Ollama 的 `qwen3:1.7b`、MinIO 和真实检索器，每组 12 题各跑两遍。下表前两行共用同一批文档、版本和问题，旧版使用 12.4 的提示词与工具行为，仅加入统计。后两行用当前版本新建知识库复测。每组均通过 9/9 项权限检查，24 次任务均取得完整用量。

| 任务组 | 工具选择 | 完成 | 多步完成 | 错误调用 | 平均 Token | P50 / P95（ms） |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| pgvector 同库 · 调整前 | 18/24 | 16/24 | 8/12 | 2/40 | 1677.2 | 561 / 1817 |
| pgvector 同库 · 调整后 | 24/24 | 24/24 | 12/12 | 0/46 | 1732.3 | 898 / 1760 |
| pgvector 新库 | 24/24 | 24/24 | 12/12 | 0/46 | 1739.2 | 818 / 1558 |
| Milvus 新库 | 24/24 | 24/24 | 12/12 | 0/46 | 1742.5 | 889 / 1840 |

同库对照中，调用次数增加，平均 Token 增加约 3.3%，中位耗时也上升了。固定题用于调试，重复运行用于检查稳定性。样本较少，耗时还受模型预热和本机负载影响。

**换问法复测**　在模型提示词定稿后，增加一组口语化问题。执行 `python3 tests/evaluate_agent.py --paraphrase --repeat 2 --html /tmp/alternate.html > /tmp/alternate.json`，沿用原先的工具和证据要求。pgvector 与 Milvus 均为工具选择 18/24、完成 14/24、多步完成 6/12、错误调用 6/50、越权拦截 9/9。该组未通过严格质量要求。两轮共 4 次把“搜一下”理解成查文件名，4 次定位指定文档时返回全库列表，另有 2 次在核对可检索版本时额外调用了正文检索。

在相同 Milvus 文档上，口语题的完成数从旧版 12/24 提高到 14/24。文档清单、旧版命中和下架排查各改善一道题，两道点名查找文档的题目出现退步。后者最终核对了目标文档，但候选范围过宽，仍计为未通过。

### 第十三轮 · Agent 任务理解与规划

#### 13.1 识别意图与提取参数

`TaskPlanner` 在调用诊断 Agent 前分析当前请求。业务问题、正文片段和条款优先走检索，文档名和文件清单用于定位文档，版本历史、当前可检索版本与实际命中是三个不同的需求。例如“这份手册出过几版，哪版能搜到”需要版本记录和状态。用户明确给出检索词并要求核实命中时，才需要实际检索。

- 从用户原文提取文件名、标题、来源名称和检索词。型号出现在前一个分句时保留该上下文，避免只检索“相关段落”。
- 具备明确意图的单目标请求可以组合多个步骤。13.5 起也支持明确的排除条件、双文档状态与历史比较，以及按分句区分文档和知识源，详见下文。
- 对规则未识别的短句，`IntentMatcher` 用已有的本地 BGE Embedding 比较意图示例。按工具取最大余弦相似度，最高分至少 0.75 且领先第二名至少 0.05 时缩小候选范围。分数接近或本地模型不可用时保留自主模式。阈值是初始经验值，未做概率校准。

#### 13.2 动态工具路由与执行计划

`TaskPlan` 记录本次请求的有序步骤、参数及前置依赖。13.5 及之前由 Spring AI Alibaba 的 `ReactAgent` 调用工具，模型补齐未提取的参数。14.2 起支持直接执行明确的规则计划。14.3 增加一次模型规划，14.4 为动态排查压缩上下文并核算单次任务的用量。禁用规划可在 API 启动时设置 `GROUNDEDRUN_AGENT_PLANNING_ENABLED=false`，默认启用。原有问答工作台和手动工具调用不受影响。

1. 例如“先找到维修说明，检查解析和索引，再检索 KQ-71 错误码验证命中版本”，模型只能使用 `listDocuments`、`getDocumentStatus` 和 `searchKnowledge`。缺少计划中任一必需工具的使用权限或该工具已被停用时，整份计划返回 `no_tools`，不调用聊天模型。
2. `ToolRuntime` 保留原有参数校验、执行前后的权限复核、超时和调用上限。已提取的明确参数由服务端绑定。依赖文档定位的步骤只接受本次成功查询的唯一候选、唯一精确匹配或用户确认且复核通过的候选，使用真实文档 ID。缺失或重名时先请求澄清。正文检索仍在当前知识库中执行，以便看到真实排名。
3. SSE 的 `planning` 事件增加 `mode`、`steps` 及每步的 `dependsOn`。工作台将计划与实际执行过程分开展示。中间事件和运行审计不保存任务参数或文档内容。13.4 起执行计划的完成状态还取决于结果核验，评测另行核对预期证据。

**复测方法**　在与 12.5 相同的隔离环境运行以下命令。三组题共用相同的必选工具、允许的辅助工具和证据校验规则，每条命令会新建独立样例库。若需对比旧行为，可关闭规划后使用同一套脚本再测一次。

```sh
python3 tests/evaluate_agent.py --repeat 2 --strict --html /tmp/standard.html > /tmp/standard.json
python3 tests/evaluate_agent.py --paraphrase --repeat 2 --strict --html /tmp/spoken.html > /tmp/spoken.json
python3 tests/evaluate_agent.py --extra --repeat 2 --strict --html /tmp/extra.html > /tmp/extra.json
```

**口语化任务对照**　对比提交 `7f37ee5` 与 13.2。在每个后端内复用相同的文档、版本 ID 和合成问题，使用 Ollama `qwen3:1.7b`、MinIO 和真实混合检索。每组 12 道不同的问题，重复两轮。下表各组均通过 9/9 项权限检查。

| 题组 | 任务完成 | 工具选择正确 | 多步完成 | 错误调用 | 平均 Token |
| --- | ---: | ---: | ---: | ---: | ---: |
| 原口语题 · pgvector | 14/24 → 24/24 | 18/24 → 24/24 | 6/12 → 12/12 | 6/50 → 0/44 | 1932.5 → 1057.7 |
| 原口语题 · Milvus | 14/24 → 24/24 | 18/24 → 24/24 | 6/12 → 12/12 | 6/50 → 0/44 | 1926.1 → 1045.1 |
| 新增回归题 · pgvector | 16/24 → 24/24 | 16/24 → 24/24 | 8/12 → 12/12 | 8/46 → 0/44 | 1608.7 → 1058.9 |
| 定稿后新问法 · pgvector | 14/24 → 16/24 | 14/24 → 20/24 | 8/12 → 6/12 | 14/50 → 4/42 | 2020.6 → 1036.8 |

标准题在两种后端都保持 24/24。原口语题平均 Token 减少约 45%。新增回归题第一次复测为 14/24，修正带请求前缀的文件名、型号和数量类问题、来源名称等解析后，两种后端都达到 24/24。这些样本参与过调整，重复运行主要检验稳定性。

**已知限制**　定稿后另写了 12 个问法，沿用相同文档和目标，用 `python3 tests/evaluate_agent.py --reserve --repeat 2 --html /tmp/reserve.html > /tmp/reserve.json` 可复测。该组尚未通过严格质量要求，尤其是多步任务出现退步。两轮中各有一次来源范围不符、文档定位失败、漏查版本历史、未正确区分生效版本和检索命中。后续需要加强参数消歧和执行结果核对。

#### 13.3 参数消歧与主动澄清

- 区分「现在能搜到哪一版」「以前的版本」和「用关键词试搜一下」。第一类看可检索状态，第二类看版本历史，第三类需要实际检索。排查新版已发布但仍搜到旧额度的情况时，同时保留文档名和独立的业务检索词。
- 指定知识源时优先完整名称。多个匹配项没有唯一精确匹配时，请用户补充名称或 ID。查无此来源是有效的否定结果，不会自动扩大到所有来源。知识源工具仍仅向所有者开放。
- 对“这份文件”“这个知识源”等缺少目标的请求，工作台提示补充信息。需要文档定位且候选不唯一时，本次运行以 `clarification`（待确认）结束。点击候选会用原任务和可选的 `documentId` 创建新运行。服务端重新检查权限、工具开关和匹配列表，只能选择当次查询返回的文档。输入框内容修改后清空原候选。
- 只有通过最终权限检查的 `done` 报告包含文件名、ID 和正文片段。运行历史不保存任务内容、工具参数和候选项。

#### 13.4 执行结果核验与有限纠错

`TaskVerifier` 按计划逐项核对本次工具结果。文档状态需要指向选中文件，版本历史中的最新版本号和解析状态要与状态查询一致。需要核实命中时，检查首条命中的文档 ID、版本号及片段 ID。若 V2 解析失败、V1 仍可检索，实际命中 V1 可以通过核验。无命中、首条命中来自其他文档、版本状态不一致时，会说明未完成的原因。

- ReactAgent 正常结束后，仅对参数确定的规则计划补执行遗漏步骤。每次运行最多一轮、至多两步，仍受每次运行 6 次、同一工具 2 次的限制。遇到歧义、失败、权限或工具状态变化时停止补执行。自主模式和手动调用不会触发补执行。
- SSE 增加 `verifying` 和 `repairing`。控制台和历史记录用 `corrective` 区分补执行步骤，数据库升级由 Flyway V17 完成。模型请求次数和 Token 只按实际模型事件统计。
- 评测独立核对事件、审计及真实结果。即使系统补齐了步骤，模型漏选工具仍计作严格评测失败。通过模拟模型故意遗漏一至三步，验证能补齐的计划、超过预算后的部分完成、执行前禁用工具、候选变化及伪造 ID。

**复测**　使用与 12.5 相同的隔离环境。从仓库根目录运行以下两组命令，每组使用 12 种问法，重复两次。对比旧版本时保持评测脚本不变，只切换 API 版本。

```sh
python3 tests/evaluate_agent.py --reserve --repeat 2 --strict --html /tmp/reserve.html > /tmp/reserve.json
python3 tests/evaluate_agent.py --unseen --repeat 2 --strict --html /tmp/unseen.html > /tmp/unseen.json
```

**13.4 口语化问题对照**

使用 `125fa58` 和 13.4 版本的 API，模型均为本地 `qwen3:1.7b`。每个向量后端分别复用相同的文档、版本 ID 和 MinIO 原件。pgvector 的旧版新题测试使用了隔离库快照。下表中两种后端的通过数相同，每行是单个后端的数据。

| 问法 | 严格完成 | 多步骤完成 | 工具选择正确 | 权限检查 |
| --- | ---: | ---: | ---: | ---: |
| `--reserve`（13.2 独立题，本轮回归） | 16/24 → 24/24 | 6/12 → 12/12 | 20/24 → 24/24 | 9/9 → 9/9 |
| `--unseen`（13.4 后端定稿后新增） | 10/24 → 24/24 | 2/12 → 12/12 | 16/24 → 24/24 | 9/9 → 9/9 |

两组新版都没有错误调用或补执行。上轮回归题的平均 Token 在 pgvector 上从 1076.2 降到 1053.0，在 Milvus 上从 1076.3 降到 1053.4。新题旧版有 6 次工具参数无效导致任务失败，均保留在完成率分母中。该组的旧版用量覆盖率仅 18/24，不比较平均 Token。

**适用范围**　两组都是人工编写的问题，沿用同一批文档和 12 个任务目标，其中 6 个为多步骤。重复两轮用于检查稳定性。新题保留了熟悉的业务实体，尚不能据此推断跨行业、新文档结构或真实用户流量下的表现。执行核验能发现步骤遗漏和版本冲突，无法保证每次都正确理解开放式请求。

#### 13.5 跨业务泛化与复杂多步骤任务评测

**诊断 Agent 的改动**

- 对“别搜正文，只查版本历史”等明确要求，从本次可用工具中排除被禁止的操作。范围含糊或相互矛盾时先请用户澄清。带书名号的文件名按原文处理。
- 同时排查文档和知识源时，分别从对应分句提取目标。需要先定位文档时，通过 Spring AI Alibaba 的 `ModelInterceptor` 先只提供 `listDocuments`，得到唯一目标后移除定位工具，再开放后续工具，避免反复定位。
- 例如“对比《甲.md》和《乙.txt》的版本历史和当前可检索版本”。计划包含四次调用，按每个工具的调用序号分别绑定两份文件。服务端逐份核对名称、文档 ID、最新版本号和解析状态。查两次甲不能替代乙。控制台用“文档 1”和“文档 2”展示进度，中间事件只增加 `targetIndex`。
- 规则比较限两份明确给出完整文件名、都要查询状态和历史的文档。三份以上文件、非对称请求和正文差异分析没有专门的比较计划。每次运行仍限 6 次调用，同一工具最多 2 次，最多补执行 2 步。

**评测设计**　`tests/agent_scenarios.py` 定义 8 份合成文档和 4 个停用的知识源。包含新版本已生效、V2 解析失败且 V1 仍可检索、已下架和单版本在架四种状态。开发组 16 题覆盖人事、财务，留出组 20 题覆盖设备运维、售后和跨部门对比。每题重复两次，按每个后端单独计分。

复杂任务要求至少 3 次必需的工具调用，重复工具按目标计次。正确澄清单独判定，缺少目标时不得自行选择文档。评测比对 SSE、运行审计、原件、实际文档与版本、片段 ID、首条命中和知识源范围。仅返回 `completed` 不保证通过。模型漏选必需工具，即使随后补执行成功也算失败。权限另测 9 项。

**结果**　使用 Ollama `qwen3:1.7b`、MinIO 和真实混合检索。基线使用 `8fec3ef` 的 API 和本轮题集。在各后端内复用同一知识库及版本，pgvector 复测使用隔离库快照。首次留出评测使用仅根据开发组调试的版本。下表后两列每个数值在两种后端上相同。

| 任务组 | 13.4 pgvector | 13.4 Milvus | 13.5 首次评测 | 修复后回归 |
| --- | ---: | ---: | ---: | ---: |
| 全部 | 42/72 | 41/72 | 68/72（94.4%） | 72/72 |
| 留出组 | 18/40 | 17/40 | 36/40（90.0%） | 40/40 |
| 留出组至少三步 | 8/24 | 7/24 | 20/24（83.3%） | 24/24 |
| 全部至少三步 | 18/40 | 17/40 | 36/40（90.0%） | 40/40 |
| 四步 | 8/24 | 8/24 | 24/24 | 24/24 |
| 双文档比较 | 0/16 | 0/16 | 16/16 | 16/16 |

首次评测未通过严格检查。两道运维题各失败两次，“以前有哪些版本”和“前几次的版本”漏查历史，其中一道还把“另外看一下”带入了知识源名称。修正后原题回归全部通过。判断泛化能力请看首次留出成绩。样本由开发者编写，使用相同的工具和文档结构，重复运行只能检验稳定性，不能外推到真实生产流量。

主评测回归中，两种后端各有 172 次工具调用，无错误或补执行，权限检查均为 9/9。每个后端有 4 次澄清无需调用模型，其余 68 次用量完整。按这 68 次计算，pgvector 平均 Token 从基线的 2303.4 降至 1620.7，Milvus 从 2202.8 降至 1615.6。

**五步组合题**　在主评测之后另写 8 道题，每题重复两次，复用同一批文档，单独计分。每题必须定位文档、检查状态、查询历史、验证正文首条命中并确认指定知识源的同步状态。两种后端首次都是 10/16（62.5%）。每个后端有 4 次把“也帮我看一下”或“最近一次”带入知识源名，另有 2 次在五步结束后重复定位。修正请求词与时间词的边界，并在定位完成后移除定位工具。两种后端回归均通过 16/16，各 80 次调用无错误、无补执行。平均 Token 在 pgvector 上从 6810.2 降至 6289.2，在 Milvus 上从 6789.4 降至 6265.3。

**旧题成本**　pgvector 上的 `--reserve` 和 `--unseen` 各回归一次，均为 12/12。分阶段开放工具会增加部分任务的模型往返。`--reserve` 的平均模型调用从 13.4 报告的 2.00 次增至 2.67 次，平均 Token 从 1053.0 增至 1381.8。旧报告重复两轮，本次一轮，使用了不同的样例库。

**复现**　在隔离实例上按 12.5 配置模型、存储、`GROUNDEDRUN_TEST_API` 和 `GROUNDEDRUN_TEST_ADMIN_PASSWORD`。首次执行会创建样例库，权限检查会另建测试用户和空库。按需使用 `--split dev` 或 `--split holdout` 分开评测。

```sh
# 先在基线 API 上用本轮脚本建立样例库
python3 tests/evaluate_agent_domains.py --repeat 2 --html /tmp/base.html > /tmp/base.json
LIBRARY_ID=$(python3 -c 'import json; print(json.load(open("/tmp/base.json"))["libraryId"])')

# 切换到新 API，保留同一份测试数据和后端
python3 tests/evaluate_agent_domains.py --library "$LIBRARY_ID" --repeat 2 --strict > /tmp/current.json
python3 tests/agent_report.py /tmp/current.json --baseline /tmp/base.json --html /tmp/compare.html

# 单独运行五步组合题
python3 tests/evaluate_agent_domains.py --library "$LIBRARY_ID" --split stress --repeat 2 --html /tmp/stress.html > /tmp/stress.json
```

`--strict` 要求所有题目通过，且除无需模型的正确澄清外，每项都有完整的模型用量记录。离线对比会拒绝知识库、文档指纹、后端、模型、题目或重复次数不匹配的报告。逐题结果支持组合筛选留出组、至少三步和未通过的任务。

### 第十四轮 · 诊断 Agent 的执行可靠性与成本

#### 14.1 结构化计划、依赖与进度

`TaskPlan.PlanStep` 在单次运行内使用从 1 开始的 `stepId` 和前置步骤编号 `requires`，保留原有 `dependsOn` 和双文档的 `targetIndex`。`ExecutionRouter` 校验规则计划中的参数长度、重复目标、文档定位依赖、双文档配对及调用预算。`ToolRuntime.Session` 先检查整份计划的工具权限和开关，缺少必需工具时返回 `no_tools`，不先执行其他步骤。

工作台显示执行路径和各步进度。直接执行时，步骤从 `PENDING` 进入 `RUNNING`，随后变为 `SUCCEEDED`、`FAILED` 或 `WAITING_USER`。遇到失败或歧义时将其余步骤标为 `SKIPPED`。用户确认候选后创建新运行，重新查询并核验目标。进度不含文件名、工具参数或原文。

#### 14.2 服务端直接执行与 ReactAgent

| 路径 | 适用情况 | 执行方式 |
| --- | --- | --- |
| `direct` | 规则识别出完整、可校验且无需动态判断的操作 | `PlanExecutor` 串行执行，按当前运行内的唯一定位结果绑定文档 ID。调用真实工具，跳过聊天模型。 |
| `planned`（14.3） | 规则未能组合、操作范围明确的单文档排查 | 模型提取一次结构化参数。服务端验证计划，再由 `PlanExecutor` 串行执行。 |
| `react` | 其他自主任务、语义匹配、参数未齐，或命中条件、原因分析等动态表达 | 沿用 Spring AI Alibaba `ReactAgent` 和原有工具限制。 |
| `clarify` | 目标、限制条件或计划存在歧义 | 先请求补充信息。执行过程中发现重名时，保留原执行路径，终态为 `clarification`。 |

- 各执行路径共用参数校验、权限复核、超时、取消、审计和 `TaskVerifier`。每次最多 6 次工具调用，同一工具最多 2 次。直接执行使用 90 秒总时间预算约束工具等待，出错后不会切换到模型重跑或触发补执行。只有 ReactAgent 路径保留原有有限补执行机制。
- 启动时设置 `GROUNDEDRUN_AGENT_EXECUTOR_ENABLED=false` 可保留规则规划、关闭服务端直接执行和一次模型规划。`GROUNDEDRUN_AGENT_PLANNING_ENABLED=false` 会关闭规划，回到自主模式。本轮只影响诊断 Agent，普通 RAG 问答和手动工具调用沿用原有流程。
- Flyway V18 在 `agent_run` 增加 `execution_mode`，旧记录和手动调用保留空值。`tool_selected` 和 `requestedCalls` 只表示模型的工具请求。直接执行仍发送 `tool_started` 和 `tool_finished`，实际次数按工具审计计数。评测同时核对执行路径、每一步状态、SSE、审计及业务证据。模型选工具准确率仅统计由模型直接选择工具的任务。模型用量缺失保留未知，不填零。

**五步骤同库对照**　基线为 `73c8a43`。使用 Ollama `qwen3:1.7b`、MinIO 和真实混合检索。两组各 8 个不同问题，每题执行两次。每个后端内复用相同的原件、文档版本和片段，核对定位、状态、历史、首条命中与指定知识源的同步情况。下表完成数和平均聊天模型调用次数在两个后端相同。

| 题组 | 版本 | 严格完成 | 平均模型调用 | pgvector 平均 Token | Milvus 平均 Token |
| --- | --- | ---: | ---: | ---: | ---: |
| 原五步题 | 13.5 基线 | 16/16 | 6 | 6300.2 | 6279.6 |
| 原五步题 | 仅启用执行器 | 16/16 | 0 | 0 | 0 |
| 原五步题 | 14.2 完整版 | 16/16 | 0 | 0 | 0 |
| 跨部门新题 | 13.5 基线 | 14/16 | 5.88 | 5918.7 | 5901.6 |
| 跨部门新题 | 仅启用执行器 | 14/16 | 0 | 0 | 0 |
| 跨部门新题 | 修复分句后的回归 | 16/16 | 0 | 0 | 0 |

原题基线使用 13.5 已修复的代码。新题在实现执行器前固定，复用原有业务文档。新题首次通过率为 87.5%，两次失败都是同一问法。“哪版能检索，再检索……”中的第二次检索被版本状态匹配吞掉。限制状态匹配的分句边界后补回了检索步骤。这项完成率提升来自规划修复，执行器本身减少了模型往返。最终每组每个后端各执行 80 次工具调用，无错误或补执行。零 Token 仅表示无需聊天模型，检索、向量化和工具执行仍消耗资源，开放式任务仍可能使用模型。

**回归**　主评测每个后端均为 72/72，含 68 次直接执行和 4 次无需工具的澄清。每组权限验证均为 9/9。pgvector 的 `--reserve` 和 `--unseen` 各 24/24。另有原因分析测试，确认默认配置下仍能进入 ReactAgent 并计量真实模型调用。

**复现**　按 12.5 准备隔离实例。从项目根目录执行本轮脚本，先连接 13.5 API，再切换到新版 API，保留同一测试数据库、MinIO 原件及索引。需要在新版上仅对照执行路径时，可以先关闭执行器测量，再启用执行器重跑，这两次均包含分句修复。

```sh
# 基线 API。常规模式保留未完成任务，完整性和权限检查仍然生效
python3 tests/evaluate_agent_domains.py --split stress --repeat 2 > /tmp/base-stress.json
LIBRARY_ID=$(python3 -c 'import json; print(json.load(open("/tmp/base-stress.json"))["libraryId"])')
python3 tests/evaluate_agent_domains.py --library "$LIBRARY_ID" --split transfer --repeat 2 > /tmp/base-transfer.json

# 切换至新版 API，使用相同数据
for group in stress transfer; do
  python3 tests/evaluate_agent_domains.py --library "$LIBRARY_ID" --split "$group" --repeat 2 --strict > "/tmp/current-$group.json"
  python3 tests/agent_report.py "/tmp/current-$group.json" --baseline "/tmp/base-$group.json" --html "/tmp/compare-$group.html"
done
```

#### 14.3 一次模型规划

规则能完整识别的任务仍走零聊天调用的 `direct` 路径。规则无法组合的单文档多步骤请求，如果包含明确的状态或历史检查和其他操作，`StructuredPlanner` 才尝试一次规划。条件判断和原因分析仍交给 Spring AI Alibaba 的 `ReactAgent`。

1. 先从用户问题限定允许的操作，核对成员权限和工具开关。缺少任一必需工具时返回 `no_tools`。
2. 使用 Spring AI `OllamaChatModel` 的 JSON Schema 输出，提取文档、状态和历史开关、检索词、知识源。模型不接触工具回调。明确引用的名称限制为对应字段的候选值。未要求检索或查同步时，相应字段只能为空。
3. 服务端拒绝重复或多余字段、伪造名称、目标错位以及增减操作。验证失败返回 `clarification`，不调工具，不切换到其他执行路径重跑。校验通过后由服务端生成依赖，先定位文档，再绑定本次查询得到的 ID。每次执行仍核对权限和开关，最终用 `TaskVerifier` 检查实际返回结果。
4. 工作台显示“模型规划 · 服务端执行”和步骤状态。Flyway V19 增加 `planned` 路径、规划次数、输入输出 Token、耗时和停止原因。`modelCalls` 和总用量已经包含规划，`requestedCalls` 只计模型主动请求工具的次数。审计不保存任务正文、模型输出和原文片段。

#### 14.4 动态排查的上下文与用量控制

对仍交给 ReactAgent、参数已齐且已有成功步骤的规则计划，后续模型请求只提供剩余操作、相应工具和已核实的摘要，例如版本号、解析状态和首条命中是否属于目标文档。所有必需步骤完成后停止模型循环，服务端依据完整工具结果生成报告。自主探索、参数未齐和失败步骤不使用这种上下文替换。

| API 环境变量 | 默认值 | 行为 |
| --- | ---: | --- |
| `GROUNDEDRUN_AGENT_LLM_PLANNER_ENABLED` | `true` | 单独关闭一次模型规划时设为 `false` |
| `GROUNDEDRUN_AGENT_COMPACT_ENABLED` | `true` | 控制动态排查的上下文压缩和提前结束 |
| `GROUNDEDRUN_AGENT_MAX_MODEL_CALLS` | 7 | 单次任务可发起的模型请求数，范围 0～7 |
| `GROUNDEDRUN_AGENT_MAX_INPUT_TOKENS` | 16000 | 累计输入 Token，0 关闭此项限制 |
| `GROUNDEDRUN_AGENT_MAX_TOTAL_TOKENS` | 20000 | 累计输入和输出 Token，0 关闭此项限制 |
| `GROUNDEDRUN_AGENT_TIMEOUT_MS` | 90000 | 规划、模型和工具共用的等待时间，范围 1～120000 毫秒 |

调用次数在发起请求前检查。Token 以模型响应返回的实际用量累计，单次响应可能越过限额。恰好达到限额时可使用本次结果，不再启动下一次模型调用。超过限额、超时，或开启 Token 限制时缺少用量，都会停止后续执行，发送 `budget_exhausted`，以 `partial` 返回已确认的结果。审计字段 `budgetReason` 记录原因。未完成的模型请求不计入已完成次数，用量缺失保留未知。

**同题对照**　基线为 `e8f84e8`。新增 `--split model`，在开发前固定 8 道规划题和 4 道动态排查题，每题执行两次。每个后端独立复用相同的合成文档、版本、片段与知识源。使用 MinIO、本地 Ollama `qwen3:1.7b` 和真实混合检索。完成要求同时满足工具范围、步骤、业务证据与审计一致性。均值包含未通过的任务，仅统计聊天模型用量。

| 向量后端 | 题组 | 严格完成　14.2 → 14.4 | 每题模型调用 | 每题 Token |
| --- | --- | ---: | ---: | ---: |
| pgvector | 一次规划 | 11/16 → 16/16 | 2.56 → 1 | 2986.6 → 283.2 |
| Milvus | 一次规划 | 10/16 → 16/16 | 2.62 → 1 | 3095.8 → 283.2 |
| pgvector | 动态排查 | 8/8 → 8/8 | 5.50 → 2 | 5301.8 → 834 |
| Milvus | 动态排查 | 8/8 → 8/8 | 5.50 → 2 | 5297.8 → 834 |
| pgvector | 全部新增题 | 19/24 → 24/24 | 3.54 → 1.33 | 3758.3 → 466.8 |
| Milvus | 全部新增题 | 18/24 → 24/24 | 3.58 → 1.33 | 3829.8 → 466.8 |

其中 6 道五步题横跨上述两组，两个后端的首次完成均从 4/6 提高到 6/6，两次合计从 8/12 提高到 12/12。每题模型调用从 3.33 次降到 1.33 次，pgvector 的 Token 从 3919.8 降到 487.3，Milvus 从 3918.4 降到 487.3，各下降约 87.6%。基线失败集中在额外调用工具、遗漏同步检查和知识源范围不符。新版每个后端完成全部 60 次必需的工具调用，没有补执行。两个后端复用同一组题目，结果用于回归，不代表新业务的泛化表现。

**独立回归**　每个后端的 `all`、`stress`、`transfer` 分别为 72/72、16/16、16/16，原来可以直接执行的五步题仍为零聊天调用。每组权限检查 9/9。另在 pgvector 单跑新增题一轮，Ollama 收到 16 个聊天请求，与审计一致。

**复现**　使用本轮脚本按 12.5 启动隔离环境。先连接 14.2 API 采集基线，再升级同一环境的 API 以保留测试库。对每个后端分别执行以下步骤。

```sh
python3 tests/evaluate_agent_domains.py --split model --repeat 2 > /tmp/model-base.json
LIBRARY_ID=$(python3 -c 'import json; print(json.load(open("/tmp/model-base.json"))["libraryId"])')

# API 升级到 14.4 后执行
python3 tests/evaluate_agent_domains.py --library "$LIBRARY_ID" --split model --repeat 2 --strict > /tmp/model-current.json
python3 tests/agent_report.py /tmp/model-current.json --baseline /tmp/model-base.json --html /tmp/model-compare.html
```

**模拟配置**　在独立测试 API 上设置 `GROUNDEDRUN_OLLAMA_URL=http://127.0.0.1:18174`，其余 Agent 参数使用默认值。运行 `python3 tests/check_agent_planner.py -v`，检查受限规划、权限、执行前停用工具、取消、非法输出与用量边界。旧脚本 `tests/check_rewrite_fallback.py` 模拟完整 ReactAgent 往返，部分响应不提供用量。运行该脚本前仅在这个模拟实例上另设以下变量并重启 API。两套脚本占用同一端口，应分开运行。

```sh
export GROUNDEDRUN_AGENT_EXECUTOR_ENABLED=false
export GROUNDEDRUN_AGENT_COMPACT_ENABLED=false
export GROUNDEDRUN_AGENT_MAX_INPUT_TOKENS=0
export GROUNDEDRUN_AGENT_MAX_TOTAL_TOKENS=0
```

#### 14.5 未见问题泛化评测

本轮固定 `f9fb199` 的诊断 Agent，只扩展评测数据、评分与报告。`diagnostics-14.5-v1` 使用 72 道新题，和此前 124 种问法无逐字重复。每个场景 12 题，覆盖港口物流、博物馆、花卉种植、剧场制作、校园服务和印刷出版。这里的“未见”指没有用这些题开发或调整本次受测代码。今后用它们修复问题后，应将其作为回归集，并另留新题衡量泛化。

**数据与评分**

- 每个后端单独创建知识库，包含 18 份合成文档、36 个版本、6 个停用的模拟知识源。每个领域各有一份 V2 解析失败后仍命中 V1 的文档、一份修复后生效的 V3 和一份下架文档。运行前后核对原件、版本、可检索片段和向量后端。同步题检查指定来源的状态，未连接真实外部平台。
- 每题单独运行两次，首轮和复测分开统计，复测不覆盖首轮失败。评分检查 SSE、审计、实际工具、目标文档、版本、首条引用和知识源范围。工具补执行不能抵消漏选。六组条件题只替换文档名，要求先拿到解析结果，再决定是否请求历史版本。提前批量选择两个工具也会判错。
- 使用本地 Ollama `qwen3:1.7b`、MinIO 和混合检索。调用次数和 Token 按所有任务平均，包含失败、模型规划及审计确认的零调用。Token 是聊天模型的输入与输出之和，不包含向量化和检索的资源成本。分组用量不完整时不推算均值。

**实测结果**　两个后端首轮均通过 42/72（58.3%），复测通过的题目与首轮完全相同。每个后端首轮各有 22 道题返回 `completed` 但未通过严格核验。权限探测各 9/9，288 次运行用量全部可核对。审计共计 150 次聊天调用，与 Ollama 请求日志相符。严格检查仅 `quality` 项未通过。

| 题组 | 两个后端各自严格完成 | pgvector 调用/题 | pgvector Token/题 | Milvus 调用/题 | Milvus Token/题 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 首轮全部题目 | 42/72 | 0.514 | 343.85 | 0.528 | 373.54 |
| 首轮五步题 | 5/12 | 1.333 | 1250.08 | 1.333 | 1249.92 |
| 两轮全部题目 | 84/144 | 0.514 | 343.82 | 0.528 | 373.52 |
| 两轮调用过模型的题目 | 16/56 | 1.321 | 884.11 | 1.357 | 960.48 |
| 两轮五步题 | 10/24 | 1.333 | 1249.92 | 1.333 | 1249.96 |

| 首轮题型 | 各后端完成数 | 主要观察 |
| --- | ---: | --- |
| 下架与否定约束、双文档比较、修复后核验 | 各 6/6 | 下架文件未执行正文检索，修复后命中 V3 |
| 口语检索、新版解析失败后的核验 | 各 5/6 | 有的查询被解释成找文件，或要求补充目标 |
| 知识源定位、同名澄清、口语化组合 | 各 3/6 | 出现指定一个来源却返回全部来源、漏查历史、候选不完整等情况 |
| 条件成立、条件不成立 | 各 0/6 | 6 次提前请求历史，另外 6 次条件不成立仍执行 |
| 五步核验、五步原因排查 | 3/6、2/6 | 出现来源错位、目标范围过宽、遗漏工具或过早澄清 |

两轮中，pgvector 共调用 74 次、使用 49,510 Token，未通过的任务消耗 38,660 Token（78.1%）。Milvus 共调用 76 次、使用 53,787 Token，其中 42,943 Token（79.8%）来自未通过的任务。首轮 44 道直接执行题通过 34 道，一次模型规划通过 6/8，ReactAgent 通过 2/20。三条路径处理的题目难度不同，不能据此比较执行器优劣。两个后端的额外调用差异集中在同一道含糊的花圃文档定位题，无法据此推断向量库影响模型花费。14.4 与 14.5 的题目和材料均不同，不宜直接计算版本升降幅。

**复现**　按 12.5 准备隔离 API 和测试账户。每种向量后端分别执行以下命令，保留各自的报告。首次运行会创建专用库。同一环境复测时可加 `--library <报告中的 libraryId>`。`--split all` 保持原有范围。以下命令使用严格检查，质量未全部达标时会在写出 JSON 和 HTML 后返回非零状态。

```sh
python3 -m unittest discover -s tests -p 'test_agent_generalization.py'
python3 tests/evaluate_agent_domains.py --split generalization --repeat 2 --strict \
  --html /tmp/agent-145.html > /tmp/agent-145.json
```

`generalization.first` 与 `generalization.overall` 分别给出首轮和所有轮次的完成率、调用与 Token，用量可按题型、业务和执行路径查看。`caseFingerprint` 标识题目、材料及验收要求。`fingerprint` 用于验证同一测试库内的版本与片段。HTML 支持叠加筛选首轮、五步题和失败项。源码与评分规则见 [未见题与条件判定](tests/agent_generalization.py)、[证据核验](tests/evaluate_agent_domains.py) 和 [统计口径](tests/agent_generalization_metrics.py)。

### 第十五轮 · 诊断 Agent 的条件执行与目标识别

#### 15.1 根据实际状态决定是否查询历史

在 Agent 工作台输入“先检查《交付说明.md》的解析状态，只有失败才查看历史版本”。服务端先校验计划涉及的工具权限，再读取该文档最新版本的状态。

- 解析失败时，用状态结果中的文档 ID 查询历史，并核对最新版本和文档归属。解析成功时，工作台将历史步骤标为“已跳过”，报告说明原因，不补调历史工具。
- 状态缺失或仍在处理时，任务不能判为完成。评测会根据实际返回的状态、依赖顺序、工具审计和进度事件重新核对跳过原因。
- 15.1 支持单份文档的解析成功、解析失败、索引就绪或索引失败控制一次历史查询。复合条件与跨文档查询的支持范围见 15.3。

#### 15.2 区分文档名、检索词和知识源名

- “请把线路那份找出来”可以按名称关键词查询。匹配到多份文档时展示候选，用户选择后再按当前权限重新核对。指定完整文件名时，不会用带其他前后缀的文件代替。
- “查《线路东段.md》的索引，再看看计量日报那边上次同步如何”分别提取文档和知识源。指定来源未命中时，不扩大为全库查询。需要了解整体情况时，可以说“查看所有知识源同步状态”。

**同题回归结果**　基线为重新运行的 `d9d6f3b`，所以 Token 总数与 14.5 当时的记录略有差异。每个后端分别复用同一个专用知识库，固定 14.5 的 72 道题、文档版本、验收要求、本地 `qwen3:1.7b` 和 MinIO。每题各执行两次，两个后端的首轮完成数均从 42/72 提升到 72/72。开发时已分析过这些题，结果只反映同题回归，未见问题的表现还需要新的留出集验证。

| 后端与题组 | 严格完成数 | 聊天模型调用总数 | 输入与输出 Token 总数 | 调用/题 | Token/题 |
| --- | ---: | ---: | ---: | ---: | ---: |
| pgvector 全部 | 84/144 → 144/144 | 74 → 38 | 49,557 → 14,698 | 0.514 → 0.264 | 344.15 → 102.07 |
| Milvus 全部 | 84/144 → 144/144 | 76 → 38 | 53,720 → 14,698 | 0.528 → 0.264 | 373.06 → 102.07 |
| pgvector 五步题 | 10/24 → 24/24 | 32 → 30 | 30,057 → 12,506 | 1.333 → 1.250 | 1,252.38 → 521.08 |
| Milvus 五步题 | 10/24 → 24/24 | 32 → 30 | 30,000 → 12,506 | 1.333 → 1.250 | 1,250.00 → 521.08 |

每个后端的条件题从 0/24 提升到 24/24，成立和不成立各 12 次，聊天调用从 24 次降至 0 次。文档消歧和知识源定位分别从 6/12 提升到 12/12。新版每个后端直接执行 118 次、一次模型规划 14 次、ReactAgent 动态执行 12 次。用量包括失败任务及审计确认的零调用，按 `runId` 与数据库核对，不含向量化和搜索开销。两个后端各通过 9 项权限检查和另外四组共 64 道历史回归题。

**复现**　按 12.5 准备隔离环境。针对每个向量后端各执行一遍，先运行基线 API，再使用相同数据库、原件和向量库启动新版 API。两个阶段使用同一份评测脚本。

```sh
report=$(mktemp -d)
python3 tests/evaluate_agent_domains.py --split generalization --repeat 2 > "$report/base.json"
library=$(python3 -c 'import json, sys; print(json.load(sys.stdin)["libraryId"])' < "$report/base.json")
# 切换到新版 API 后在同一终端继续
python3 tests/evaluate_agent_domains.py --split generalization --library "$library" --repeat 2 --strict > "$report/current.json"
python3 tests/agent_report.py "$report/current.json" --baseline "$report/base.json" --html "$report/compare.html"
```

#### 15.3 复合条件与跨文档查询

在 Agent 工作台用完整文件名指定两份文档。计划支持下列只读排查方式。

| 提问示例 | 服务端执行方式 |
| --- | --- |
| 若《装箱单.md》解析成功且索引就绪，列出历史版本。 | 读取一次状态，两个条件都满足后查询该文档的版本。 |
| 若《装箱单.md》解析失败或索引失败，查《发票.txt》的版本历史。 | 先查装箱单，任一条件成立才按完整文件名查发票。条件不成立时不会访问发票。 |
| 若《装箱单.md》解析成功且《发票.txt》索引失败，列出后者的版本历史。 | 核对两份文档的状态，再查询发票的版本。前者、后者按首次出现的文件名确定。 |
| 检查《装箱单.md》和《发票.txt》，只对解析失败的文档查看历史版本。 | 先检查两份文档，再逐份判断。跳过第一份不会改变第二份的查询目标。 |

`GuardPlanner` 将文档、条件和历史查询目标分开。每个条件最多引用两个解析或索引状态，用一次“且”或“或”组合，最多涉及两份文档。仍需通过工具权限校验，每次实际读取也会复核权限。对未明确目标的分支、嵌套条件、多个不同动作等超出范围的请求，建议拆成独立任务。

`HistoryGuard` 使用三值逻辑。当解析失败而索引仍在等待时，“解析失败或索引失败”成立，“解析成功且索引成功”不成立。证据不足以判断时，报告标为未完成。工作台展示文档序号、条件和跳过状态。运行中的事件不包含原件名称和文档 ID。

`PlanExecutor` 按计划步骤检查前置状态。`ToolRuntime` 按动作绑定目标，已查过状态的文档沿用本次观察到的 ID。`TaskVerifier` 复核每次应执行和应跳过的查询、文档归属及已观察的最新版本。计划步骤号包含跳过的步骤，工具审计序号只统计实际调用，两者分开核对。

#### 15.4 新业务留出评测

**最终留出集**　在服务代码冻结后，使用本地 Qwen3 1.7B 改写任务，替换为水文、冷链、乐器、陶印、制糖和地铁六个新领域的 12 份文件。任务类型沿用既有条件组合。对 48 个候选逐一核对对象与语义，排除 8 个修改任务要求的样本和 4 个遮住文件名后句式重复的样本。剩余 36 题中，30 题有条件，6 题是无条件双文档对照。题目和验收目标固化在 [留出题](tests/agent_guard_transfer.json) 与 [样本定义](tests/agent_guard_cases.py) 中。

基线 API 为 `03a2024`。每个后端分别复用同一个隔离库、MinIO 原件、版本与片段，两个版本都用本地 `qwen3:1.7b` 和同一套评测脚本，各执行两轮。**首次严格完成率从 6/36（16.7%）提升到 30/36（83.3%）**。两个后端第二轮均与首轮逐题一致。36 题来自合成材料，覆盖新领域和新措辞，不能推断任意生产请求的完成率。

| 首轮任务 | 15.2 | 15.4 |
| --- | ---: | ---: |
| 单文档复合条件（且、或） | 1/10 | 10/10 |
| 由一份文档的状态决定是否查另一份 | 0/5 | 5/5 |
| 分别指定两份文档的条件 | 0/8 | 6/8 |
| 逐份判断并筛选 | 0/4 | 2/4 |
| 两份文档统一判定 | 0/3 | 2/3 |
| **条件题合计** | **1/30** | **25/30** |
| 无条件双文档对照 | 5/6 | 5/6 |

| 两轮合计，每后端 72 次 | 严格完成数 | 聊天模型调用 | 输入与输出 Token | 每题 Token |
| --- | ---: | ---: | ---: | ---: |
| pgvector | 12 → 60 | 28 → 12 | 13,806 → 5,340 | 191.75 → 74.17 |
| Milvus | 12 → 60 | 28 → 12 | 13,831 → 5,340 | 192.10 → 74.17 |

每个后端首轮出现的提前查询从 1 次降至 0 次，条件不成立时仍查询历史从 3 次降至 0 次。新版 6 道未通过题均请求澄清，涉及代词指向、按文档筛选和双文档操作范围。它们仍计入失败，严格质量检查会返回非零状态。新版的聊天模型调用均来自无条件对照组。统计包含失败任务，直接执行和执行前澄清需由事件与审计共同确认零调用。用量不含生成评测题、向量化、工具和存储开销。

**开发与回归**　前三组用于定位问题和改进实现，以下保留首次测量值。第 3 组暴露出“如条件满足”被当作无条件查询的问题。修复后再测的结果只作为回归数据。各组均按首轮统计，两个后端完成数一致。

| 题组 | 题数 | 15.2 | 首次测量 | 最终回归 |
| --- | ---: | ---: | ---: | ---: |
| `guards` 合成场景 | 72 | 6 | 72 | 72 |
| `paraphrase` 去重改写 | 30 | 0 | 26 | 30 |
| `blind` 扩展改写 | 54 | 2 | 21 | 51 |

**复现**　按 12.5 准备隔离环境。在当前版本的仓库根目录启动评测，先连接基线 API，再切换到新版 API。保留同一个后端的测试数据库、MinIO 桶和索引。对另一后端重新执行全部步骤。使用 `--split guards`、`paraphrase` 或 `blind` 可单独复测开发集，须使用与 `challenge` 不同的样例库。

```sh
report=$(mktemp -d)
python3 tests/evaluate_agent_domains.py --split challenge --repeat 2 > "$report/base.json"
library=$(python3 -c 'import json, sys; print(json.load(sys.stdin)["libraryId"])' < "$report/base.json")
# 切换 API 后继续
python3 tests/evaluate_agent_domains.py --split challenge --library "$library" --repeat 2 > "$report/current.json"
python3 tests/agent_report.py "$report/current.json" --baseline "$report/base.json" --html "$report/compare.html"
```

加上 `--strict` 可要求所有题目和用量检查通过。报告按题目、模型、语料指纹、库和轮次配对。[评测逻辑](tests/evaluate_agent_domains.py) 分开核实状态文档与历史文档，逐一比对版本 ID、版本号和解析状态。[执行轨迹检查](tests/evaluate_agent.py) 根据本次观测重新计算分支，对提前调用、误查、缺失证据、跳过顺序错误及流式事件与审计不一致单独计错。


#### 15.5 混合规划与未见问法

**结果**　以 `4cf9edf` 的 15.4 API 为基线，在 96 道新题上，两个后端的首轮完成数都从 **54 提升到 91（56.25% → 94.79%）**。其中 88 道条件题从 48 提升到 83。两轮逐题结果一致，两个后端共 352 次条件任务均未执行错误分支。5 道未完成题都在调用工具前请求澄清，按失败计入分母。

| 同一后端、同一知识库 | 完成数 | 聊天模型调用 | 输入与输出 Token | 错误分支任务数 |
| --- | ---: | ---: | ---: | ---: |
| pgvector 首轮 | 54/96 → 91/96 | 13 → 17 | 8,274 → 2,438 | 0 → 0 |
| Milvus 首轮 | 54/96 → 91/96 | 13 → 17 | 8,229 → 2,438 | 0 → 0 |
| pgvector 两轮 | 108/192 → 182/192 | 26 → 34 | 16,494 → 4,876 | 0 → 0 |
| Milvus 两轮 | 108/192 → 182/192 | 26 → 34 | 16,480 → 4,876 | 0 → 0 |

**调用增加，Token 减少**　每轮 75 题由服务端直接完成，4 题在规划前要求澄清，17 题各请求一次模型。其中 16 题按文档筛选，另一题因跨文档目标未通过校验而澄清。对照组中原本需要 ReactAgent 多步调用的固定双文档诊断，改用两个状态结果和各自的历史直接生成报告。每个后端两轮多用 8 次模型调用，Token 总量下降约 70.4%。计入所有失败和澄清，调用数与 Token 已按 runId 核对数据库，用量覆盖率 100%。不含出题、向量化、存储与工具开销。

| 首轮题型 | 15.4 | 15.5 |
| --- | ---: | ---: |
| 单文档复合条件，且 / 或 | 11/16 | 14/16 |
| 根据一份文档的状态查另一份 | 7/16 | 14/16 |
| 两份文档分别指定条件 | 18/24 | 24/24 |
| 逐份判断，筛选符合条件的文档 | 0/16 | 16/16 |
| 统一判断，查询整组文档 | 12/16 | 15/16 |
| 无条件双文档对照 | 6/8 | 8/8 |

**执行边界**

- [规则规划](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/GuardPlanner.java)先区分条件、状态字段与历史查询对象。例如“确认甲是否解析成功，如未成功则查乙的更新日志”，应检查甲的解析失败状态。“是否成功”本身没有指定触发方向。明确的逐份、整组、跨文档条件由服务端执行。
- 两个完整文件名、一个明确的状态条件、存在逐份筛选语义但查询范围不够明确时，服务端先构造待确认计划并校验工具权限。[结构化规划器](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/StructuredPlanner.java)用甲乙替换文件名，向本地 `qwen3:1.7b` 发一次无工具的请求，最多生成 48 个 Token。仅接受“逐份”且状态字段和方向与规则一致的结果。模型不能增加目标、工具、步骤或改写条件。
- 服务端先取得两份最新状态，再各自判断是否查询历史。范围不明确、输出冲突或格式不合规时停止并澄清。工具禁用、权限不足、用量超限仍走原有拦截。关闭 `GROUNDEDRUN_AGENT_LLM_PLANNER_ENABLED` 后，待确认的筛选请求直接澄清。在 pgvector 单独复测上述 16 道筛选题，两轮关闭时完成 0/32，开启时完成 32/32，使用 32 次调用、4,338 Token，两种配置错误分支均为零。

**评测边界**　[样本定义](tests/agent_hybrid.py)事先固定任务、前提和期望版本，使用两份 V2 文档都正常、都失败及两种一成一败组合。服务代码冻结后才筛选[最终留出题](tests/agent_hybrid_questions.json)，覆盖潜水、版画、葡萄园、钟表、漆器、越野、速递和舞蹈。使用本地 Qwen 改写，核对语义后保留 92 条，另 4 条沿用原请求并调整礼貌用语。去掉文件名、标点与空白后，与 14.5、15.4 和本轮两批开发题均无逐字重复。部分句式只在措辞上变化，覆盖的是已支持的任务类型，不能外推到任意生产请求。剩余失败涉及省略“都”的联合条件、跨文档从句和后置条件。保留这批题的首次结果，后续修复时转为回归集。

**开发与回归**　下表按首轮计。两批开发题中，省略主语的条件从句和历史记录的别称曾绕开前置检查。初测列保留修复前 pgvector 的首次测量，最终列为两个后端各自的结果。

| 题组 | 15.4 完成数 | 15.5 初测完成数 · 错误分支 | 15.5 最终完成数 · 错误分支 |
| --- | ---: | ---: | ---: |
| [pilot](tests/agent_hybrid_pilot.json) | 74/96 | 86/96 · 1 | 96/96 · 0 |
| [variants](tests/agent_hybrid_variants.json) | 50/96 | 80/96 · 2 | 94/96 · 0 |

15.4 的 `challenge` 同题回归从 30/36 提升至 35/36，两个后端每两轮均从 12 次调用、5,340 Token 降至 4 次、558 Token。另在 pgvector 复测 `guards` 72/72、`paraphrase` 30/30、`blind` 51/54，旧场景与 14.5 泛化题合计 136/136。

**复现**　按 12.5 准备隔离实例和测试账号。使用本轮脚本先连接 15.4 API，再切换到新版。每个后端分别保留同一知识库、MinIO 原件和索引。替换 `hybrid` 为 `pilot` 或 `variants` 可复测开发题，每组单独建库。

```sh
report=$(mktemp -d)
python3 tests/evaluate_agent_domains.py --split hybrid --repeat 2 > "$report/base.json"
library=$(python3 -c 'import json, sys; print(json.load(sys.stdin)["libraryId"])' < "$report/base.json")
# 切换到新版 API
python3 tests/evaluate_agent_domains.py --split hybrid --repeat 2 --library "$library" --hybrid-gate > "$report/current.json"
python3 tests/agent_report.py "$report/current.json" --baseline "$report/base.json" --html "$report/compare.html"
```

`--hybrid-gate` 要求每轮完成率至少 90%、错误分支为零、用量完整，且执行轨迹和权限检查通过。`--strict` 仍要求全部题目通过。[评分器](tests/evaluate_agent_domains.py)检查前置状态、工具调用顺序和实际版本 ID，提前请求、条件未满足仍请求、状态文档或历史目标错误均计入错误分支，同一任务只计一次。

### 第十六轮 · 诊断 Agent 的规划成本与条件理解

#### 16.1 明确的逐份筛选直接执行

[GuardPlanner](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/GuardPlanner.java) 将历史查询范围与检查对象分开判断。两份文档可以分别筛选，也可以合并判断后查其中一份或两份。

- “仅调出解析失败文件的历史版本”和“解析成功的才查其修订记录”明确限定了筛选对象。服务端先取得两份状态，再按各自的实际结果决定是否查历史。
- “逐份确认，解析成功后再查”只说明了顺序。范围仍有歧义时，沿用 15.5 的一次受限模型确认。若逐份筛选与“查两份”冲突，直接要求澄清。

#### 16.2 条件语义与目标绑定

- 同一文档的“解析和索引成功”要求两项都成功。“是否通过解析，若通过”只从前句继承状态字段，触发方向由后句决定。
- “甲通过解析后查乙的历史”和“查乙的历史，前提是甲解析成功”生成相同的执行计划。只有甲满足条件时才读取乙的历史。
- “列出甲与乙的修订历史，若两者解析失败”必须先检查两份文档。缺少明确的判断范围、存在冲突或包含不支持的附加操作时，请求澄清。等待处理的状态不会被当成失败。

**同题回归**　以 `78302fb` 为基线，沿用 15.5 的 [96 道题](tests/agent_hybrid_questions.json)、评分脚本和本地 `qwen3:1.7b`。每个后端的三个阶段复用同一隔离库、文档版本和 MinIO 原件，各运行两轮。pgvector 与 Milvus 的每轮结果一致。

| 每个后端每轮 | 完成数 | 聊天模型调用 | 输入与输出 Token | 错误分支任务数 |
| --- | ---: | ---: | ---: | ---: |
| 15.5 | 91/96（94.79%） | 17 | 2,438 | 0/88 |
| 16.1 | 91/96（94.79%） | 5 | 818 | 0/88 |
| 16.2 | 96/96（100%） | 4 | 549 | 0/88 |

16.1 将 16 道逐份筛选中的 12 道改为直接执行。16.2 解决了原来 5 道触发澄清的题，`h012`、`h075`、`h092` 正确跳过历史查询，`h027` 读取另一份文档的历史，`h084` 读取本文件的历史。最终每轮 92 题直接执行，4 题各用一次模型确认。相对 15.5，调用减少 **76.47%**，Token 减少 **77.48%**。两个后端共 352 次条件任务无错误分支。计量包含澄清和跳过，模型用量与工具调用按 `runId` 和数据库逐条核对。

这些题已用于开发，100% 只代表这组回归。另在 pgvector 上复测 520 道旧题，514 道通过，`variants`、`challenge`、`blind` 各有 2、1、3 道仍请求澄清。[集成测试](tests/test_agent_conditions.py) 还会更新两份文件的版本，在都成功、仅甲失败、都失败、仅乙失败四种组合下核对真实版本 ID 和跳过步骤。

**复现**　按 15.5 的命令在隔离实例上执行，基线 API 切换为 `78302fb`，新版 API 使用 `--strict`，保留 `--split hybrid --repeat 2` 和相同的 `--library`。每个后端单独建库并生成对照报告。

#### 16.3 执行决策和单次任务预算

「Agent 工作台」在提交按钮旁提供**自动、最多 1 次、不调用**三种聊天模型预算。默认自动。同步 `POST /chat/agent/runs` 与流式 `POST /chat/agent/runs/stream` 都接受可选整数 `maxModelCalls`（0～7）。每次运行取服务器配置、请求预算和执行路径允许次数的最小值。此设置仅影响只读诊断，向量化、工具和普通 RAG 问答独立计量。

| 情况 | 执行路径 | 聊天模型调用上限 |
| --- | --- | ---: |
| 工具和参数已明确，或能根据实际状态判断条件 | `direct` 直接执行 | 0 |
| 需要确认逐份筛选范围，或提取多项排查参数 | `planned` 一次结构化规划，通过校验后执行 | 1 |
| 需要结合中间结果继续分析，或缺少可确定的参数 | `react` 动态排查 | 取服务端与本次请求的较小值 |
| 目标、范围或允许的操作无法确定 | `clarify` 请用户补充信息 | 0 |

当调用预算为零，可由用户确认的逐份筛选直接给出选项。仍需模型的任务以 `partial` 停止，记录 `model_calls`，不切换执行路径。达到上限后不发起下一次请求。输入和总 Token 沿用 14.4 的累计限制，按模型返回的用量检查，单次响应可能超过阈值。用量不完整时不能视为零成本。

工作台和最近任务展示选择执行路径的原因、实际用量与上限。运行详情 `GET /chat/agent/runs/{runId}` 返回 `routeReason`、`clarificationReason`、预算和 `skipped`。其中 `startedCalls` 统计发起的模型请求，`modelCalls` 统计收到完成事件的次数。跳过的计划步骤单独记录步骤号、工具、目标序号、条件和原因，区分条件未满足、状态未知、等待确认、前序失败与预算耗尽，不计入实际工具调用。升级时 Flyway 自动应用 [V20](apps/groundedrun-api/src/main/resources/db/migration/V20__agent_decisions.sql)，旧记录保留已有信息。

#### 16.4 确认后继续执行

例如“检查《甲.md》和《乙.md》，如果解析失败就查它的历史版本”。范围未明确时，先请用户选择，不调用工具。假设确认时甲解析成功、乙解析失败，两份都要重新检查，随后按下表执行。

| 选项 | 判断条件 | 实际读取的版本历史 |
| --- | --- | --- |
| `EACH` | 各自满足条件才查该份 | 乙 |
| `ANY_BOTH` | 任一份满足就查两份 | 甲、乙 |
| `ALL_BOTH` | 两份都满足才查两份 | 跳过 |
| `FIRST` | 仅当甲满足条件时查甲 | 跳过 |
| `SECOND` | 仅当乙满足条件时查乙 | 乙 |

1. 任务返回 `clarification` 且有 `clarification.options` 时，在工作台选择“确认并继续”。也可以调用 `POST /chat/agent/runs/{runId}/resume` 或 `/resume/stream`，沿用原登录会话、`libraryId` 和同源请求头，请求体只传服务端给出的选项，如 `{"choice":"EACH"}`。
2. 服务端只接受原用户、原知识库的选项，确认后生成关联的 `runId`。重新核验权限、工具开关、候选文档和当前版本，用确定的计划重新执行只读检查，无需再次请求聊天模型。候选文档按原 ID 匹配，若已移出当前列表则要求重新选择。条件无法判断时跳过对应历史查询，标为部分完成。
3. 原运行的 `resumedBy` 指向后续运行，后续运行的 `parentRunId` 指回原运行。一个确认请求只能成功领取一次，重复点击不会创建第二个子任务。冲突指令、缺少关键条件等情况仍需改写任务。

[待确认选项](apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/agent/PendingChoices.java)仅在单个 API 实例内存中保存已绑定的计划和候选 ID，最多 1,024 项，有效期 10 分钟。请在当前页面确认。刷新页面、服务重启、切换实例或选项过期后，需重新提交任务。历史审计只保存执行元数据，不保存任务正文、工具实参、文件名、文档 ID、模型原始输出或文档内容。

**同题验证**　以 `f454144` 为基线，沿用 15.5 的 96 题、原评分逻辑和本地 `qwen3:1.7b`。pgvector 与 Milvus 各自复用同一知识库和版本。自动模式各跑两轮，禁用聊天模型各跑一轮。表中为每个后端每轮的结果。

| 版本与预算 | 首次完成 | 需要确认 | 最终完成 | 模型调用 | 输入 + 输出 Token | 错误分支 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 16.2 自动 | 96/96 | 0 | 96/96 | 4 | 473 + 76 | 0/88 |
| 16.4 自动 | 96/96 | 0 | 96/96 | 4 | 473 + 76 | 0/88 |
| 16.4 不调用 | 92/96（95.83%） | 4 | 96/96 | 0 | 0 + 0 | 0/88 |

默认模式的完成率和模型消耗保持不变。禁用聊天模型时，`h007`、`h031`、`h079`、`h090` 由[验证脚本](tests/check_agent_budget.py)按样例设定模拟用户选择逐份判断，分别核验原运行无提前调用、子运行关联和真实版本证据。节省的 4 次调用和 549 Token 需要用 4 次确认换取。该组为已知回归题，不能用于估算真实用户的确认率或新场景完成率。

**复现**　在隔离实例上设置测试 API 地址和管理员密码，沿用 15.5 的 `--split hybrid --repeat 2 --strict` 命令。每个向量后端分别执行，`LIBRARY` 取对应报告中的 `libraryId`。

```bash
python3 tests/check_agent_budget.py --library "$LIBRARY"
python3 -m unittest discover -s tests -p 'test_agent_resume.py' -v
```

[集成测试](tests/test_agent_resume.py)覆盖版本变化、五种范围、状态未知、候选更新、工具停用、权限撤销、跨库访问、篡改选项和并发确认。[模型模拟测试](tests/check_agent_planner.py)需按 14.4 的方式单独启动隔离实例，验证动态排查在一次调用后停止，以及模型无法确认范围时交给用户继续。

#### 16.5 跨场景泛化与两种调用预算

[首批题](tests/agent_transfer_questions.json)和[独立验收题](tests/agent_transfer_holdout.json)各含 160 道可执行任务和 24 道边界题。合计 32 个合成业务场景、64 份文档、136 个版本、16 个停用的模拟知识源。两批分别固定题面、文档状态、条件表达式、目标和澄清选项。[完整性测试](tests/test_agent_transfer.py)锁定指纹，去掉文件名、标点和空白后检查题面重复。未见指此前未用这些问题运行或调优，任务类型仍限于知识库只读排查。

**独立验收结果**　第一次在第二批上运行时，自动和低成本模式分别达到 99.38% 和 96.25%。下表每行是单后端、单轮的 160 道主任务。pgvector 与 Milvus 各执行两轮，第二轮交换模式顺序。两后端、两轮的指标一致。边界题和重复运行均不增加分母。

| 第二批 | 首次完成 | 澄清 | 确认后累计完成 | 模型调用 | 输入 + 输出 Token | 错误分支 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 未见首测 · 自动 | 159/160（99.38%） | 1 | 159/160 | 6 | 845 + 120 | 0 |
| 未见首测 · 低成本 | 154/160（96.25%） | 5 | 159/160 | 0 | 0 + 0 | 0 |
| 修正后复测 · 自动 | 160/160（100%） | 0 | 160/160 | 5 | 590 + 95 | 0 |
| 修正后复测 · 低成本 | 155/160（96.88%） | 5 | 160/160 | 0 | 0 + 0 | 0 |

首测的 `u15-07` 要求“仅给我解析失败文件的更新记录”。入口没有识别“仅给”的筛选含义，自动模式要求澄清，低成本模式因禁止调用模型停在 `partial`，后者不算澄清。该运行未返回 Token 字段，单独核对了零预算、零请求、零计量和零工具调用。首测未通过要求全部最终完成的严格检查。修正入口后按每份文件的实际解析状态筛选。复测成绩仅用于回归。

**首批调优记录**　在同一批文档上，[16.4](https://github.com/liqihua/groundedrun/commit/89c2403ef9d944f6430d01f7814cd935ff13c1fe) 的自动、低成本模式首次完成 77、74 题。这批题集中覆盖新说法和条件顺序。首个候选版本提高到 156、151 题，但有一道边界题把“没有解析失败”误读为“解析失败”，错误执行了状态和历史查询。现已阻止该类双重否定，区分明确停止与额外操作，修正后置条件、跨文件限定目标和“修订清单”遮蔽检索步骤的问题。首批最终复测为 160、155 题，自动模式 5 次调用、589 + 95 Token，低成本模式用 5 次确认完成剩余任务，两种模式错误分支均为 0。

**计分与成本口径**

- 每批主任务包括 128 道条件任务、16 道双文档对照和 16 道五步排查。五步排查要求定位文件、查状态、查历史、检索已发布版本和核实指定知识源。核对计划中的条件、依赖与目标，包括应跳过的步骤。用 SSE 和运行审计核对工具顺序、实际文档、版本、命中片段和答案。提前执行、查错对象和多调历史都计错。
- 每批另有 8 道范围歧义、8 道冲突或不支持的指令、8 道索引状态未知题。分别要求澄清后按指定范围执行、无调用且不提供快捷选项、查状态后以 `UNKNOWN_STATE` 停止。最终两批各 24/24，另有每次 9 项权限检查。正确停止不算主任务成功。
- 自动使用服务默认预算，低成本传 `maxModelCalls=0`。首次只看原运行。仅对有预设答案且服务端返回对应选项的题模拟一次用户确认，不改写、不重发原问题。核验父子关联和重新检查的状态。调用与 Token 包括续跑，统计 Ollama `qwen3:1.7b` 聊天模型，未计入文档向量化、检索和存储开销。
- 最终两批合计 320 题，自动首次完成 320 题，低成本首次完成 310 题。自动多用 10 次调用与 1,369 Token，减少 10 次用户确认。结果反映这两批合成排查任务，不能外推到开放式问答。

**复现**　按 12.5 配置隔离 API 和测试管理员。每个向量后端分别运行下列命令。首次执行会创建专用库，后续可用 `--library` 传入对应批次报告的 `libraryId`。请勿在生产库运行。

```bash
python3 -m unittest discover -s tests -p 'test_agent_transfer.py' -v
python3 tests/evaluate_agent_transfer.py --split transfer --repeat 2 --strict > transfer.json
python3 tests/evaluate_agent_transfer.py --split holdout --repeat 2 --strict > holdout.json
```

[评测脚本](tests/evaluate_agent_transfer.py)按每种模式、每轮独立检查首次完成率高于 95%、最终全部完成、边界题全部通过、无错误调用或错误分支、用量完整和权限检查通过。JSON 报告含题号、每次运行的 `runId`、决策原因、失败项和分项用量。

#### 17.1～17.2 公开产品文档与真实用户问题基线

冻结 [16.5 的应用代码](https://github.com/liqihua/groundedrun/commit/f6a73af6e4a33aab0ef15c057bb362948a90456b)，分别导入 Dify 和 FastGPT 共 273 篇官方中文文档，每种后端生成 9,911 个片段。用两个项目各 75 条公开用户 Issue 的原始中文标题进行首轮评测。没有使用内部工单、评论或用户环境数据。

| 每组 150 题 | 原问混合检索命中前五 | 自动模式返回完成 | 自动完成且命中 | 低成本完成且命中 | 自动模式调用 / Token |
| --- | ---: | ---: | ---: | ---: | ---: |
| pgvector | 82 | 91 | 23 (15.3%) | 7 (4.7%) | 313 / 427,953 |
| Milvus | 86 | 95 | 27 (18.0%) | 8 (5.3%) | 297 / 400,011 |

“完成且命中”要求任务完成且正文检索前五个片段至少一个来自预标参考页。两种后端的自动模式各有 38 题返回完成却没有查正文，其中 29 题只查了目录，结果为空。命中只说明找到主题相关的页面，不能当作工单解决率，也不能和 16.5 的合成排查完成率直接比较。

[评测协议与复现命令](benchmarks/enterprise/README.md) · [失败分析、20 题问答核验和版本状态对照](benchmarks/enterprise/RESULTS.md) · [pgvector 逐题结果](benchmarks/enterprise/results/pgvector.csv) · [Milvus 逐题结果](benchmarks/enterprise/results/milvus.csv)

#### 17.3～17.4 意图识别、证据判定与问答核验

Agent 工作台会区分产品使用咨询、缺少现场的故障描述和明确的文件排查。使用咨询按原问检索，并展示匹配的原文和版本。只有症状时会提示补充版本、复现步骤和脱敏错误信息。问答工作台为独立技术问题增加原句选择与引用校验。

在 17.2 同一批 150 条公开产品问题上复测。下表按 17.2 → 17.4 列出自动模式的变化，参考页命中包含任务尚未完成时取得的检索结果。

| 向量后端 | 接口完成 | 参考页命中 | 完成且命中 | 模型调用 | Token |
| --- | ---: | ---: | ---: | ---: | ---: |
| pgvector | 91 → 78 | 29 → 81 | 23 → 41 | 313 → 2 | 427,953 → 1,326 |
| Milvus | 95 → 77 | 31 → 85 | 27 → 43 | 297 → 2 | 400,011 → 1,326 |

100 道产品用法问题的接口完成率分别从 55% 提升到 78%、从 57% 提升到 77%。另外 50 道故障描述缺少现场验证，未判完成。两种后端各有 32 道故障题检索到参考页。低成本模式本轮与自动模式的三个结果计数一致，未调用聊天模型。独立的 20 道问答探针中，两套后端各有 3 题引用预标页，2 题同时覆盖预设关键事实。

[完整对照与失败复核](benchmarks/enterprise/ROUND-17.4.md) · [复现方法](benchmarks/enterprise/README.md#174-同题对照) · [pgvector 逐题表](benchmarks/enterprise/results/17.4/pgvector.csv) · [Milvus 逐题表](benchmarks/enterprise/results/17.4/milvus.csv)

#### 17.5 RAGFlow 与 MaxKB 跨产品评测

用预留的 30 条 RAGFlow 问题和 30 条 MaxKB 问题对照 17.4。共 205 份官方文档，每个向量后端 10,483 个片段。预标的 14 道可回答问题中，**误拒答从 12 道降至 8 道（pgvector）和 9 道（Milvus）**。另有 46 道问题缺少完整证据，最终版本均未直接作答。

| 问答指标 | pgvector 17.4 → 17.5 | Milvus 17.4 → 17.5 |
| --- | ---: | ---: |
| 可回答问题中答出 | 2/14 → 6/14 | 2/14 → 5/14 |
| 真实问题前五段命中参考页 | 33/60 → 35/60 | 34/60 → 35/60 |
| 严格正确 / 可回答 | 1/14 → 5/14 | 1/14 → 4/14 |
| 有效引用 / 全部引用 | 2/4 → 8/8 | 2/4 → 6/6 |
| 模型调用 | 83 → 38 | 84 → 39 |
| Token | 41,419 → 17,747 | 41,742 → 17,609 |

自动诊断 Agent 的接口完成率从 23/60 提高到 24/60，完成且命中参考页从 11/60 提高到 15/60（pgvector）、从 12/60 提高到 14/60（Milvus）。20 条官方 FAQ 独立计分，两套后端严格正确均从 2 条提高到 16 条。初测暴露了误答，修正后的结果属于同题回归，真实问题与 FAQ 的覆盖率差距仍大。

[四个版本的对照与失败分析](benchmarks/enterprise/ROUND-17.5.md) · [复现与本地逐题报告](benchmarks/enterprise/cross_product/README.md) · [pgvector 逐题表](benchmarks/enterprise/results/17.5/pgvector.csv) · [Milvus 逐题表](benchmarks/enterprise/results/17.5/milvus.csv)

#### 18.1～18.2 检索追踪与多路召回

对同一批 60 道真实问题重跑 17.5 逻辑和新版。原文标注覆盖其中 14 道可回答题，另有 20 道 FAQ 单独计分。两套后端都已将 13 道题的标注证据找齐到前五，但只有 7 道最终答出。剩余 7 道按预标计为误拒答，6 道已经把所需片段送入核验，1 道仍在前五之外。

| 问答指标 | pgvector 18.1 → 18.2 | Milvus 18.1 → 18.2 |
| --- | ---: | ---: |
| 证据 Recall@5，14 题宏平均 | 57.1% → 92.9% | 53.6% → 92.9% |
| 前五命中参考页 | 35/60 → 40/60 | 35/60 → 38/60 |
| 可回答题完成 | 6/14 → 7/14 | 5/14 → 7/14 |
| 严格正确 | 5/14 → 6/14 | 4/14 → 6/14 |
| 60 题聊天模型调用 | 38 → 38 | 39 → 38 |
| 60 题 Token | 17,747 → 18,820 | 17,428 → 17,887 |

这是同题优化回归。两套后端各有 22 道触发扩展，本地查询编码从 60 增至 87 次。46 道缺少充分证据的问题均未直接回答。成本、退步题和评测限制见[评测报告与复现步骤](benchmarks/enterprise/ROUND-18.2.md) · [pgvector 逐题表](benchmarks/enterprise/results/18.2/pgvector.csv) · [Milvus 逐题表](benchmarks/enterprise/results/18.2/milvus.csv)。

#### 18.3～18.4 章节补查与证据联合核验

在同一批真实问题上，两套后端的可答题完成率从 **7/14（50.0%）提高到 11/14（78.6%）**，按原标注统计的误拒答从 7 道降到 3 道。46 道资料不足题均未直接作答。前五段的检索排名规则保持不变，新增回答来自表格上传、向量模型设置、供应商接入和应用导入导出。每套后端各触发 4 次章节补查，3 个补入的片段进入最终引用。

| 指标 | pgvector 18.2 → 18.4 | Milvus 18.2 → 18.4 |
| --- | ---: | ---: |
| 含补查后找齐标注片段 | 13/14 → 14/14 | 13/14 → 14/14 |
| 严格正确 | 6/14 → 9/14 | 6/14 → 9/14 |
| 有效且相关的引用 | 9/9 → 16/16 | 9/9 → 16/16 |
| 60 题聊天模型调用 | 38 → 33 | 38 → 33 |
| 60 题 Token | 18,829 → 16,124 | 18,080 → 15,402 |

本轮重跑基线，同题回归只说明这批问题上的变化。两道完成的题引用了预标页之外的等价资料，严格评分仍不计入。具体适用范围和未解决的问题见[评测报告与复现步骤](benchmarks/enterprise/ROUND-18.4.md) · [pgvector 逐题表](benchmarks/enterprise/results/18.4/pgvector.csv) · [Milvus 逐题表](benchmarks/enterprise/results/18.4/milvus.csv)。

#### 18.5 独立跨产品泛化评测

冻结 18.4 检索和核验逻辑，换用 1Panel、DataEase、Halo 的 264 份官方文档和 72 条公开 GitHub Issue 标题。首次测量前锁定 27 道可答题和 45 道缺资料题。两版在相同索引上共运行 288 次流式问答。**上轮 78.6% 的同题完成率没有在新产品上复现。**

| 指标 | pgvector 18.2 → 18.4 | Milvus 18.2 → 18.4 |
| --- | ---: | ---: |
| 可答题完成 | 1/27 → 1/27（3.7%） | 1/27 → 1/27（3.7%） |
| 严格正确 | 0/27 → 0/27 | 1/27 → 1/27 |
| 准确引用 | 0/2 → 0/2 | 1/2 → 1/2 |
| 误拒答 | 26 → 26 | 26 → 26 |
| 缺资料仍直接作答 | 1/45 → 1/45 | 1/45 → 1/45 |
| 72 题聊天模型调用 | 97 → 97 | 98 → 98 |
| 72 题总 Token | 47,809 → 47,858 | 48,272 → 48,572 |

两个后端都只有 11 道可答题在前五找齐证据，9 道将完整证据送入核验。18.4 的专门联合核验和章节补查在新题上均未触发。各组仅输出两条引用，全部能定位原文，但有的混淆了文件与文件夹或应用与面板。详见[失败分析和计分口径](benchmarks/enterprise/ROUND-18.5.md) · [逐题来源](benchmarks/enterprise/holdout/SOURCES.md) · [复现与离线汇总](benchmarks/enterprise/holdout/README.md)。

### 第十九轮 · 通用意图识别与证据选择

#### 19.1～19.2 首轮问答的结构化意图与自适应检索

对已有路径无法识别的独立提问，最多调用一次本地模型提取意图、对象、动作、约束和待查事项。检索保留用户原问和原有权限边界，按问题复杂度调整候选数量，从已授权片段中优先选择正文覆盖较好、内容互补的证据。常规使用说明问题按版本和章节筛选送审材料。控制台可查看理解结果、候选窗口及未入选原因。服务端开关 `GROUNDEDRUN_INTENT` 和 `GROUNDEDRUN_ADAPTIVE` 默认开启，分别控制分类与自适应检索。

在 18.5 的 72 条公开问题上重跑 18.4 和各开发版本。召回和完整率按 27 道可答题统计，调用和 Token 包含全部 72 道题。

| 指标 | pgvector 18.4 → 19.2 | Milvus 18.4 → 19.2 |
| --- | ---: | ---: |
| 证据 Recall@5 | 44.4% → 59.3% | 42.6% → 57.4% |
| 前五找齐证据 | 11/27 → 15/27 | 11/27 → 15/27 |
| 送审时证据齐全 | 9/27 → 10/27 | 9/27 → 10/27 |
| 可答题完成 | 1/27 → 5/27 | 1/27 → 5/27 |
| 严格正确 | 0/27 → 2/27 | 1/27 → 2/27 |
| 资料不足仍答 | 1/45 → 2/45 | 1/45 → 1/45 |
| 模型调用 | 97 → 68 | 98 → 70 |
| 总 Token | 47,567 → 21,531 | 48,559 → 22,466 |

每套后端的查询路数从 77 增至 149。两端各有 5 道题前五已找齐证据，经过筛选后送审材料仍有缺失。严格正确率只有 7.4%，仍需用全新产品检验泛化。详见[逐步对照与失败分析](benchmarks/enterprise/ROUND-19.2.md) · [复现步骤](benchmarks/enterprise/adaptive/README.md)。

#### 19.3～19.4 跨片段证据组合与语义核验

常规说明问答会比较最多两个备选来源。一个答案的原句来自同一文档版本，允许同章节的片段和满足关联条件的两个章节共同提供依据。程序先检查对象、限定条件、步骤覆盖和矛盾，再由模型选择完整的原文组。按原文顺序返回引用，运行记录里可以查看核验结论。

在同一批 72 个真实 Issue 上重新测量 19.2 和 19.4。完整率、完成率和严格正确率按 27 道可答题计算，聊天用量覆盖全部 72 题。

| 指标 | pgvector 19.2 → 19.4 | Milvus 19.2 → 19.4 |
| --- | ---: | ---: |
| 送审证据完整率 | 10/27（37.0%） → 14/27（51.9%） | 10/27（37.0%） → 14/27（51.9%） |
| 采纳证据完整率 | 3/27（11.1%） → 9/27（33.3%） | 3/27（11.1%） → 9/27（33.3%） |
| 可答题完成率 | 5/27（18.5%） → 8/27（29.6%） | 5/27（18.5%） → 8/27（29.6%） |
| 严格答案正确率 | 2/27（7.4%） → 8/27（29.6%） | 2/27（7.4%） → 8/27（29.6%） |
| 误拒答 | 22 → 19 | 22 → 19 |
| 资料不足仍答 | 2/45 → 0/45 | 1/45 → 0/45 |
| 聊天模型调用 | 68 → 52（−23.5%） | 70 → 52（−25.7%） |
| 总 Token | 21,489 → 14,952（−30.4%） | 22,465 → 15,101（−32.8%） |

两端各有 8 道题给出带引用且严格正确的回答，仍有 19 道误拒答。6 道需要多组证据的真实问题都没有在候选窗口中找齐资料。另用三个自编两步任务验证了同章节和跨章节组合，六个完整用例按顺序答全，六个缺步骤或来自不同手册的反例都拒答。受控用例单独统计，真实跨章节能力还需要继续验证。

[分步结果、失败分析与限制](benchmarks/enterprise/ROUND-19.4.md) · [受控对照](benchmarks/enterprise/results/19.4/layouts.csv) · [复算和运行步骤](benchmarks/enterprise/adaptive/README.md)

#### 19.5 主动补查与独立泛化评测

第一次核验未取得依据时，符合条件的操作类问题可补查一次。系统在重新校验权限和发布状态后，结合首次候选、原问题中的关键动作或技术词，在同一版本中寻找互补原文。最多送审 4 组、8 段、1,200 字符，最多增加一次模型核验。运行详情可查看补查词、锚点和相对位置。设置 `GROUNDEDRUN_RECOVERY=false` 可单独停用。

**原来未完成的 6 道多组证据题，两端均找齐并引用了全部标注组，完成 6 道，严格正确 5 道。** 剩下的反向代理配置题给出了两个示例，缺少实际地址之间的对应关系。六题是开发回归集的一部分。

以下比较本轮重测的 19.4 和修正后的 19.5。送审完整、完成和严格正确的分母为各组可答题。聊天调用和 Token 包含同组的缺资料题。

| 样本与后端 | 送审完整 | 回答完成 | 严格正确 | 调用 | Token |
|---|---:|---:|---:|---:|---:|
| 原 72 题 · pgvector | 14 → 20 / 27 | 9 → 15 / 27 | 8 → 13 / 27 | 52 → 64 | 14,912 → 18,466 |
| 原 72 题 · Milvus | 14 → 20 / 27 | 8 → 14 / 27 | 8 → 13 / 27 | 52 → 64 | 15,101 → 18,656 |
| 新 40 题 · pgvector | 8 → 9 / 18 | 6 → 7 / 18 | 2 → 3 / 18 | 27 → 28 | 9,090 → 9,368 |
| 新 40 题 · Milvus | 9 → 10 / 18 | 6 → 6 / 18 | 1 → 2 / 18 | 26 → 27 | 8,214 → 8,506 |

新增样本取自 MeterSphere、JumpServer 和 XXL-JOB 的官方文档及公开 Issue。首批 28 题首次盲测后，增加了目标值核验，避免将新增账号误当成配置同名账号。表中新增 40 题包含修正后重测的 28 题及另行冻结的 12 题。后 12 题的完成率和严格正确率均未提升。两端各 67 道缺资料题全部拒答，可答题仍存在部分回答和错误回答。

[盲测与修正后对照](benchmarks/enterprise/ROUND-19.5.md) · [新增题目来源](benchmarks/enterprise/supplement/SOURCES.md) · [复核和重跑](benchmarks/enterprise/supplement/README.md)

## 项目结构

```text
groundedrun/
├── apps/
│   ├── groundedrun-api/       Spring Boot 主服务
│   └── groundedrun-console/   Vue 管理控制台
├── benchmarks/enterprise/    公开业务文档、用户原问的来源清单与基线评测
├── docs/roadmap/              后续迭代设计与验收计划
├── infra/                     PostgreSQL、pgvector、MinIO 和 Milvus 的本地运行配置
├── tools/                     模型安装和原件迁移脚本
├── tests/                     集成回归、固定检索样例和引用评测
└── README.md
```

主服务的 `sources` 包负责在线来源连接、调度与同步记录，`knowledge` 包维护原文版本、索引和片段定位，`retrieval` 包提供向量检索、BM25、RRF 融合和本地重排序。`chat` 包将查询改写、检索、ReactAgent、引用校验与运行记录串成一次问答。`RunTrace` 记录各阶段数据，`RunCenter` 负责运行筛选和反馈管理。`evaluation` 包管理评测样例、后台任务、策略评分与日常问答统计。`experience` 包负责来源识别、模型提取、审核、版本管理、索引调度与召回追踪。`agent` 包提供知识库排查专用的只读工具、SSE 任务流、执行限制与审计。以后独立部署的 Java 或 Python 服务放在 `apps/` 下。

## v0.1 实现步骤

| 阶段 | 实现内容 | 验收标准 |
| --- | --- | --- |
| 1. 文档导入与索引 | 在「知识库」上传支持的文档，保留版本化原件和解析正文。按格式切分，给片段记录稳定 ID、所属版本和原文起止位置，生成向量后写入所选的 Milvus 或 pgvector。 | 页面可查看索引状态并重试失败任务。重复提交不会产生重复片段，新版本索引成功后才替换当前可检索版本。 |
| 2. 独立验证检索 | 用 `DocumentRetriever` 在用户有权访问的知识库内检索，返回排序后的片段及来源。用示例问题标明预期命中的原文。 | 输入问题就能检查正确段落是否命中，并按片段 ID 在指定版本中高亮原文。这个阶段即可单独评测检索质量。 |
| 3. 多轮问答与流式返回 | 每个会话使用稳定的 `threadId`，每次提问分配新的 `runId`。先检索，证据不足时允许 Agent 改写查询再检索一次，所有查询共用同一检索器。将运行事件转换为检索进度和答案增量，通过 SSE 返回。 | 问过“上海出差住宿上限是多少”后追问“杭州呢”，能结合上文检索杭州条款。资料不足时明确告知，生成中断时显示中断状态。 |
| 4. 引用校验与原文回看 | 给本轮送入模型的片段编号，校验回答中的每个引用编号后，保存与文档版本及位置的映射。点击引用时重新校验文档访问权限，在抽屉中展示并高亮原文。 | 只有通过校验的引用可点击。文档更新后，历史答案仍可定位到回答当时使用的原文。用示例逐条核对被引段落是否支持答案中的结论。 |
| 5. 运行记录与反馈 | 从接入检索时就按 `runId` 记录每次尝试，在本阶段串联成完整运行详情，并提供反馈入口。 | 从一条回答可以看到首次检索、查询改写、各次命中和最终引用，并能把用户纠错关联到该次运行。 |

## 为经验学习保留的数据

一次提问对应一个 `runId`，一次检索对应其中一个有序步骤。当前已保存会话、问题、所属知识库、模型、提示词版本、起止时间、状态、检索步骤、执行追踪、最终答案、引用和用户反馈。历史记录的读取仍按当前权限校验。

- **运行**：会话、问题、可检索的知识库范围、模型和提示词版本、耗时、完成或失败状态。
- **检索步骤**：实际查询词、命中片段及排名、最终送入模型的片段 ID。
- **结果和反馈**：最终回答、经校验的引用及原文版本、用户评价和具体纠错。

例如，首次查询“出差能住多少钱”未命中，改搜“住宿费限额”后找到了正确条款。现在可以从这类记录中提取并审核候选经验“用制度术语改写口语化的差旅问题”。开启经验辅助后，相似提问可复用这条建议。具体住宿金额仍从当次有权访问的制度原文中获取。可以在独立样例上检查这条经验对检索、回答和成本的影响。
