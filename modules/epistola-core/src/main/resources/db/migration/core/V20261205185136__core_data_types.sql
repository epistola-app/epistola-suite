-- Data types (contract ADR 0009, suite ADR 0061): a catalog resource holding one reusable JSON
-- Schema that data contracts, stencil parameter schemas and other data types include by reference
-- (`$ref: epistola:dataType/[alias/]key`). A data type is stored as every resource type stored as
-- JSON is (ADR 0033): its content in resource_contents, the version's row in release_resources. The
-- type is a row, not a constraint: the trigger on catalog_resource_types makes it a storage type too.
--
-- rollback-compatible: false
-- reason: the previous release refuses a catalog version holding a resource type it does not know
-- (VersionResourceReader), so once a data type is created every read of its catalog version fails
-- there. Rolling back after data types were created is not supported (ADR 0061, section 8).

INSERT INTO catalog_resource_types (resource_type) VALUES ('dataType');
INSERT INTO resource_content_kinds (kind) VALUES ('dataType');

-- The data types of a draft or a release, from their rows alone. `resource` is the released form.
CREATE VIEW version_data_types AS
SELECT u.*,
       u.name AS display_name,
       u.row_description AS description,
       COALESCE(u.resource -> 'schema', '{}'::jsonb) AS schema,
       COALESCE(u.resource -> 'dataExamples', '[]'::jsonb) AS data_examples
FROM (
    SELECT p.*, p.payload -> 'resource' AS resource
    FROM (
        -- The content by its key, row by row, rather than a join (ThemePlanStabilityTest).
        SELECT r.tenant_key, r.catalog_id, r.version_id, r.version, r.resource_id, r.resource_key AS id, CAST(r.name AS TEXT) AS name,
               (SELECT c.payload FROM resource_contents c WHERE c.tenant_key = r.tenant_key AND c.content_hash = r.content_hash) AS payload,
               r.description AS row_description, r.created_at, r.updated_at, r.created_by, r.updated_by, r.revision
        FROM release_wire_resources r
        WHERE r.resource_type = 'dataType'
    ) p
) u;

COMMENT ON VIEW version_data_types IS 'The data types of every catalog version, each as its JSON content (payload: resource, the wire form); a statement filters it by the version it means.';
