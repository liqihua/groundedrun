# 19.5 主动补查评测复现

[评测报告](../ROUND-19.5.md) · [原 72 题](../holdout/SOURCES.md) · [新增 40 题来源](SOURCES.md) · [逐题复核](../results/19.5/reviews.json)

## 从提交的逐题数据复算

在仓库根目录使用 Python 3.11 或更高版本即可，无需调用模型。

```bash
H=benchmarks/enterprise/supplement
python3 -B "$H/audit_pairs.py" summary
python3 -B -m unittest discover -s "$H"
```

每个后端有 324 条记录。原 72 题和首批新增 28 题各测三版，追加的 12 题只测基线和修正版。评分脚本校验输入指纹、引用签名、题目与版本配对，以及送审、采纳和最终引用完整率之间的关系。摘要使用每套题各自的分母。

## 重跑真实调用

按 [18.5 环境与计量器说明](../holdout/README.md) 准备两个隔离的 API，各使用独立的数据库、向量索引、MinIO 桶和 Lucene 目录。模型固定为 `qwen3:1.7b`，默认启用混合检索、意图识别和自适应候选窗口。19.5 默认开启 `GROUNDEDRUN_RECOVERY`。下列脚本均使用当前版本。

```bash
set -e
umask 077
export PYTHONDONTWRITEBYTECODE=1
W=$(mktemp -d "$HOME/groundedrun-19.5.XXXXXXXX")
H=benchmarks/enterprise/supplement
D=benchmarks/enterprise/holdout
git worktree add --detach "$W/19.4" 9ba0a7b
git worktree add --detach "$W/19.5-blind" ee21622
git worktree add --detach "$W/19.5" c2c1d21
for version in 19.4 19.5-blind 19.5
do
  (cd "$W/$version/apps/groundedrun-api" && mvn verify)
done
python3 "$D/material.py" collect "$W"
python3 "$H/sources.py" collect "$W/new"
python3 "$H/sources.py" collect "$W/confirmation" --confirmation
```

采集只上传 Markdown。Issue 使用原始标题，排除 PR 和机器人，不导入正文、回复、答案或标注。文件路径、提交树、Git blob、文档与标题摘要均需匹配。上游标题变更后需使用原始缓存。每个后端在 19.4 服务启动后各索引一次，保持发布版本不变。下例使用 pgvector，Milvus 改用 `db=mv`、API 18232 和计量端口 18332。

```bash
db=pg
meter=18331
export GROUNDEDRUN_TEST_API=http://127.0.0.1:18231
python3 "$D/material.py" index "$W" --backend "$db"
python3 "$H/sources.py" index "$W/new" --backend "$db"
python3 "$H/sources.py" index "$W/confirmation" --confirmation --backend "$db"
```

依次启动对应工作树的服务，复用同一后端的数据目录和计量器。将下方 `version` 设置为当前版本。每个计量器同一时间只运行一个测量进程。中断记录不会自动重试或覆盖。

```bash
version=19.4
run_groundedrun_pair() {
  python3 "$H/paired.py" "$1" --dataset "$2" --release "$version" \
    --meter "$meter" --backend "$db" --checkout "$W/$version"
}
run_groundedrun_pair "$W" regression
run_groundedrun_pair "$W/new" independent
if [ "$version" != 19.5-blind ]; then
  run_groundedrun_pair "$W/confirmation" confirmation
fi
```

## 复核新输出

```bash
python3 "$H/audit_pairs.py" sheet "$W"
cp benchmarks/enterprise/results/19.5/reviews.json "$W/reviews.json"
```

对照工作区的 `review-sheet.json` 检查新签名。在 `$W/reviews.json` 中为每个新签名填写题号 `id`、完整性判断 `full`、提供相关支持的引用序号 `supports` 和理由 `note`。同一回答只评一次。原文、原始响应、标题和运行 ID 均留在仓库外。

```bash
python3 "$H/audit_pairs.py" score "$W" --reviews "$W/reviews.json" --results "$W/export"
python3 "$H/audit_pairs.py" summary --reviews "$W/reviews.json" --results "$W/export"
```

评分检查实际问答记录、API 代码树、模型、每次调用用量、独立会话、候选顺序、补查锚点和距离、文档版本、片段 ID 和 UTF-16 原文区间。相同配置下近似检索顺序和本地模型输出仍可能波动。不得用重跑选择更好的答案。
