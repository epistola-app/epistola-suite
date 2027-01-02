-- SPDX-FileCopyrightText: Epistola Nederland B.V.
--
-- SPDX-License-Identifier: AGPL-3.0-only

-- What an installation holds that 2.2.x ignores: run it before rolling back to 2.2.x, while the newer
-- version still runs. It only reads. No rows: a rollback loses nothing of the features below. See
-- docs/upgrades.md, "Rolling back to 2.2".
--
--   psql "$DATABASE_URL" -f 2.2-rollback-check.sql
--
-- `version` is a release's number, or the draft's name, 'next version' for a catalog's own draft.
WITH stored AS (
    SELECT r.tenant_key, c.namespace || '/' || c.catalog_key AS catalog,
           COALESCE(v.version, v.name, 'next version') AS version,
           r.resource_type, r.resource_key, r.content_hash, rc.payload -> 'resource' AS resource
    FROM release_resources r
    JOIN catalog_versions v ON v.tenant_key = r.tenant_key AND v.version_id = r.version_id
    JOIN catalogs c ON c.tenant_key = v.tenant_key AND c.catalog_id = v.catalog_id
    JOIN resource_contents rc ON rc.tenant_key = r.tenant_key AND rc.content_hash = r.content_hash
    WHERE r.parent_id IS NULL
)
SELECT tenant_key, 'data type' AS feature, catalog, version, resource_type, resource_key
FROM stored WHERE resource_type = 'dataType'
UNION ALL
SELECT tenant_key, 'includes a data type', catalog, version, resource_type, resource_key
FROM stored s
WHERE resource_type IN ('template', 'stencil')
  AND EXISTS (SELECT 1 FROM resource_references x
              WHERE x.tenant_key = s.tenant_key AND x.content_hash = s.content_hash AND x.resource_type = 'dataType')
UNION ALL
SELECT tenant_key, 'standard text', catalog, version, resource_type, resource_key
FROM stored WHERE resource_type = 'text'
UNION ALL
SELECT tenant_key, 'offers standard texts', catalog, version, resource_type, resource_key
FROM stored WHERE resource_type IN ('template', 'stencil')
  AND jsonb_path_exists(resource, '$.**."$ref" ? (@ == "https://epistola.app/schemas/richtext-block-v2.json")')
UNION ALL
SELECT tenant_key, 'theme inheritance', catalog, version, resource_type, resource_key
FROM stored WHERE resource_type = 'theme' AND jsonb_path_exists(resource, '$.inheritsFrom[*]')
UNION ALL
SELECT tenant_key, 'format checks', catalog, version, resource_type, resource_key
FROM stored WHERE resource_type = 'template' AND resource ->> 'checkFormats' IS NOT NULL
UNION ALL
SELECT tenant_key, 'caller context', NULL, NULL, 'generation request', COUNT(*) || ' requests'
FROM document_generation_requests WHERE context IS NOT NULL GROUP BY tenant_key
UNION ALL
-- Kept apart from the requests, for a time of its own: these are still to be collected, or can be again.
SELECT tenant_key, 'caller context', NULL, NULL, 'generation result', COUNT(*) || ' results'
FROM generation_results WHERE jsonb_typeof(context) <> 'null' GROUP BY tenant_key
ORDER BY 1, 2, 3, 4, 5, 6;
