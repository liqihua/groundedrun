# GroundedRun

GroundedRun 是一个用 Java 构建的开源 Agent 项目。首版目标是让用户上传文档，用自然语言连续提问，看到答案流式生成，并能点击回答中的 `[1]` 回到支持该结论的原文。每次问答都有运行记录，可以查看 Agent 用了哪些检索词、找到了哪些片段、最终引用了什么。

**项目状态**　已支持从后台向 MinIO 上传 PDF、Word、Excel、Markdown 和纯文本、按文档更新版本、切换向量、关键词、混合检索和本地重排序，以及支持查询改写和原文引用的多轮流式问答。在「问答工作台」点击回答中的编号可回看当时版本的原文，打开「运行记录」可复盘每次检索和工具调用。「质量管理」支持从回答反馈和原文纠错建立评测数据集，批量对比检索策略，并通过质量看板追踪日常问答。后台支持多个知识库、成员角色与文档下架，可从 GitHub 和语雀手动或定时同步文档。会话、答案和运行记录按创建者及所属知识库隔离。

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

首版直接使用 Spring AI Alibaba 实现 RAG 和 Agent。原计划由 AssistantAgent 提供的经验学习能力调整到后续版本，首版先积累可追溯的运行数据。[Spring AI Alibaba 发布说明](https://github.com/alibaba/spring-ai-alibaba/releases/tag/v2.1.0.1) · [官方 RAG 示例](https://github.com/alibaba/spring-ai-alibaba/tree/v2.1.0.1/examples/bailian-rag) · [控制台模板](https://github.com/soybeanjs/soybean-admin-element-plus)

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

用 `admin` 和初始化密码登录管理后台。旧文档自动归入「默认知识库」，升级前的会话归该账号所有，旧文档、版本、片段和运行 ID 均保留。其他用户在登录页注册账号后，由所有者在「知识库 → 管理成员」输入用户名并授予角色。平台管理员可新建知识库，同名文件可以分别存放在不同库。

| 角色 | 在所属知识库内的操作 |
| --- | --- |
| 只读 | 查看文档和版本、下载原件、语义检索、发起问答、查看自己的历史会话与运行记录。 |
| 编辑 | 包含只读权限，并可上传新文档、更新版本和重试解析和索引。 |
| 所有者 | 包含编辑权限，并可管理成员和在线知识源、下架文档、迁移原件及重试本库的后端迁移任务。 |

- **撤销成员资格**后，服务端在该用户下一次访问时拒绝读取文档、版本、原件、会话和运行记录。保存过的引用链接同样受此检查。其他成员即使知道会话或运行 ID，也只能读取自己创建的会话。
- **下架文档**记录操作者和时间。所有检索模式统一排除已下架文档。新问答及同一会话中的追问都应用该条件，命中过已下架文档的旧轮次也会从模型上下文中移除。仍有权限的成员可打开旧答案的引用，核对当时版本或下载原件。
- **API 调用**先用 `POST /auth/login` 提交 JSON 格式的 `userName`、`password` 并保存服务端会话 Cookie。所有写请求都需设置 `X-GroundedRun: 1`。用 `GET /libraries` 查看有权访问的库，知识库和问答 API 通过 `?libraryId=<UUID>` 选择范围，省略时使用默认库。未登录返回 401，缺少成员资格或角色不足返回 403，跨库文档和他人的会话返回 404。
- 当前使用单个 API 实例的 HttpOnly 会话 Cookie，空闲 30 分钟过期。部署时让前端与 API 共享同一站点和 HTTPS 入口。

可在独立测试实例上运行 `python3 tests/test_library_access.py -v`。通过 `GROUNDEDRUN_TEST_API` 指向测试 API，使用 `GROUNDEDRUN_TEST_ADMIN_PASSWORD` 提供该实例的管理员密码。脚本会创建测试知识库和成员，用已配置的本地模型验证实际问答、下架和撤权。

## 使用本地知识库

登录后打开[知识库页面](http://127.0.0.1:5173/knowledge)，点击「上传新文档」。要更新同一份制度或工作簿，先选中文档，再点「上传新版本」。上传成功后即可下载该版本的原件。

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
| `POST /knowledge/documents?createOnly=true` | 创建文档，multipart 字段为 `file`。不带参数的旧接口保留按文件名导入、按哈希复用历史版本的语义。 |
| `POST /knowledge/documents/{id}/versions` | 为手动上传且仍在架的文档上传新版本。在线文档由所属知识源维护。 |
| `GET /knowledge/documents/{id}/versions/{versionId}` | 读取版本、解析状态、正文和片段位置。追加 `/original` 下载原件，已解析 PDF 可用 `/pdf#page=N` 在浏览器打开第 N 页（有库参数时将片段标识放在查询串后）。 |
| `POST /knowledge/documents/{id}/versions/{versionId}/retry-parse` | 所有者或编辑重试所选版本失败的解析任务，沿用原件和版本 ID。 |
| `POST /knowledge/documents/{id}/versions/{versionId}/retry-index` | 重试最新版本在当前检索后端的失败任务。 |
| `POST /knowledge/documents/{id}/withdraw` | 所有者下架文档，重复调用保留首次下架记录。 |
| `GET /knowledge/documents/index-status` | 查询实际后端、目标后端、待处理及失败任务数。 |

### 从本地原件和 pgvector 迁移

1. 用新版 API 和 `minio-milvus` 配置启动同一个业务库。升级会从旧索引恢复片段 ID 和索引进度。切换期间现有可检索版本继续由 pgvector 提供，新上传进入当前和目标后端的任务队列。
2. 后台将已有文档的可检索版本及最新上传版本补入目标库。每批使用固定片段 ID 写入 Milvus，结束时以强一致读取核对数量。目标覆盖所有已发布文档后，API 自动切换检索。可在「知识库」查看实际后端，修复服务后点击「重试迁移任务」。
3. 在仍可访问原本地文件的 API 上运行 `python3 tools/migrate-originals.py --api http://127.0.0.1:8080`。脚本提示输入所有者密码，可用 `--library-id` 选择知识库。脚本逐版复制，本地读取和 MinIO 回读均校验 SHA-256，成功后才更新版本位置。重跑会跳过已迁移版本，本地副本保留。
4. 回切向量后端时，将 `GROUNDEDRUN_VECTOR_BACKEND` 设为 `pgvector` 并重启 API。切换沿用相同的补建及发布机制。若数据库最初以纯 Milvus 模式创建，先在该数据库安装 `vector` 扩展，再执行 `infra/pgvector-tables.sql`。各 API 实例应使用相同的目标配置。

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
| `hybrid` | 按片段 ID 去重，对两路候选执行倒数排名融合（RRF）。同分时优先向量排名，再按关键词排名。 | 每路排名从 1 开始，贡献 `1 / (60 + 排名)`，未命中贡献 0。两路相加得到 RRF 分。 |
| `rerank` | 取经过权限、版本与编号过滤的 RRF 前 12 条，由本地交叉编码器重新排序，选前 5 条。 | 重排分是模型输出的原始 logit，可为负数，分数越高越相关。同分保留 RRF 顺序。 |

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

在[问答工作台](http://127.0.0.1:5173/chat)打开「查询改写」，可以同时打开「本地重排序」。两个开关默认关闭。改写复用当前 Ollama 聊天模型，无需另装模型或重建索引。手动调用 `POST /knowledge/search` 仍按输入的检索词查询。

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
4. 运行记录显示原问题、改写状态、参考轮数、耗时、每次检索词、排名和最终引用。SSE 先发 `rewriting` 和 `rewrite`，再逐次发 `search`。通过 `GET /chat/runs/{runId}` 可读取 `rewrite` 和 `searches`。状态包括 `applied`、`unchanged`、`invalid`、`unavailable`。旧记录和未启用的轮次没有改写计划。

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

检查异常回退时，另启隔离 API，将该实例的 `GROUNDEDRUN_OLLAMA_URL` 设为 `http://127.0.0.1:18174`，再运行 `python3 tests/check_rewrite_fallback.py -v`。脚本在本机模拟无效输出、改错编号、遗漏数字、重复检索词、超时及错误引用。正常问答和评测仍使用真实 Ollama 服务。

### 多轮流式问答

打开[问答工作台](http://127.0.0.1:5173/chat)，在同一会话中提问和追问。回答中的 `[1]` 等编号在服务端校验后可点击，打开「知识库」中对应版本并高亮当时的片段。文档更新后，历史答案的引用仍指向旧版本。

- 工作台首次检索及 Agent 补充检索默认使用混合模式，按本轮开关决定是否重排。关闭查询改写时，首次检索会给短追问补上上一轮的问题，Agent 可参考最近四轮已完成的对话。开启时，首次检索执行一至四条查询，Agent 只参考历史提问。本轮事实依据来自当次检索。
- 每条检索词记录最多五条命中，取前三条作为核验候选。单条查询最多核验三个片段，多条查询合并后最多核验四个片段。BM25 命中的片段可以直接进入核验，仅向量命中的片段要求余弦相似度至少为 0.40。这个阈值不用于 BM25、RRF 或重排分。本地模型先检查资料是否覆盖当前问题中的对象和条件，并从服务端列出的原句中选择证据。服务端按所选编号从对应片段取回原句，保留原始空白和数值，再给 Agent 使用的摘录编号。Spring AI Alibaba 的 `ReactAgent` 依据这些摘录生成答案，必要时调用 `searchKnowledge` 改写查询再检索一次。每轮最多两次证据核验、两次 Agent 模型调用。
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

在数据集点击「开始评测」，或进入[质量管理 → 评测任务](http://127.0.0.1:5173/quality/jobs)选择数据集和策略。可选混合检索（`hybrid`）、混合加重排（`rerank`）、混合加改写（`rewrite`）及两者同时启用（`rewrite_rerank`）。上面的三道题勾选四种策略会执行 12 次问答，每次都使用独立会话和 `runId`，复用正常问答的检索、证据核验、ReactAgent 和引用校验。模型只收到问题、可选上文和检索证据，不接收预期答案或标注片段列表。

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

## 项目结构

```text
groundedrun/
├── apps/
│   ├── groundedrun-api/       Spring Boot 主服务
│   └── groundedrun-console/   Vue 管理控制台
├── infra/                     PostgreSQL、pgvector、MinIO 和 Milvus 的本地运行配置
├── tools/                     模型安装和原件迁移脚本
├── tests/                     集成回归、固定检索样例和引用评测
└── README.md
```

主服务的 `sources` 包负责在线来源连接、调度与同步记录，`knowledge` 包维护原文版本、索引和片段定位，`retrieval` 包提供向量检索、BM25、RRF 融合和本地重排序。`chat` 包将查询改写、检索、ReactAgent、引用校验与运行记录串成一次问答。`RunTrace` 记录各阶段数据，`RunCenter` 负责运行筛选和反馈管理。`evaluation` 包管理评测样例、后台任务、策略评分与日常问答统计。以后独立部署的 Java 或 Python 服务放在 `apps/` 下。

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

例如，首次查询“出差能住多少钱”未命中，改搜“住宿费限额”后找到了正确条款。后续可以从这类记录中提取候选经验“用制度术语改写口语化的差旅问题”，经审核后供相似任务检索，并用同一批样例比较启用前后的命中率和引用正确率。具体住宿金额仍从当次有权访问的制度原文中获取。
