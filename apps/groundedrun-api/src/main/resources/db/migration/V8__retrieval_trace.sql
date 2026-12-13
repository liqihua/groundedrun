-- Earlier searches only recorded their vector hits. Their timing is unknown.
ALTER TABLE groundedrun.chat_search ADD COLUMN trace jsonb;
