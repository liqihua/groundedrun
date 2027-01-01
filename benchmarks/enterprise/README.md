# 真实用户问题评测

[19.1～19.2 通用意图与自适应检索](ROUND-19.2.md) · [配对评测与离线复算](adaptive/README.md)

[18.5 独立跨产品泛化评测](ROUND-18.5.md) · [公开问题与参考页](holdout/SOURCES.md) · [复现与离线汇总](holdout/README.md)

[18.3～18.4 章节补查与证据完整性](ROUND-18.4.md) · [新增引用复核](retrieval/reviews-18.4.json)

[18.1～18.2 检索追踪与多路召回对照](ROUND-18.2.md) · [片段标注](retrieval/evidence.json) · [评分脚本](retrieval/evaluate.py)

[17.2 基线分析](RESULTS.md) · [17.4 优化与同题对照](ROUND-17.4.md) · [17.4 复现步骤](#174-同题对照) · [17.5 跨产品对照](ROUND-17.5.md) · [17.5 复现步骤](cross_product/README.md)

## 17.2 原始基线

GroundedRun 16.5 有两条独立链路。诊断 Agent 用工具检查文档与知识源，问答工作台返回附原文引用的回答。这里把外部产品的用户问题直接交给现有入口，观察它何时能找到依据、何时停下。建立基线时未改动 `apps/`，未将答案、参考页或 Issue 编号注入任务。

- [基线代码 f6a73af](https://github.com/liqihua/groundedrun/commit/f6a73af6e4a33aab0ef15c057bb362948a90456b) · [评测结果与失败分析](RESULTS.md)
- [文档清单](pages.json) · [原问编号与参考页](cases.json) · [独立保留的候选问题](reserved.json)

## 数据从哪里来

| 产品 | 文档原始版本 | 取样范围 | 文章 | 片段 | 用户问题 |
| --- | --- | --- | ---: | ---: | ---: |
| Dify | [d0a0238](https://github.com/langgenius/dify-docs/tree/d0a0238626b9e875a76fed03b652fa21c4ec9aba/zh) | 云端使用、API 指南、自部署 | 140 | 5,891 | 75 |
| FastGPT | [be549b4](https://github.com/labring/FastGPT/tree/be549b4dfd551d43238c8c524ccfe04a6a69520b/document/content) | 应用、知识库、工作流、集成、FAQ、配置和知识库 API | 133 | 4,020 | 75 |

从上述目录选取中文 MDX，排除英文副本、完全重复的内容和超过 30,000 字符的页面（277 份中有 4 份超限）。保留原始字节，以编号和标题生成 Markdown 文件名，保留 MDX 标记、表格、代码和图片链接，不执行组件。两种后端均按产品分库，模型看不到另一个产品的文档。评测前逐份校验原件和已发布版本，校验返回片段属于快照中的文档和版本。

**问题来源**　从 [Dify Issues](https://github.com/langgenius/dify/issues) 和 [FastGPT Issues](https://github.com/labring/FastGPT/issues) 检索 2026 年前标题含“知识库”“如何”“怎么”“工作流”的条目，排除 PR、机器人、含链接或明显敏感内容的候选，人工选择可辨识主题的中文原始标题。入选记录从 2023 年 5 月到 2025 年 12 月。主题为知识库 40、工作流 22、集成 20、部署配置 18、故障描述 50。保留原始标点、拼写和产品版本。正文、评论、附件和作者信息不送入模型，也不存入题库。

**边界**　这是经过筛选的公开产品支持问题。历史版本与当前文档可能存在差异。标题有时缺少上下文，也可能只有故障描述。文档页面命中只用于衡量证据查找能力，不代表确认用户实例的根因。不能据此估算某家企业的线上解决率。未使用内部 HZERO 项目、企业工单或生产日志。

**标注与隔离**　`cases.json` 每行依次为题号、主题、1～4 个主题相关的参考页、原始标题 UTF-8 校验值。题号首字母 `d` 或 `f` 标记所属项目，其余数字为 Issue 编号。文档编号映射到路径、Git blob 和内容 SHA-256。参考页按问题语义与文档主题在运行前标注，未做独立双人复核，可能漏掉同样相关的页面。按文章计是否命中，排名按片段计，不先按文档去重。已运行的 150 题作为后续开发和回归集。另有 30 条 [RAGFlow](https://github.com/infiniflow/ragflow/issues) 候选只保留编号与摘要，未进入 17.2～17.4 的采集、建库、评分或调优。这批题已在 [17.5](ROUND-17.5.md) 使用，今后只适合回归。公开编号不能提供严格保密的盲测。

## 评测协议

1. 对 150 条原标题分别调用混合检索和诊断 Agent。按题号顺序交替执行自动与低成本模式，后者只增加 `maxModelCalls=0`。不补文件名、不模拟澄清、不重试失败题、不提供外部实例权限。另跑向量、BM25 与本地重排序，检测回退。两种向量后端分别报告。
2. 统计 API 状态、实际调用、模型请求、输入输出 Token、延迟和执行路径。**完成且命中**要求 `completed`、正文检索成功、按工具调用顺序取前五条结果至少命中一个参考页。这个指标比接口状态更严格，仍不能替代答案质量判定。对照原问检索时，未调用工具等差异按观察结果归类，不推断唯一因果。
3. 另选 20 条有可检查文档线索的问题，各开新会话。问答使用默认混合检索，关闭重写、经验和重排序。检查实际引用的版本和片段。预先列出的[关键事实](probes.py)同时出现在答案和参考页引用文本中才计为线索匹配。结合审计重建首轮候选范围，复核采纳及漏标。关键字不能证明语义正确。
4. 选 6 条故障描述，给原标题附上现场文件名和明确的状态排查要求。在新库发布真实文档 V1，再提交损坏的 PDF 产生解析失败的 V2，最后重新上传有效原件成为 V3。用同一任务分别检查 V2/V1 和 V3/V3 两种最新与可检索版本组合。判定依赖文档 ID、实际版本、解析状态和最终说明。每模式 12 条，独立计分。仅复现 GroundedRun 的版本变化，不声称复现上游产品故障。
5. 每次诊断对照 SSE 和服务端审计。缺少工具事件、状态不一致或快照改变会中断汇总。无法核实计量时保留空值。Token 只统计主任务聊天模型，单列的问答和现场对照不加入分母。

## 复现

使用 Python 3.11+、Git、已授权的 GitHub CLI 和 [README 中的本地依赖](../../README.md)。无需额外 Python 包。使用专用测试实例和管理员，切勿指向生产。默认模型为本地 Ollama `qwen3:1.7b`。数据目录必须位于仓库外。每个向量后端使用独立数据库、Lucene 目录及测试存储空间，Milvus 使用独立集合。新建 pgvector 库需确保向量扩展及缓存表已建好，参见 [pgvector 初始化脚本](../../infra/pgvector-tables.sql)。从后续版本复测时请切回本次评测提交，脚本会检查本地 API 代码树。服务器也必须用相同代码构建，客户端无法远程验证正在运行的二进制。

```bash
python3 -m unittest discover -s benchmarks/enterprise -v
B=benchmarks/enterprise/benchmark.py
W=$(mktemp -d "$HOME/groundedrun-17.2.XXXXXXXX")
python3 "$B" collect --workspace "$W"

# 先在本地设置 GROUNDEDRUN_TEST_ADMIN_PASSWORD，不要提交或输出密码
export GROUNDEDRUN_TEST_API=http://127.0.0.1:18221
for stage in index measure retrieval qa trace replay report; do
  python3 "$B" "$stage" --workspace "$W" --backend pg || break
done
```

Milvus 使用相同 `W` 和另一实例地址，把 `--backend pg` 改成 `--backend mv`。采集使用固定 blob 和 Issue 编号。上游标题变更、删除或无法校验时应保留原始快照并报告缺失，不替换题目。每次使用全新工作目录和专用实例，完整采集需约 423 次 GitHub API 读取。

`index` 可以校验并续传已有专用库。`measure` 已完成的记录会保留，未能确定结果的在途请求会阻止续跑，避免重复计费。需用运行审计核对后另开完整实验。`report` 离线生成各后端的 `report.json`、可筛选的 `report.html` 和逐题 `scores.csv`。私有工作目录包含原文、问题、工具结果和运行编号，勿上传到公开仓库。运行结束后保留所需报告，回收本次新建的隔离资源。

## 逐题结果的读法

[pgvector](results/pgvector.csv) 和 [Milvus](results/milvus.csv) 各有 150 行，按 `key` 配对。例题 `d5449` 对应 [Dify #5449](https://github.com/langgenius/dify/issues/5449)。在 [cases.json](cases.json) 找到参考页编号，再查 [pages.json](pages.json) 获取文档路径和版本。

- `hybrid`、`vector`、`bm25`、`rerank` 及两种模式的 `rank` 记录前五个片段中首次命中的位置，从 1 开始。空白表示未命中或未执行正文检索，结合 `tools` 区分。
- `auto_` 和 `low_` 记录执行路径、原因、状态、评分、模型请求数、输入和输出 Token、服务端耗时（毫秒）和工具记录。每条工具记录由名称、状态和结果数构成，按调用顺序用 `|` 分隔。计量无法确认时 Token 留空。
- `qa_` 只在 20 题问答子集填写，依次表示回答状态、前五或核验候选是否包含参考页、候选是否匹配预设关键词、有无采纳片段、是否引用参考页。`v2` 和 `v3` 只填 6 道现场对照题，1 表示通过，0 表示未通过。两组检查均与主任务分开。

## 17.4 同题对照

[结果与失败复核](ROUND-17.4.md) · [pgvector 逐题表](results/17.4/pgvector.csv) · [Milvus 逐题表](results/17.4/milvus.csv)

在项目根目录运行 `python3 benchmarks/enterprise/compare.py` 即可离线复算。对照脚本按原问编号和主题核对两份逐题表，分别输出整体、用法类和故障类数据，以及新增、保留和丢失的完成且命中题数。缺题、重复题、缺失计量、低成本模式超预算和版本对照不完整都会中断统计。原始 17.2 导出没有 `qa_anchors` 列，脚本显示 `null`，其原始记录以 [17.2 报告](RESULTS.md)为准。

运行新一轮实验时，按上面的步骤准备专用服务和全新目录。17.2 默认检查原始代码树，可在 [d054603](https://github.com/liqihua/groundedrun/commit/d054603421de3b2c29deca2625f45f5ff50ee050) 复现。17.4 使用显式指定的 API Git 树。构建服务的源码和测试均计入树 ID，评测脚本与 README 的变动不改变该 ID。采集前请确认检出对应版本，暂存区和工作区都没有其他 API 改动。

```bash
set -e
B=benchmarks/enterprise/benchmark.py
W=$(mktemp -d "$HOME/groundedrun-17.4.XXXXXXXX")
TREE=$(git rev-parse HEAD:apps/groundedrun-api)
test "$TREE" = e3fbef29c81fecb0d8c9b055840f17370262d881
python3 "$B" collect --workspace "$W"
# 设置 GROUNDEDRUN_TEST_API 和 GROUNDEDRUN_TEST_ADMIN_PASSWORD 后执行
for stage in index measure qa trace replay retrieval report; do
  python3 "$B" "$stage" --workspace "$W" --backend pg --candidate "$TREE"
done
```

Milvus 复用同一批输入，切换独立测试服务后使用 `--backend mv`。两个后端的私有报告均会显示与 17.2 的对照和逐题变化。可把新生成的两份 `scores.csv` 分别命名为 `pgvector.csv` 和 `milvus.csv`，放入同一个外部目录，用 `python3 benchmarks/enterprise/compare.py --results 该目录` 重算。17.4 新增 `qa_anchors`、`qa_input` 和 `qa_output`。问答用量和主任务分列，空白不自动按零计。未做问答检查的行整组留空。
