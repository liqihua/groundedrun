-- The API uses public.vector even when the database role has a schema of its own.
CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;
DO $$
BEGIN
    IF to_regtype('public.vector') IS NULL THEN
        RAISE EXCEPTION 'The vector extension is installed outside public'
            USING HINT = 'Check other consumers before moving the extension to the public schema.';
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS groundedrun.embedding_cache (
    cache_key text PRIMARY KEY, embedding public.vector(512) NOT NULL
);
CREATE TABLE IF NOT EXISTS groundedrun.indexed_chunk (
    chunk_id uuid PRIMARY KEY REFERENCES groundedrun.chunk(id),
    cache_key text NOT NULL REFERENCES groundedrun.embedding_cache(cache_key), body text NOT NULL
);

-- Also works when preparing a pre-V13 installation for the next migration.
DO $$
BEGIN
    IF to_regclass('groundedrun.experience_index') IS NOT NULL THEN
        CREATE TABLE IF NOT EXISTS groundedrun.experience_vector (
            vector_id uuid PRIMARY KEY REFERENCES groundedrun.experience_index(vector_id) ON DELETE CASCADE,
            embedding public.vector(512) NOT NULL
        );
    END IF;
END $$;
