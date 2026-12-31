// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { schemaDialectOf } from '@epistola.app/epistola-catalog';

/** Draft 7 and older ignore the keywords beside a `$ref`, as the server does; later ones apply them. */
const DIALECTS_IGNORING_REF_SIBLINGS: ReadonlySet<ReturnType<typeof schemaDialectOf>> = new Set([
  'draft-04',
  'draft-06',
  'draft-07',
] as const);

/** Whether the dialect a schema names in its `$schema` ignores the rules beside a `$ref`. */
export function ignoresRefSiblings(rootSchema: object): boolean {
  const dialect = (rootSchema as { $schema?: unknown }).$schema;
  return DIALECTS_IGNORING_REF_SIBLINGS.has(
    schemaDialectOf(typeof dialect === 'string' ? dialect : undefined),
  );
}

const ALIKE_BESIDE_REF = new Set([
  '$schema',
  '$id',
  'id',
  '$defs',
  'definitions',
  '$comment',
  'title',
  'description',
  'default',
  'examples',
  'deprecated',
  'readOnly',
  'writeOnly',
]);

/** Whether [keyword] accepts and rejects the same data beside a `$ref`, whether it is read or ignored. */
export function isAlikeBesideRef(keyword: string): boolean {
  return ALIKE_BESIDE_REF.has(keyword) || keyword.startsWith('x-');
}
