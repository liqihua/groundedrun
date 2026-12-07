CREATE TABLE groundedrun.document (
    id uuid PRIMARY KEY,
    name text NOT NULL,
    source_type text NOT NULL,
    source_id text NOT NULL,
    UNIQUE (source_type, source_id)
);

CREATE TABLE groundedrun.document_version (
    id uuid PRIMARY KEY,
    document_id uuid NOT NULL REFERENCES groundedrun.document(id),
    number integer NOT NULL CHECK (number > 0),
    sha256 char(64) NOT NULL,
    storage_key text NOT NULL,
    byte_size integer NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (document_id, number),
    UNIQUE (document_id, sha256)
);

CREATE TABLE groundedrun.chunk (
    id uuid PRIMARY KEY,
    version_id uuid NOT NULL REFERENCES groundedrun.document_version(id),
    ordinal integer NOT NULL,
    heading text NOT NULL,
    start_offset integer NOT NULL CHECK (start_offset >= 0),
    end_offset integer NOT NULL CHECK (end_offset > start_offset),
    UNIQUE (version_id, ordinal)
);

-- A fresh deployment can use Milvus on a PostgreSQL server without the vector extension.
ALTER TABLE groundedrun.document_version ADD COLUMN index_state text NOT NULL DEFAULT 'pending';
