# 18.5 独立泛化评测复现

[结果和限制](../ROUND-18.5.md) · [逐题来源](SOURCES.md) · [题目清单](questions.json) · [证据组合](evidence.json) · [回答复核](reviews.json)

## 准备

在本次提交的仓库根目录操作。需要 Python 3.11+、已登录的 GitHub CLI、项目的 Java 和 Maven 环境，以及[独立测试服务](../README.md#复现)。本地 Ollama 监听 11434，模型为 `qwen3:1.7b`。每个后端独占 SQL 数据库、Lucene 目录、API 和计量端口。使用测试专用的 MinIO 桶及 Milvus 集合。首次启动前在 pgvector 测试库启用 `vector` 扩展。

```bash
set -e
umask 077
W=$(mktemp -d "$HOME/groundedrun-18.5.XXXXXXXX")
H=benchmarks/enterprise/holdout
git worktree add --detach "$W/before" 91cd908fb673e1358ca392a6050cac77341a73bb
git worktree add --detach "$W/after" dd4027bc5939d9bf837765cd9ae2c6c955f5f7c4
(cd "$W/before/apps/groundedrun-api" && mvn verify)
(cd "$W/after/apps/groundedrun-api" && mvn verify)
python3 "$H/material.py" collect "$W"
```

收集脚本核对 GitHub 提交树的文件路径、Git blob、文档 SHA-256、Issue 类型、创建日期及标题 SHA-256。上游标题如有编辑，须使用保留的原始缓存复现。解析和上传均按普通 Markdown 处理，不执行其中的代码。原件、标题、原始回答和复核工作表仅放在仓库外。

## 运行

下例为 pgvector。第二次改为 `db=mv`、`backend=milvus`、`port=18232` 和 `meter=18332`，使用相同的 `W`。启动前另行配置 `SPRING_DATASOURCE_URL`、`GROUNDEDRUN_MINIO_BUCKET`、`GROUNDEDRUN_MILVUS_COLLECTION`、`GROUNDEDRUN_ADMIN_PASSWORD` 及服务凭据。每套 API 使用其专属的计量器，计量器只统计本机 Ollama 的聊天请求及用量，不保留提示词。

```bash
db=pg
backend=pgvector
port=18231
meter=18331
export SERVER_PORT="$port" GROUNDEDRUN_TEST_API="http://127.0.0.1:$port"
export GROUNDEDRUN_STORAGE_BACKEND=minio GROUNDEDRUN_VECTOR_BACKEND="$backend"
export GROUNDEDRUN_LUCENE_DIR="$W/lucene-$db" GROUNDEDRUN_CHAT_MODEL=qwen3:1.7b
export GROUNDEDRUN_TEST_ADMIN_PASSWORD="$GROUNDEDRUN_ADMIN_PASSWORD"
export GROUNDEDRUN_OLLAMA_URL="http://127.0.0.1:$meter"
python3 benchmarks/enterprise/cross_product/meter.py --port "$meter" &
# 用上述环境启动 before 构建的 API 并等待健康检查通过
python3 "$H/material.py" index "$W" --backend "$db"
python3 "$H/trial.py" "$W" --backend "$db" --release 18.2 --checkout "$W/before" --meter "$meter"
# 停止 before 的 API，保留数据库、集合、索引与计量器，启动 after 构建的 API
python3 "$H/trial.py" "$W" --backend "$db" --release 18.4 --checkout "$W/after" --meter "$meter"
```

运行器核对工作树和问答运行记录中的提示词版本。运行的 JAR 须来自相应工作树。每题只录入一次，已完整记录的题可跳过。若某题已发起但未完整落盘，脚本会中止，避免无声重跑后选择有利结果。请保留中断记录并单独标明新一轮测量。

## 离线复核

两套后端、两个版本都完成后再生成复核表。表中按题号、答案、引用页、序号和原文摘录去重，隐藏后端和版本。对照题目与原文，检查是否回答所问对象、约束和操作，记录完整性 `full`、实际支撑回答的引用编号 `supports` 和理由 `note`。已发布的签名可直接评分。若重新生成的回答发生变化，按相同口径为新签名评分，另存只含本次全部签名及 `id/full/supports/note` 的私有 JSON，并在评分时传入 `--reviews "$W/reviews.json"`。

```bash
python3 "$H/assess.py" review "$W"
python3 "$H/assess.py" score "$W"
python3 -m unittest discover -s "$H"
```

评分器离线检查快照、UTF-16 片段边界、检索路径、章节锚点、核验决策、答案编号、引用原文、事实覆盖和计量一致性。导出 `$W/pgvector.csv` 和 `$W/milvus.csv`。公开逐题表只包含稳定的题目与片段编号、审核签名、状态和数值。`hit`、`complete5`、`complete20` 和 `complete_with_section` 只在可答题上汇总。`stage` 是依据标注片段做的定位提示，不能证明失败原因。计量包括所有成功和拒答请求，不含本地向量计算。在仓库根目录运行以下命令可以直接从公开逐题表复算总数、各产品计数、逐题增益和退步，不需要模型或私有工作区。

```bash
python3 benchmarks/enterprise/holdout/assess.py public
```
