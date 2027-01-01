CREATE TABLE groundedrun.retrieval_term (
    library_id uuid NOT NULL REFERENCES groundedrun.library(id) ON DELETE CASCADE,
    term_id uuid NOT NULL,
    phrase text NOT NULL,
    target text NOT NULL,
    relation text NOT NULL CHECK (relation IN ('synonym','related')),
    PRIMARY KEY(library_id, term_id)
);
CREATE UNIQUE INDEX retrieval_term_pair
    ON groundedrun.retrieval_term(library_id, lower(phrase), lower(target));
