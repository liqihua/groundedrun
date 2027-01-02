# 20.4 运行中撤权与后台隔离

[能力清单](../../README.md#能力清单) · [第二十轮设计](round-20.md) · [20.3 工作空间管理](round-20.3.md) · [V24 迁移](../../apps/groundedrun-api/src/main/resources/db/migration/V24__execution_scopes.sql)

一个账号可以在甲公司编辑手册，同时在乙公司只读。甲公司撤权后，该账号在甲公司的旧请求和任务不能通过重新加回成员继续执行。乙公司的授权、历史和检索不受影响。工作空间归档及租户停用也会使原范围内的执行身份失效。

## 执行和发布

- [执行权限检查](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/access/WorkAccess.java)核对租户、空间、库、账号和当次授权。库角色改变时更新授权 ID，删除再授权也会取得新 ID。归档和停启会更新上级状态标识。即使操作前后角色相同，旧任务仍会失效。
- 写入队列时记录 `work_scope`。个人任务保留发起人，定时同步及已发布版本的后端补建使用限定到所属库的服务身份。超时恢复沿用原任务身份。跨后端复制尚未完成的索引任务时沿用原授权。
- 发布时在同一事务对所属租户行加共享锁，重新查询授权。管理操作先取得同一行的排他锁。若撤权先提交，旧任务不能提交业务结果。已在撤权前提交的结果按历史数据保留。模型推理和远端读取期间不持有这把发布锁。
- [普通内容响应](../../apps/groundedrun-api/src/main/java/io/github/liqihua/groundedrun/access/ContentAdvice.java)在序列化前再次检查，避免慢查询读到旧授权。正文、原件和引用仍按所属库、文档和版本定位。个人资源还需匹配本人。

| 通路 | 权限变化后的行为 |
| --- | --- |
| 问答与检索 | 对初次检索、重排、跨章节和主动补查复核。进入模型、记录命中、下发正文和提交答案时检查授权。被中断的问答标记为 `failed`，不发布最终答案和引用。 |
| Agent | 规划、工具分派、执行结果、后续步骤和最终报告复核。授权失效时尝试取消正在执行的工具，记录 `blocked`。重新授权后旧澄清选项仍然失效。 |
| 原件与解析 | 未提交的存储写入有持久清理记录。清理前按存储位置与键检查全部版本，共用的原件继续保留。解析中断回滚正文和片段，允许有权限的编辑重新发起。 |
| pgvector、Milvus、Lucene | 检索按本库可见的已发布版本限定。失效的索引批次不能转为 `ready`。清理任务按后端和版本移除未发布向量，清理成功前不允许重新写入。 |
| 知识源 | 手动、重试、定时与超时恢复分别核对身份。停用或归档期间不产生新的定时同步。远端返回后复核，未提交的变更回滚，已提交的其他文档保留。 |
| 反馈、经验与评测 | 写入前复核，经验向量发布时检查当前可见版本。评测在领取、逐题执行、结果落库和完成时复核。旧任务停止评分，保留此前已提交的结果。 |

问答正文生成和 Agent 另有每 500 毫秒一次的授权检查，用于处理长时间没有新事件的模型连接。此间隔不代表端到端撤权时延上限。已发出的字节无法追回，已发给模型或上游服务的请求也可能继续计算。外部存储清理失败后会重试。管理审计、发布演练和性能开销见 [20.5](round-20.5.md)。

## 升级注意事项

1. 先停止旧实例和后台消费者，备份数据库、原件和外部索引。各套数据库应使用独立的原件目录或桶、Milvus 集合和 Lucene 目录，避免跨实例清理同一存储键。
2. 在隔离副本运行 Flyway。V23 及更早版本没有完整的任务授权快照。V24 将旧的待解析、待索引、待执行或运行中的同步及评测任务标记为失败。完成的版本、问答、引用和评测记录继续保留。
3. 核对旧库和授权，按需重试解析、索引、知识源同步或重新发起评测。重试只采用当前有效授权。生产多租户开放前按[发布检查](round-20.5.md#生产发布与恢复)逐项核验。

## 验证结果

使用独立的 PostgreSQL 17、MinIO、pgvector 或 Milvus 和合成材料。常规回归使用本地 Ollama `qwen3:1.7b`。中断测试使用本地可暂停的模型与 GitHub 响应，实际调用 API、数据库、向量后端及 MinIO。

| 检查 | pgvector | Milvus |
| --- | --- | --- |
| [租户](../../tests/test_tenant_access.py)及[工作空间](../../tests/test_workspace_access.py)权限 | 11/11 | 11/11 |
| [运行中断与撤权](../../tests/test_runtime_access.py) | 10/10 | 10/10 |
| [真实重启](../../tests/check_runtime_restart.py) | 通过 | 通过 |

中断测试在指定调用点暂停，覆盖模型静默、首段正文已发、工具读取中归档、原件写入后撤权、解析中角色降级、写入向量后停租、远端取文档时归档、同步超时恢复、执行及排队中的评测、慢查询和数据集写入。对照库保留不同金额，验证正常访问。向量测试在提交前停租再恢复，直接检查对应后端的残留记录为零，然后重试成功。

- Maven 验证通过 125 项。单租户兼容模式通过 61 项问答、Agent、检索、质量和经验回归，另通过 5 项本地模拟 GitHub、语雀的同步回归。
- 从 [V23](https://github.com/liqihua/groundedrun/tree/bc3b57e6249f42214955977ba465b516635aa4c8) 升级，[快照](../../tests/tenant_snapshot.sql)核对 34 张原业务表、48 行已有数据，旧业务列指纹和行数一致。回放授权、知识源、评测、会话、引用、版本和原件通过。
- 另一份 V23 样本含 2 个待解析版本和 1 项排队同步。升级后均被阻止，重新授权解析后两版均可检索。随后从 pgvector 切换到 Milvus，两库各自命中原版本与正确的 450 元、880 元标准。
- 在 V24 入队后撤权并恢复，再真正停止和启动 API。两种后端均拒绝旧解析、旧同步，另一租户排队的文档正常完成索引。重新发起解析可成功。

## 复现方法

仅在可销毁的独立环境运行。脚本会写入测试业务数据，持有表锁并临时创建测试触发器。按[本地启动](../../README.md#本地启动)配置数据库、MinIO、向量后端及模型。所有命令在仓库根目录执行。API 和测试进程分别设置相同的环境变量，另设置测试管理员密码 `GROUNDEDRUN_TEST_ADMIN_PASSWORD`。两种后端分开执行。

```sh
export GROUNDEDRUN_MULTI_TENANT=true
export GROUNDEDRUN_TEST_MULTI_TENANT=1
export GROUNDEDRUN_TEST_API=http://127.0.0.1:8080
export GROUNDEDRUN_SOURCES_GITHUB_API=http://127.0.0.1:18172
export GROUNDEDRUN_SOURCES_POLL_MS=350
export GROUNDEDRUN_INDEX_DELAY_MS=400

# API 使用正常本地模型
PYTHONPATH=tests python3 -B -m unittest -v test_tenant_access test_workspace_access

# 停止 API，设置下列变量后重启。端口 18172 和 18174 由测试脚本监听。
export GROUNDEDRUN_OLLAMA_URL=http://127.0.0.1:18174
export GROUNDEDRUN_TEST_RUNTIME=1
export GROUNDEDRUN_TEST_PG_CONTAINER=gr204isolated-postgres-1
export GROUNDEDRUN_TEST_DB=groundedrun
# 使用 Milvus 时改为测试实例的实际端口和集合名
export GROUNDEDRUN_MILVUS_PORT=29530
export GROUNDEDRUN_MILVUS_COLLECTION=gr204_milvus
PYTHONPATH=tests python3 -B -m unittest -v test_runtime_access
```

数据库容器名和库名要匹配该 API 的隔离实例，脚本通过容器内的 `psql` 以 `groundedrun` 账号检查。重启演练先将 API 的 `GROUNDEDRUN_INDEX_DELAY_MS`、`GROUNDEDRUN_SOURCES_POLL_MS` 都设为 `600000`，等待首次空轮询结束。

```sh
manifest=$(mktemp)
python3 -B tests/check_runtime_restart.py seed "$manifest"
# 停止 API，恢复正常轮询间隔，连接同一测试数据库和存储重新启动
python3 -B tests/check_runtime_restart.py verify "$manifest"
```
