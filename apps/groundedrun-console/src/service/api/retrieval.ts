export type SearchMode = 'hybrid' | 'vector' | 'bm25';

export interface SearchRanking {
  rank: number;
  mode: SearchMode;
  vectorRank: number | null;
  vectorScore: number | null;
  bm25Rank: number | null;
  bm25Score: number | null;
  rrfScore: number | null;
}

export interface SearchTrace {
  mode: SearchMode;
  backend: string;
  vectorCount: number;
  bm25Count: number;
  vectorMs: number | null;
  bm25Ms: number | null;
  fusionMs: number | null;
  totalMs: number;
}

export const modes = { hybrid: '混合检索', vector: '向量检索', bm25: '关键词 BM25' };

export function describeRanking({ ranking, score }: { ranking?: SearchRanking | null; score: number }) {
  if (!ranking) return `相似度 ${score.toFixed(3)}`;
  const parts = [`第 ${ranking.rank} 名`];
  if (ranking.rrfScore !== null) parts.push(`RRF ${ranking.rrfScore.toFixed(5)}`);
  if (ranking.mode !== 'bm25') {
    parts.push(
      ranking.vectorRank ? `向量 #${ranking.vectorRank}（余弦 ${ranking.vectorScore?.toFixed(3)}）` : '向量未命中'
    );
  }
  if (ranking.mode !== 'vector') {
    parts.push(ranking.bm25Rank ? `BM25 #${ranking.bm25Rank}（${ranking.bm25Score?.toFixed(3)}）` : 'BM25 未命中');
  }
  return parts.join(' · ');
}

export function describeTrace(trace: SearchTrace) {
  const parts = [`${modes[trace.mode]} ${trace.totalMs} ms`];
  if (trace.vectorMs !== null) parts.push(`${trace.backend} ${trace.vectorCount} 条 / ${trace.vectorMs} ms`);
  if (trace.bm25Ms !== null) parts.push(`BM25 ${trace.bm25Count} 条 / ${trace.bm25Ms} ms`);
  if (trace.fusionMs !== null) parts.push(`RRF ${trace.fusionMs} ms`);
  return parts.join(' · ');
}
