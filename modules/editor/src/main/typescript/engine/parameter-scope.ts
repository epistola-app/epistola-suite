// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Generic parameter-scope provider.
 *
 * For any node whose `props.parameterSchemaSnapshot` declares parameters,
 * exposes the declared parameters as scoped FieldPath entries under the
 * node's `paramsAlias` (default `params`) and evaluates each binding
 * against the outer evaluation context so the canvas preview shows
 * resolved values for `params.foo` / `letter.title`.
 *
 * Today the only parametrised component is the stencil, which carries its
 * schema as a snapshot prop. A future static-parametrised component would
 * need a small enrichment so the scope provider can read its schema from
 * the [ComponentDefinition.parameters] field instead — for now we keep the
 * lookup simple and read directly from props.
 *
 * Resolution order per parameter (per call):
 *   1. Cached value from the async-eval cache (real JSONata, same library
 *      the PDF renderer uses). Cache hit → return it, or `<paramName>`
 *      when the binding found nothing.
 *   2. Cache miss → schedule async evaluation (cache populates + canvas
 *      refreshes when ready). Meanwhile fall through to:
 *   3. Schema default.
 *   4. Synthetic placeholder (`<paramName>`) — so authors editing a stencil
 *      draft (where no bindings exist yet) see something useful in the canvas
 *      instead of a literal `{{params.foo}}`.
 *
 * The params namespace is *always* populated when the schema declares
 * properties, so `params.foo` never falls through to `undefined` and never
 * renders as raw text in the editor.
 */
import type { JsonSchema, JsonSchemaProperty } from '../schema-editor/types.js';
import type { JsonSchemaNode } from '../json-schema/schema-node.js';
import type { ScopeDeclaration, ScopeProviderContext } from './registry.js';
import { evaluateParamAsync, getCachedParamValue } from './parameter-evaluation-cache.js';
import type { Node } from '../types/index.js';

export function buildParameterScope(
  node: Node,
  ctx: ScopeProviderContext,
): ScopeDeclaration | null {
  const props = node.props ?? {};
  const schema = props.parameterSchemaSnapshot as JsonSchema | undefined;
  if (!schema?.properties) return null;
  const alias = (typeof props.paramsAlias === 'string' && props.paramsAlias.trim()) || 'params';
  const bindings = (props.parameterBindings ?? {}) as Record<string, string>;

  const params: Record<string, unknown> = {};
  const outer = ctx.evaluationContext;
  for (const [name, propSchema] of Object.entries(schema.properties)) {
    params[name] = resolveValue(node.id, alias, name, bindings[name], propSchema, outer);
  }

  return {
    variables: [],
    schemaBindings: [
      {
        alias,
        source: { kind: 'schema-root', schema: schema as JsonSchemaNode },
        scopeKind: 'stencil-parameter',
        includeAlias: false,
      },
    ],
    evaluationData: { [alias]: params },
  };
}

function resolveValue(
  nodeId: string,
  alias: string,
  name: string,
  expr: string | undefined,
  propSchema: JsonSchemaProperty | undefined,
  outer: Record<string, unknown> | undefined,
): unknown {
  const trimmed = typeof expr === 'string' ? expr.trim() : '';
  if (trimmed && outer) {
    const cached = getCachedParamValue(nodeId, alias, name, trimmed, outer);
    // A binding that finds nothing (it reads what is not in scope here, or the example lacks it)
    // shows the parameter unbound, rather than an empty value the author cannot tell from a blank.
    // Not its default: the document leaves such a parameter out, and uses the default only for one
    // that is not bound (#1641).
    if (cached.found) return cached.value !== undefined ? cached.value : `<${name}>`;
    // Kick off the async eval; the result populates the cache and triggers
    // ExpressionNodeView.refreshAll, which re-renders chips against the
    // updated scope. While pending we fall through to defaults below.
    evaluateParamAsync(nodeId, alias, name, trimmed, outer);
  }
  return fallback(name, propSchema);
}

function fallback(name: string, propSchema: JsonSchemaProperty | undefined): unknown {
  const def = (propSchema as (JsonSchemaProperty & { default?: unknown }) | undefined)?.default;
  if (def !== undefined) return def;
  // Synthetic placeholder so authors see something while editing a draft
  // (no bindings yet) and consumers see an obvious flag for unbound params.
  return `<${name}>`;
}
