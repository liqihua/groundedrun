ALTER TABLE groundedrun.document_version
    ADD COLUMN parse_state text NOT NULL DEFAULT 'pending'
        CHECK (parse_state IN ('pending','ready','failed','legacy')),
    ADD COLUMN parse_error text;
-- Existing citations and offsets refer to the original UTF-8 bytes. Never regenerate their chunk IDs.
UPDATE groundedrun.document_version v SET parse_state='legacy'
WHERE EXISTS (SELECT 1 FROM groundedrun.chunk c WHERE c.version_id=v.id);
CREATE INDEX document_parse_queue ON groundedrun.document_version(created_at) WHERE parse_state='pending';
CREATE TABLE groundedrun.parsed_document (
    version_id uuid PRIMARY KEY REFERENCES groundedrun.document_version(id),
    body text NOT NULL
);
ALTER TABLE groundedrun.chunk ADD COLUMN location jsonb NOT NULL DEFAULT '{"type":"text"}';

-- Pre-V6 failed jobs without chunks can resume indexing after the new parser succeeds.
UPDATE groundedrun.version_index j SET state='pending',error=NULL,indexed_count=0
FROM groundedrun.document_version v WHERE j.version_id=v.id AND v.parse_state='pending' AND j.state='failed';
