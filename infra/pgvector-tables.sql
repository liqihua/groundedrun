CREATE TABLE IF NOT EXISTS groundedrun.embedding_cache (
    cache_key text PRIMARY KEY, embedding public.vector(512) NOT NULL
);
CREATE TABLE IF NOT EXISTS groundedrun.indexed_chunk (
    chunk_id uuid PRIMARY KEY REFERENCES groundedrun.chunk(id),
    cache_key text NOT NULL REFERENCES groundedrun.embedding_cache(cache_key), body text NOT NULL
);
