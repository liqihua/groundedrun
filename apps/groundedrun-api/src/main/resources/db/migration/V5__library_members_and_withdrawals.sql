CREATE TABLE groundedrun.account (
    username text PRIMARY KEY,
    password_hash text
);
INSERT INTO groundedrun.account(username) VALUES ('admin');

CREATE TABLE groundedrun.library (id uuid PRIMARY KEY, name text NOT NULL);
CREATE TABLE groundedrun.library_member (
    library_id uuid NOT NULL REFERENCES groundedrun.library,
    username text NOT NULL REFERENCES groundedrun.account,
    role text NOT NULL CHECK (role IN ('OWNER','EDITOR','READER')),
    PRIMARY KEY (library_id,username)
);
INSERT INTO groundedrun.library VALUES ('00000000-0000-0000-0000-000000000001','默认知识库');
INSERT INTO groundedrun.library_member SELECT id,'admin','OWNER' FROM groundedrun.library;

ALTER TABLE groundedrun.document
    ADD COLUMN library_id uuid NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES groundedrun.library,
    ADD COLUMN withdrawn_at timestamptz,
    ADD COLUMN withdrawn_by text REFERENCES groundedrun.account,
    DROP CONSTRAINT document_source_type_source_id_key,
    ADD UNIQUE(library_id,source_type,source_id);
ALTER TABLE groundedrun.document ALTER COLUMN library_id DROP DEFAULT;

CREATE TABLE groundedrun.chat_thread (
    id uuid PRIMARY KEY,
    library_id uuid NOT NULL REFERENCES groundedrun.library,
    username text NOT NULL REFERENCES groundedrun.account
);
CREATE INDEX chat_thread_owner ON groundedrun.chat_thread(library_id,username);
INSERT INTO groundedrun.chat_thread
    SELECT DISTINCT thread_id,'00000000-0000-0000-0000-000000000001'::uuid,'admin' FROM groundedrun.chat_run;
ALTER TABLE groundedrun.chat_run ADD FOREIGN KEY(thread_id) REFERENCES groundedrun.chat_thread;
