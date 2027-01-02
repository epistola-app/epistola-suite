-- Showing the interactive generation form inside another application's page (#1746): which pages may.
--
-- rollback-compatible: true

ALTER TABLE applications
    ADD COLUMN allowed_embed_origins TEXT[] NOT NULL DEFAULT '{}';

COMMENT ON COLUMN applications.allowed_embed_origins IS 'Origins (scheme://host[:port]) whose pages may show a form of this application''s interactive generation requests in a frame. Empty: none, so its forms open only as a page of their own.';
