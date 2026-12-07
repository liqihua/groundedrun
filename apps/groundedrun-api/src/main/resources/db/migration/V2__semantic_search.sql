ALTER TABLE groundedrun.document_version
    ADD COLUMN index_state text NOT NULL DEFAULT 'pending'
        CHECK (index_state IN ('pending', 'ready', 'failed'));

-- Keys include the model/input format revision, so equal inputs share inference across versions.
CREATE TABLE groundedrun.embedding_cache (
    cache_key text PRIMARY KEY,
    embedding public.vector(512) NOT NULL
);

CREATE TABLE groundedrun.indexed_chunk (
    chunk_id uuid PRIMARY KEY REFERENCES groundedrun.chunk(id),
    cache_key text NOT NULL REFERENCES groundedrun.embedding_cache(cache_key),
    body text NOT NULL
);

CREATE INDEX document_searchable_versions ON groundedrun.document_version (document_id, number DESC)
    WHERE index_state = 'ready';
