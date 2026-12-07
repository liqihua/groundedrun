ALTER TABLE groundedrun.document_version
    ADD COLUMN original_name text,
    ADD COLUMN storage_backend text NOT NULL DEFAULT 'local' CHECK (storage_backend IN ('local', 'minio')),
    ADD COLUMN storage_bucket text;
UPDATE groundedrun.document_version v SET original_name = d.name
FROM groundedrun.document d WHERE d.id = v.document_id;
ALTER TABLE groundedrun.document_version ALTER COLUMN original_name SET NOT NULL;
-- Explicit version uploads may intentionally restore older contents as a new revision.
ALTER TABLE groundedrun.document_version DROP CONSTRAINT document_version_document_id_sha256_key;
CREATE INDEX version_digest ON groundedrun.document_version(document_id, sha256);
ALTER TABLE groundedrun.chunk ADD COLUMN body text;

CREATE TABLE groundedrun.version_index (
    version_id uuid NOT NULL REFERENCES groundedrun.document_version(id),
    backend text NOT NULL CHECK (backend IN ('pgvector','milvus')),
    state text NOT NULL DEFAULT 'pending' CHECK (state IN ('pending','ready','failed')),
    indexed_count int NOT NULL DEFAULT 0,
    error text,
    PRIMARY KEY (version_id, backend)
);
CREATE INDEX index_queue ON groundedrun.version_index(backend, state);
CREATE TABLE groundedrun.vector_settings (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    active_backend text CHECK (active_backend IN ('pgvector','milvus'))
);
INSERT INTO groundedrun.vector_settings(singleton, active_backend)
SELECT true, CASE WHEN EXISTS(SELECT 1 FROM groundedrun.document_version) THEN 'pgvector' END;

-- Only pgvector deployments need the SQL vector cache and postings.
DO $$
BEGIN
    IF to_regtype('public.vector') IS NOT NULL THEN
        CREATE TABLE IF NOT EXISTS groundedrun.embedding_cache (
            cache_key text PRIMARY KEY, embedding public.vector(512) NOT NULL
        );
        CREATE TABLE IF NOT EXISTS groundedrun.indexed_chunk (
            chunk_id uuid PRIMARY KEY REFERENCES groundedrun.chunk(id),
            cache_key text NOT NULL REFERENCES groundedrun.embedding_cache(cache_key), body text NOT NULL
        );
    END IF;
END $$;

DO $$
BEGIN
    IF to_regclass('groundedrun.indexed_chunk') IS NOT NULL THEN
        UPDATE groundedrun.chunk c SET body=i.body FROM groundedrun.indexed_chunk i WHERE i.chunk_id=c.id;
        INSERT INTO groundedrun.version_index(version_id,backend,state,indexed_count)
        SELECT v.id, 'pgvector', v.index_state, count(c.body)
        FROM groundedrun.document_version v LEFT JOIN groundedrun.chunk c ON c.version_id=v.id GROUP BY v.id;
    END IF;
END $$;
ALTER TABLE groundedrun.document_version DROP COLUMN index_state;
