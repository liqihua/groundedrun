<script setup lang="ts">
import type { SearchRecall } from '@/service/api/retrieval';

defineProps<{ recall: SearchRecall }>();
const routes: Record<string, string> = {
  primary: '原查询',
  probe: '补查词',
  need: '待查事项',
  focus: '检索对象',
  concept: '概念扩展',
  english: '英文扩展',
  synonym: '同义词',
  related: '关联词'
};
const reasons: Record<string, string> = {
  returned: '已返回',
  rank_cut: '排名靠后',
  section_cut: '未选入核验章节',
  selection_cut: '未入选证据窗口',
  rerank_cut: '重排后未入选',
  accepted: '交给 Agent',
  review_limit: '超出核验范围',
  context_mismatch: '上下文不符',
  weak_signal: '匹配较弱',
  review_rejected: '未通过核验'
};
</script>

<template>
  <details class="recall">
    <summary v-if="recall.strategy === 'section'">补查明细 · 同版本章节内前后各三段，最多补入五段</summary>
    <summary v-else-if="recall.strategy === 'recovery'">
      补查明细 · 扫描 {{ recall.uniqueCount }} 段，送审 {{ recall.candidates.length }} 段
    </summary>
    <summary v-else>召回明细 · {{ recall.routes.length }} 路查询 · 去重后 {{ recall.uniqueCount }} 个片段</summary>
    <p v-if="recall.selection">
      每路每个通道最多取 {{ recall.selection.perChannel }} 段，选出 {{ recall.selection.window }} 段，正文覆盖
      {{ recall.selection.covered }}/{{ recall.selection.terms }} 个检索词。词语命中不代表已通过核验。
      <span v-if="recall.selection.reviewRanks">
        章节筛选后保留 {{ recall.selection.reviewRanks.length }} 段待核验。
      </span>
    </p>
    <div v-for="route in recall.routes" v-show="route.kind !== 'section'" :key="route.kind" class="lane">
      <strong>{{ routes[route.kind] || route.kind }}</strong>
      <span>{{ route.query }}</span>
      <span>向量 {{ route.vectors }} · BM25 {{ route.keywords }}</span>
    </div>
    <template v-if="recall.candidates.length">
      <p v-if="recall.strategy === 'section'">锚点来自首轮检索，位置为相对锚点的片段距离。补查不改变首轮排名。</p>
      <p v-else-if="recall.strategy === 'recovery'">从首次召回和补查词命中处向前后各查七段。</p>
      <p v-else>
        列出排名前
        {{ recall.candidates.length }}
        个候选。入选的片段可能只用于核验，最终引用请以回答为准。
      </p>
      <div class="candidates">
        <table>
          <thead>
            <tr>
              <th>{{ ['section', 'recovery'].includes(recall.strategy) ? '序号' : '排名' }}</th>
              <th>片段 ID</th>
              <th v-if="['section', 'recovery'].includes(recall.strategy)">锚点 ID · 相对位置</th>
              <template v-else>
                <th>查询 · 向量 / BM25 / 路内排名</th>
                <th>合并排名</th>
                <th>重排分</th>
              </template>
              <th>处理结果</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in recall.candidates" :key="row.chunkId">
              <td>{{ row.rank }}</td>
              <td :title="row.chunkId">
                <code>{{ row.chunkId.slice(0, 8) }}</code>
              </td>
              <td>
                <div v-for="item in row.origins" :key="item.route">
                  <span v-if="item.anchorId && item.distance != null" :title="item.anchorId">
                    <template v-if="recall.strategy === 'recovery'">{{ routes[item.route] }} · </template>
                    {{ item.anchorId.slice(0, 8) }} ·
                    <template v-if="item.distance">
                      向{{ item.distance < 0 ? '前' : '后' }} {{ Math.abs(item.distance) }} 段
                    </template>
                    <template v-else>锚点原文</template>
                  </span>
                  <span v-else>
                    {{ routes[item.route] || item.route }} · {{ item.vectorRank ?? '–' }} / {{ item.bm25Rank ?? '–' }} /
                    {{ item.fusionRank }}
                  </span>
                </div>
              </td>
              <template v-if="!['section', 'recovery'].includes(recall.strategy)">
                <td>{{ row.fusionRank }}</td>
                <td>{{ row.rerankScore?.toFixed(2) ?? '–' }}</td>
              </template>
              <td
                :class="{
                  selected: row.decision === 'accepted' || row.decision === 'returned'
                }"
              >
                {{ reasons[row.decision] || row.decision }}
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>
  </details>
</template>

<style scoped>
.recall {
  min-width: 0;
  max-width: 100%;
  margin: 8px 0;
  font-size: 13px;
  color: var(--el-text-color-regular);
}
summary {
  cursor: pointer;
  color: var(--el-color-primary);
}
.lane {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  padding-top: 8px;
  overflow-wrap: anywhere;
}
.lane span:last-child,
p {
  color: var(--el-text-color-secondary);
}
p {
  margin: 8px 0;
}
.candidates {
  max-height: 340px;
  overflow: auto;
}
table {
  width: 100%;
  text-align: left;
  white-space: nowrap;
}
th,
td {
  padding: 6px 9px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
th {
  position: sticky;
  top: 0;
  background: var(--el-fill-color-light);
}
.selected {
  color: var(--el-color-success);
}
</style>
