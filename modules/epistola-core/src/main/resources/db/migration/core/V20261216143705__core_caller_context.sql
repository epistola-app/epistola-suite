-- The caller's context on a generation request (contract 2.2, `context`, epistola-suite#1590): a
-- flat object of strings the caller sends with a request and gets back, unchanged, on its result
-- line from collect and on the job's item. Epistola does not read it. It is stored on the request,
-- and copied onto the result when that is emitted so collect needs no join, as `data` is; both go
-- when their partitions are dropped.
--
-- rollback-compatible: true
-- reason: Two nullable columns the previous release neither reads nor writes.

ALTER TABLE document_generation_requests
    ADD COLUMN context JSONB;

ALTER TABLE generation_results
    ADD COLUMN context JSONB;

COMMENT ON COLUMN document_generation_requests.context IS 'The caller''s context (contract `context`): a flat JSON object of string values, returned unchanged with the result. Never read, logged or indexed. NULL when the request gave none.';
COMMENT ON COLUMN generation_results.context IS 'The request''s context, copied when the result was emitted so collect needs no join. NULL when the request gave none.';
