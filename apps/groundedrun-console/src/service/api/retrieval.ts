export type SearchMode = 'hybrid' | 'rerank' | 'vector' | 'bm25';

export interface SearchRanking {
  rank: number;
  mode: SearchMode;
  vectorRank: number | null;
  vectorScore: number | null;
  bm25Rank: number | null;
  bm25Score: number | null;
  rrfScore: number | null;
  rrfRank?: number | null;
  rerankScore?: number | null;
}

export interface SearchRecall {
  strategy: 'single' | 'multi' | 'section' | 'recovery';
  routes: { kind: string; query: string; vectors: number; keywords: number }[];
  uniqueCount: number;
  selection?: { perChannel: number; window: number; terms: number; covered: number; reviewRanks?: number[] } | null;
  candidates: {
    chunkId: string;
    rank: number;
    fusionRank: number;
    origins: {
      route: string;
      vectorRank: number | null;
      bm25Rank: number | null;
      fusionRank: number;
      anchorId?: string | null;
      distance?: number | null;
    }[];
    rerankScore: number | null;
    decision: string;
  }[];
}

export interface SearchTrace {
  recall?: SearchRecall | null;
  mode: SearchMode;
  backend: string;
  vectorCount: number;
  bm25Count: number;
  embeddingMs?: number | null;
  vectorMs: number | null;
  bm25Ms: number | null;
  fusionMs: number | null;
  rerank?: {
    status: 'applied' | 'empty' | 'missing' | 'busy' | 'failed';
    model: string;
    candidates: number;
    ms: number;
  } | null;
  totalMs: number;
}

export const modes = { hybrid: '混合检索', rerank: '混合 + 重排', vector: '向量检索', bm25: '关键词 BM25' };

export function describeRanking({ ranking, score }: { ranking?: SearchRanking | null; score: number }) {
  if (!ranking) return `相似度 ${score.toFixed(3)}`;
  const parts = [`第 ${ranking.rank} 名`];
  if (typeof ranking.rerankScore === 'number') parts.push(`重排分 ${ranking.rerankScore.toFixed(3)}`);
  if (ranking.rrfScore !== null) {
    const position = ranking.mode === 'rerank' && ranking.rrfRank ? ` #${ranking.rrfRank}` : '';
    parts.push(`RRF${position} ${ranking.rrfScore.toFixed(5)}`);
  }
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
  if (trace.recall?.strategy === 'recovery')
    return `互补证据补查 · 扫描 ${trace.recall.uniqueCount} 段 · 送审 ${trace.recall.candidates.length} 段 · ${trace.totalMs} ms`;
  if (trace.recall?.strategy === 'section')
    return `同版本章节补查 · ${trace.recall.uniqueCount} 个片段 · ${trace.totalMs} ms`;
  const parts = [`${modes[trace.mode]} ${trace.totalMs} ms`];
  if (typeof trace.embeddingMs === 'number') parts.push(`Embedding ${trace.embeddingMs} ms`);
  if (trace.vectorMs !== null) parts.push(`${trace.backend} ${trace.vectorCount} 条 / ${trace.vectorMs} ms`);
  if (trace.bm25Ms !== null) parts.push(`BM25 ${trace.bm25Count} 条 / ${trace.bm25Ms} ms`);
  if (trace.fusionMs !== null) parts.push(`RRF ${trace.fusionMs} ms`);
  if (trace.rerank) {
    const { status, candidates, ms, model } = trace.rerank;
    const messages = {
      applied: `重排 ${candidates} 条`,
      empty: '无候选，跳过重排',
      missing: '未安装重排模型，沿用 RRF 排名',
      busy: '模型忙碌，沿用 RRF 排名',
      failed: '重排失败，沿用 RRF 排名'
    };
    parts.push(`${messages[status]} / ${ms} ms`, model);
  }
  return parts.join(' · ');
}
