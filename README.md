# GroundedRun

GroundedRun 是一个用 Java 构建的开源 Agent 项目。首版目标是让用户上传文档，用自然语言连续提问，看到答案流式生成，并能点击回答中的 `[1]` 回到支持该结论的原文。每次问答都有运行记录，可以查看 Agent 用了哪些检索词、找到了哪些片段、最终引用了什么。

**项目状态**　已支持 MD/TXT 导入、版本管理和自然语言检索。控制台默认打开本机知识库，点击检索结果可查看并高亮该版本的原文。账号权限和流式问答在后续迭代接入。

## 技术栈

| 部分 | 首版选型 | 用途 |
| --- | --- | --- |
| 问答服务 | Java、Spring Boot、Spring AI Alibaba `2.1.0.1` | `DocumentRetriever` 检索证据，`ReactAgent` 结合会话上下文调用检索工具，服务端通过 SSE 推送进度和答案。 |
| 数据存储 | PostgreSQL + pgvector | 保存文档版本、片段向量、会话、答案引用和运行记录。 |
| 管理控制台 | `soybean-admin-element-plus`，Vue 3、TypeScript、Element Plus、Pinia | 提供「知识库」和「问答工作台」两个菜单，复用模板的路由、权限和组件体系。 |

首版直接使用 Spring AI Alibaba 实现 RAG 和 Agent。原计划由 AssistantAgent 提供的经验学习能力调整到后续版本，首版先积累可追溯的运行数据。[Spring AI Alibaba 发布说明](https://github.com/alibaba/spring-ai-alibaba/releases/tag/v2.1.0.1) · [官方 RAG 示例](https://github.com/alibaba/spring-ai-alibaba/tree/v2.1.0.1/examples/bailian-rag) · [控制台模板](https://github.com/soybeanjs/soybean-admin-element-plus)

首版选 PostgreSQL + pgvector，是为了让文档版本、引用和片段向量共用一个本地数据库。开发阶段可以直接用 SQL 验证相似度排序，数据增长后可按需添加 HNSW 或 IVFFlat 索引。[pgvector 官方说明](https://github.com/pgvector/pgvector#readme)

## 本地启动

需要 JDK 21、Maven 3.9、Node.js 22.12+、pnpm 10.32.1 以及带 Compose 的 Docker。先启动 Docker 引擎，使用 Colima 时可运行 `colima start`。以下三组命令分别在仓库根目录的新终端执行。

**1. 启动 PostgreSQL 17 与 pgvector。** 若本机使用独立 Compose 命令，请将 `docker compose` 换为 `docker-compose`。

```sh
docker compose -f infra/compose.yaml up -d --wait
docker compose -f infra/compose.yaml exec -T postgres psql -U groundedrun -d groundedrun -c "SELECT '[1,0]'::vector <-> '[0,1]'::vector AS l2_distance;"
```

数据库绑定在 `127.0.0.1:15432`，库名和用户均为 `groundedrun`。首次启动会在持久卷中启用 `vector` 扩展。若要调整端口或初始密码，请在启动数据库和 API 的终端设置相同的 `GROUNDEDRUN_DB_PORT` 和 `GROUNDEDRUN_DB_PASSWORD`。

**2. 启动 API。** 语义检索在本机运行，无需模型 API Key。

```sh
cd apps/groundedrun-api
mvn spring-boot:run
```

健康检查包含 JDBC 数据源，访问 [API 健康检查](http://127.0.0.1:8080/actuator/health) 可查看整体状态。

**3. 启动控制台。**

```sh
cd apps/groundedrun-console
pnpm install --frozen-lockfile
pnpm dev
```

打开 [GroundedRun 管理控制台](http://127.0.0.1:5173/)。可通过 [开发代理健康检查](http://127.0.0.1:5173/proxy-default/actuator/health) 核对控制台到 API 的连通性。模板来源为 [SoybeanAdmin Element Plus](https://github.com/soybeanjs/soybean-admin-element-plus/tree/e8184e69fc745353a1634f5a6d467bffa7513259)。

停止前后端时在对应终端按 Ctrl+C。运行 `docker compose -f infra/compose.yaml down` 可停止数据库并保留数据卷。

## 使用本地知识库

打开[知识库页面](http://127.0.0.1:5173/knowledge)，上传 UTF-8 编码的 `.md` 或 `.txt` 文件。单文件上限为 2 MiB、5000 个片段。导入在当前请求内完成，成功后可切换版本，点击任一片段查看高亮的原文。

- 当前是单用户本地知识库。文件名是上传来源的标识。同名文件内容变化时新增版本，重复上传相同字节时复用原版本；重新上传旧内容可打开旧版并保留当前最新版。
- PostgreSQL 保存来源类型、来源标识、版本、SHA-256、存储键和片段位置。原件按内容哈希保存在 `~/.groundedrun/originals`，可用 `GROUNDEDRUN_STORAGE_DIR` 指定目录。迁移或备份时应同时保留数据库和原件目录。
- TXT 按空行分段；Markdown 额外识别 `#` 至 `######` 的标题层级和围栏代码块。长段最多每 1600 个 UTF-16 单元切分一次，定位使用原文的左闭右开区间，保留换行和空白。
- API 入口为 `/knowledge/documents`：GET 列出文档，POST 以 multipart 字段 `file` 上传。GET `/{documentId}/versions` 返回该文档的版本；再追加 `/{versionId}` 获取该版本的正文与片段位置。

### 自然语言检索

上传完成后，版本状态从“索引中”变为“可检索”。在知识库输入问题，例如“外地出差住酒店可以报销多少？”，会按余弦相似度列出最多五个原文片段。点击结果可打开其文档、版本和片段；相关性排名本身不代表文档足以回答问题。

API 使用 Spring AI 的 `DocumentRetriever` 和 pgvector 的精确余弦距离排序。量化版 **BGE-small-zh-v1.5** 通过 LangChain4j 的 ONNX 适配器在 Java 进程内生成 512 维向量。首次 Maven 构建会下载模型和推理依赖，此后索引与查询使用本地 CPU，不向模型服务发送正文。[模型说明](https://huggingface.co/BAAI/bge-small-zh-v1.5) · [Java 推理适配器](https://docs.langchain4j.dev/apidocs/dev/langchain4j/model/embedding/onnx/bgesmallzhv15q/BgeSmallZhV15QuantizedEmbeddingModel.html)

- 启动后自动为每份已上传文档的最新版本补建索引。新上传的版本按批次处理，重启可从已经提交的片段继续。相同标题路径和片段正文共用模型版本对应的向量缓存。
- 每份文档只检索最近完成索引的一个版本。新版本索引期间或失败时，旧的可检索版本继续生效；可在文档详情中重试失败的最新版本。
- `POST /knowledge/search` 接收 `{"question":"…"}`，返回片段正文、余弦相似度、文档 ID、版本 ID 和片段 ID。检索结果引用的版本固定，后续文档更新不会改变已返回结果的定位。

## 项目结构

```text
groundedrun/
├── apps/
│   ├── groundedrun-api/       Spring Boot 主服务
│   └── groundedrun-console/   Vue 管理控制台
├── infra/                     本地运行环境，如 PostgreSQL + pgvector
├── examples/                  规划中：示例文档、测试问题和预期引用
└── README.md
```

主服务内部按职责组织为 `knowledge`（导入和索引）、`retrieval`（检索）、`chat`（会话和流式问答）、`citation`（原文定位）和 `run`（运行记录）。以后独立部署的 Java 或 Python 服务放在 `apps/` 下，按需执行的评测脚本等工具放在 `tools/` 下。

## v0.1 实现步骤

| 阶段 | 实现内容 | 验收标准 |
| --- | --- | --- |
| 1. 文档导入与索引 | 在「知识库」上传 Markdown 或纯文本，保留版本化原文。按标题和段落切分，给片段记录稳定 ID、所属版本和原文起止位置，生成向量后写入 pgvector。 | 页面可查看索引状态并重试失败任务。重复提交不会产生重复片段，新版本索引成功后才替换当前可检索版本。 |
| 2. 独立验证检索 | 用 `DocumentRetriever` 在用户有权访问的知识库内检索，返回排序后的片段及来源。用示例问题标明预期命中的原文。 | 输入问题就能检查正确段落是否命中，并按片段 ID 在指定版本中高亮原文。这个阶段即可单独评测检索质量。 |
| 3. 多轮问答与流式返回 | 每个会话使用稳定的 `threadId`，每次提问分配新的 `runId`。先检索，证据不足时允许 Agent 改写查询再检索一次，两次共用同一检索器。将运行事件转换为检索进度和答案增量，通过 SSE 返回。 | 问过“上海出差住宿上限是多少”后追问“杭州呢”，能结合上文检索杭州条款。资料不足时明确告知，生成中断时显示中断状态。 |
| 4. 引用校验与原文回看 | 给本轮送入模型的片段编号，校验回答中的每个引用编号后，保存与文档版本及位置的映射。点击引用时重新校验文档访问权限，在抽屉中展示并高亮原文。 | 只有通过校验的引用可点击。文档更新后，历史答案仍可定位到回答当时使用的原文。用示例逐条核对被引段落是否支持答案中的结论。 |
| 5. 运行记录与反馈 | 从接入检索时就按 `runId` 记录每次尝试，在本阶段串联成完整运行详情，并提供反馈入口。 | 从一条回答可以看到首次检索、查询改写、各次命中和最终引用，并能把用户纠错关联到该次运行。 |

## 为经验学习保留的数据

一次提问对应一个 `runId`，一次检索对应其中一个有序步骤。首版保留以下信息，便于以后复盘和评测。

- **运行**：会话、问题、可检索的知识库范围、模型和提示词版本、耗时、完成或失败状态。
- **检索步骤**：实际查询词、命中片段及排名、最终送入模型的片段 ID。
- **结果和反馈**：最终回答、经校验的引用及原文版本、用户评价和具体纠错。

例如，首次查询“出差能住多少钱”未命中，改搜“住宿费限额”后找到了正确条款。后续可以从这类记录中提取候选经验“用制度术语改写口语化的差旅问题”，经审核后供相似任务检索，并用同一批样例比较启用前后的命中率和引用正确率。具体住宿金额仍从当次有权访问的制度原文中获取。
