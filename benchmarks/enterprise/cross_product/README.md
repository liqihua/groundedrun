# 17.5 跨产品评测复现

[结果与限制](../ROUND-17.5.md) · [来源清单](sources.json) · [题目索引及预标事实](questions.json) · [回答复核](reviews.json)

## 样本

- [RAGFlow](https://github.com/infiniflow/ragflow/tree/e16e0b6f7a40dbe8fb59a5fe0f2792964037a441) 使用 116 份官方文件，包含英文文档和中文 README。按 [17.2 时预留的清单](../reserved.json) 保留 30 条 Issue 标题及顺序。#5895 和 #5896 去掉重复的问题标签后相同。两者都计入原始样本，不视为独立的两次泛化证据。
- [MaxKB](https://github.com/1Panel-dev/MaxKB/issues) 使用 30 条公开 Issue 标题和 [89 份官方中文资料](https://github.com/1Panel-dev/MaxKB-docs/tree/74db868ca2590a3f24f748ba835fb4b664095db6)。在 2026 年以前创建的中文问题中按用法、设置、导入导出、知识库和故障等主题选样，未做随机抽样。两组只输入标题，不提供 Issue 正文、评论、用户实例或参考答案。
- 单独提取 MaxKB 官方 FAQ 的 20 个标题，去掉 Markdown 标记和章节编号。题面与正文标题高度重合，衡量从章节取得答案的能力，不代表自然改写后的泛化能力。
- 录入前标注参考页及必要事实。参考页包括部分相关的排查方向。`facts` 非空表示能从固定文档回答，包括 RAGFlow 4 题、MaxKB 10 题和 FAQ 20 题。其余 46 题可能缺现场信息、完整问法、版本或直接文档依据。它们仍参与检索、调用与回答边界检查，不把全部拒答自动判对。
- 两套后端分别建立两个隔离知识库，RAGFlow 有 8,221 个片段，MaxKB 有 2,262 个。每个产品四次评测共用同一套文档、版本和片段 ID。输入指纹为 `ddb58689254d004ee3ad1695745fb5cbe2b691d4f3ac255b7104eb431d4a8a98`。题面哈希校验保留首尾空白，接口按既有行为去除首尾空白。

## 准备

在本次提交的仓库根目录按[独立服务要求](../README.md#复现)准备 Python 3.11+、GitHub CLI、PostgreSQL、MinIO、向量后端及 Ollama。每个后端使用单独的 SQL 数据库、Lucene 目录、API 和计量端口，Milvus 使用单独集合。MinIO 使用测试专用桶。只对本地一次性环境执行。原件、标题、运行信息和评审工作表留在仓库外。

```bash
set -e
umask 077
X=benchmarks/enterprise/cross_product
W=$(mktemp -d "$HOME/groundedrun-17.5.XXXXXXXX")
BASE=e3fbef29c81fecb0d8c9b055840f17370262d881
FIRST=d674c383aff2b3c44a49413a6a9e87a4c1c1a62c
INTERIM=48ca257662877c0e49fe69cb663829ccdcb96581
NEW=fc8dd8f27d09b426b3a942dfbdc42de4ec7b02f2
python3 "$X/run.py" collect "$W"
python3 "$X/test_cross_product.py"
python3 "$X/meter.py" --port 18321 &
```

计量器只监听回环地址，只转发 `/api/chat` 到本地 11434，保存模型名和输入输出计数。API 进程设置 `GROUNDEDRUN_OLLAMA_URL=http://127.0.0.1:18321`。使用 `qwen3:1.7b`，不要让其他流量进入该计量端口。脚本对每题先跑诊断 Agent 的自动和低成本模式，再开一个独立会话做流式问答，关闭经验、改写和重排序。计数包含模型原生的每次请求，不计算向量编码和 BM25。

## 成对运行

`run.py` 校验当前暂存区 API 树，并拒绝未暂存或未跟踪的 API 改动。保留主工作区，使用独立工作树运行基线。四个版本使用同一个 17.5 评测器。

```bash
git worktree add --detach "$W/baseline" f83078326333826b1c24dbe3a55ce381bd6b75db
cp -R "$X" "$W/baseline/benchmarks/enterprise/"
cp benchmarks/enterprise/corpus.py "$W/baseline/benchmarks/enterprise/"
git worktree add --detach "$W/first" bb23783556c21f936d92808e33f4833699850d49
cp -R "$X" "$W/first/benchmarks/enterprise/"
cp benchmarks/enterprise/corpus.py "$W/first/benchmarks/enterprise/"
git worktree add --detach "$W/interim" 2c310fa22279148b53b5cefdc194abaa32fe1acb
cp -R "$X" "$W/interim/benchmarks/enterprise/"
cp benchmarks/enterprise/corpus.py "$W/interim/benchmarks/enterprise/"
(cd "$W/interim/apps/groundedrun-api" && mvn verify)
(cd "$W/baseline/apps/groundedrun-api" && mvn verify)
(cd "$W/first/apps/groundedrun-api" && mvn verify)
(cd apps/groundedrun-api && mvn verify)
export GROUNDEDRUN_TEST_API=http://127.0.0.1:18221
# 另行设置 GROUNDEDRUN_TEST_ADMIN_PASSWORD，启动对应的基线 API
python3 "$X/run.py" index "$W" --backend pg
(cd "$W/baseline" && python3 "$X/run.py" measure "$W" --tree "$BASE" --backend pg --meter 18321)
# 切换到 first 工作树构建的初测 API，保留索引和数据库
(cd "$W/first" && python3 "$X/run.py" measure "$W" --tree "$FIRST" --backend pg --meter 18321)
# 切换到 interim 工作树构建的 17.5b API
(cd "$W/interim" && python3 "$X/run.py" measure "$W" --tree "$INTERIM" --backend pg --meter 18321)
# 再切换到修正后的 17.5 API
python3 "$X/run.py" measure "$W" --tree "$NEW" --backend pg --meter 18321
```

对 Milvus 重复这组步骤，使用 `--backend mv`、独立 API 和另一个计量器。脚本不替换被编辑的标题，不自动重发未核对的在途请求。命令行不能验证服务器二进制，需要核对运行的 JAR 和 Git 树一致。

## 核验

```bash
python3 "$X/review.py" "$W"
python3 "$X/score.py" "$W" "$W/scores"
python3 "$X/report.py" "$W"
```

`review.py` 将相同问题、答案和引用去重，输出私有的 `review-sheet.json`。复跑时若模型结果变化，评分器会要求复核。结合对应版本原文，逐条填写 `full`、`supports` 和 `note`，再给 `score.py` 追加 `--reviews "$W/review-sheet.json"`。`full` 表示回答完整、无实质错误或未解释的矛盾。`supports` 填写直接支撑所问事实的引用编号，泛泛相关或无关细节不算。公开文件只保留复核摘要和签名。

按工具返回顺序取前五段，重复页面占用排名。`hit` 表示命中预标页，`grounded` 还要求接口成功。`anchors` 要求全部事实同时出现在回答和预标页的有效摘录中，`correct` 还要求复核通过。`reviewed_full` 单列完整且有原文支撑的回答，允许可核对的等价证据。引用的 `linked` 校验编号、文档、版本、片段和原文摘录，`relevant` 再要求该条引用支撑问题所需内容。未回答时不生成引用，分母为零的准确率留空。聊天和诊断分别计量。每个后端的 CSV 应有 960 行数据。私有的 `report.html` 能按向量后端、题型和结果筛选原始问题、答案与引用。使用新的复核文件时 `report.py` 也要追加相同的 `--reviews` 选项。
