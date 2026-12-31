-- Standard texts: a catalog resource holding rich text with placeholders (richtext-block-v2), whose
-- roles name the data types its values read, with its wording per language, which a template offers
-- for a rich-text field. A text is stored as every resource type stored as JSON is (ADR 0033): its
-- content in resource_contents, the version's row in release_resources. The type is a row, not a
-- constraint: the trigger on catalog_resource_types makes it a storage type too.
--
-- rollback-compatible: true
-- reason: Adds two lookup rows, a view and a nullable column on generation requests, which code
-- predating them never reads or writes. What the previous release cannot read is data, not schema:
-- a catalog version holding a text, which it refuses (VersionResourceReader), as with data types.

INSERT INTO catalog_resource_types (resource_type) VALUES ('text');
INSERT INTO resource_content_kinds (kind) VALUES ('text');

-- The texts of a draft or a release, from their rows alone. `resource` is the released form.
CREATE VIEW version_texts AS
SELECT u.*,
       u.name AS display_name,
       u.row_description AS description
FROM (
    SELECT p.*, p.payload -> 'resource' AS resource
    FROM (
        -- The content by its key, row by row, rather than a join (ThemePlanStabilityTest).
        SELECT r.tenant_key, r.catalog_id, r.version_id, r.version, r.resource_id, r.resource_key AS id, CAST(r.name AS TEXT) AS name,
               (SELECT c.payload FROM resource_contents c WHERE c.tenant_key = r.tenant_key AND c.content_hash = r.content_hash) AS payload,
               r.description AS row_description, r.created_at, r.updated_at, r.created_by, r.updated_by, r.revision
        FROM release_wire_resources r
        WHERE r.resource_type = 'text'
    ) p
) u;

COMMENT ON VIEW version_texts IS 'The standard texts of every catalog version, each as its JSON content (payload: resource, the wire form); a statement filters it by the version it means.';

-- Which standard texts a letter used (ADR 0059, rule 5): one entry per text a rich-text field of its
-- data names, recorded when the letter is generated, or when its form is submitted. On the request,
-- so it is dropped with it by retention.
ALTER TABLE document_generation_requests ADD COLUMN standard_texts JSONB;

COMMENT ON COLUMN document_generation_requests.standard_texts IS 'The standard texts the letter used, recorded when it was generated or its form submitted: [{field, catalog, text}], field the data path, catalog the alias of the text''s catalog when not the template''s own. NULL when it used none, and until a form is submitted.';
