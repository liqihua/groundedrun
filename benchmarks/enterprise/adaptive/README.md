# 19.1～19.2 配对回归

[报告](../ROUND-19.2.md) · [公开问题](../holdout/SOURCES.md) · [原有证据分组](../holdout/evidence.json) · [复核记录](reviews.json)

沿用 18.5 的 72 个标题、264 份文档、参考页、事实要求、片段分组和判分方法。输入文件、提问和引用都按原有脚本校验。计算证据排名时，始终按前 5、10、20 个片段计分，前五的分母不会随送审窗口改变。检索词覆盖度只是排序特征，不用它代替原文事实评分。

## 无需服务的复算

```bash
H=benchmarks/enterprise/adaptive
python3 "$H/compare.py" public
python3 -m unittest discover -s "$H"
```

`recallK` 是每道题命中的证据组数量占该题全部组数的比例，然后在 27 道可答题上取平均。`completeK` 要求前 K 段中每个证据组至少命中一个标注片段。`complete_window` 按实际返回候选及章节补查计算。`complete_reviewed` 和 `complete_accepted` 分别检查实际送审、采纳的片段是否找齐各组。`completed` 仅记录系统是否给出带引用回答。`correct` 还须满足全部预标事实、参考页及内容复核。`open_answer` 汇总 45 道缺资料题直接作答的次数。

## 从源代码复现

按 [18.5 环境说明](../holdout/README.md) 准备隔离的 SQL 库、MinIO、Milvus、pgvector、Lucene 目录、Ollama 和计量器。使用本次提交中的 Python 脚本。下面的命令在项目根目录执行。

```bash
set -e
umask 077
W=$(mktemp -d "$HOME/groundedrun-19.2.XXXXXXXX")
H=benchmarks/enterprise/adaptive
D=benchmarks/enterprise/holdout
git worktree add --detach "$W/18.4" 33a63a2
git worktree add --detach "$W/19.1" edb745f
git worktree add --detach "$W/19.2a" e8f573e
git worktree add --detach "$W/19.2b" 2f23334
git worktree add --detach "$W/19.2" e05f666
for version in 18.4 19.1 19.2a 19.2b 19.2
do
  (cd "$W/$version/apps/groundedrun-api" && mvn verify)
done
python3 "$D/material.py" collect "$W"
```

两套后端各导入一次。pgvector 使用 `db=pg`、`meter=18331`、API 18231，Milvus 使用 `db=mv`、`meter=18332`、API 18232。在对应的配置环境下设置 `GROUNDEDRUN_TEST_API`、`GROUNDEDRUN_TEST_ADMIN_PASSWORD`，启动的服务须使用各自的 `GROUNDEDRUN_OLLAMA_URL`。脚本检查工作树，实际运行的 JAR 需来自该工作树。保持 19.x 新开关为各版本默认值。

```bash
# 18.4 健康检查通过后导入。切换版本时保留数据库、对象存储、向量和全文索引。
python3 "$D/material.py" index "$W" --backend "$db"

# 依次启动各版本，在同一环境下将 version 设为对应版本，每次启动后执行一次。
version=18.4
python3 "$H/measure.py" "$W" --backend "$db" --meter "$meter" \
  --release "$version" --checkout "$W/$version"
```

每个计量端口只供当前版本和后端使用。每次测量记录开始标记，异常中断须显式处理。全部完成后按 [18.5 复核方法](../holdout/README.md#离线复核) 比对独立回答签名。如果出现新签名，按照原有口径逐条复核，并用 `--reviews` 指定本次测量的完整签名表。题面、原始输出、凭据、原件与工作表留在仓库外。

```bash
python3 "$H/compare.py" review "$W"
python3 "$H/compare.py" score "$W"
```

评分器按固定的 API 树、知识库、文档版本与片段逐一校验，并检查调用计量、候选数量、送审序号、采纳来源和引文。输出私有目录里的 `pgvector.csv`、`milvus.csv`。计量仅含 72 题的聊天请求，所有测试、额外提示词实验均在测量窗口之外运行。

## 单独的分类检查

[24 条自编分类题及结果](probe.csv) 每类 3 条，直接比较两版结构化提示词，不测试检索和核验，也不代表独立业务问题。已运行过此组题，后续仅供开发回归。下列命令单独请求本地 Ollama 48 次，需有对应 Git 历史和模型。

```bash
python3 benchmarks/enterprise/adaptive/probe.py
```

## 19.3～19.4 同源证据组合和语义核验

[评测结果](../ROUND-19.4.md) · [复核记录](../results/19.4/reviews.json) · [段落对照](../results/19.4/layouts.csv)

离线复算时，默认参数仍读取 19.2 的五组历史数据。以下命令只汇总 19.2、19.3、19.4a、19.4b、19.4 五个版本的本轮重跑。

```bash
H=benchmarks/enterprise/adaptive
python3 -B "$H/compare.py" public --round 19.4
python3 -B -m unittest discover -s "$H"
```

在线复现沿用上面的双后端环境和冻结的 18.5 材料。使用新的私有目录和数据库。每个后端单独建库一次，五个版本依次复用该库。每次切换版本前停止旧 API，确认新的 JAR 健康后再测量。使用本次提交中的 Python 工具。

```bash
set -e
umask 077
W=$(mktemp -d "$HOME/groundedrun-19.4.XXXXXXXX")
H=benchmarks/enterprise/adaptive
D=benchmarks/enterprise/holdout
git worktree add --detach "$W/19.2" 775cb30
git worktree add --detach "$W/19.3" 08cdc0a
git worktree add --detach "$W/19.4a" d273c06
git worktree add --detach "$W/19.4b" fa68a5f
git worktree add --detach "$W/19.4" 2fe9642
for version in 19.2 19.3 19.4a 19.4b 19.4
do
  (cd "$W/$version/apps/groundedrun-api" && mvn clean verify)
done
python3 -B "$D/material.py" collect "$W"

# 在每个后端的 19.2 API 启动后各执行一次导入。db 取 pg 或 mv。
python3 -B "$D/material.py" index "$W" --backend "$db"

# 每次启动对应版本后执行一次。version 依次取 19.2、19.3、19.4a、19.4b、19.4。
python3 -B "$H/measure.py" "$W" --backend "$db" --meter "$meter" \
  --release "$version" --checkout "$W/$version"

# 两个后端全部完成后，逐条检查私有 review-sheet.json。
python3 -B "$H/compare.py" review "$W" --round 19.4
python3 -B "$H/compare.py" score "$W" --round 19.4
```

如源站标题已变更，可用已留存的原始 data 目录代替 collect。测量和评分阶段会重新检查文件摘要。新回答签名需按上文标准复核，并在 score 时传入 `--reviews`。本轮新增的 multiple_chunks 和 multiple_sections 分别检查同一答案的引用是否涉及多个片段、多个章节标题。评分器核对自适应送审最多来自两份文档，最终采纳的引用须在同一文档版本。

### 受控的两步任务

使用额外的独立 pgvector 测试库，五次均使用同一套数据库、存储及索引目录。将测试环境变量指向此 API，保持默认的意图识别、混合检索和本地聊天模型。该组不占用公开问题的计量窗口。每启动一个版本执行下面的第一条命令，首次调用会创建独立知识库。全部完成后合并 CSV。

```bash
python3 -B "$H/sections.py" "$W/control" "$version" "$W/$version"
awk 'FNR == 1 && NR > 1 {next} {print}' "$W"/control/layout-19.{2,3,4a,4b,4}.csv > "$W/layouts.csv"
```

每个任务有四种布局，分别为同一章节两个段落、同一父章节的两个子章节、删去第二步、将第二步放在另一本手册。前两种布局要求两个不同片段的原句按步骤顺序完整引用。后两种布局检查缺少一步或只有不同来源的零散证据时能否拒答。这些合成用例不参与 72 题的分母。
