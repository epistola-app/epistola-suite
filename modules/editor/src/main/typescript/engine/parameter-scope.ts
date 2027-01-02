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
 *      the PDF renderer uses). Cache hit → what the binding found, or no
 *      value when it found nothing.
 *   2. Cache miss → schedule async evaluation (cache populates + canvas
 *      refreshes when ready). Meanwhile fall through to:
 *   3. Schema default.
 *
 * A parameter without a value is absent from the evaluation data, as it is in
 * the document, so `$exists(params.foo)` says the same here. For the canvas it
 * has a placeholder (`<foo>`) apart from that data: what shows a value and
 * finds none shows it, so an author editing a stencil (where no bindings exist
 * yet) does not read a literal `{{params.foo}}`.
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
  const placeholders: Record<string, unknown> = {};
  const outer = ctx.evaluationContext;
  for (const [name, propSchema] of Object.entries(schema.properties)) {
    const value = resolveValue(node.id, alias, name, bindings[name], propSchema, outer);
    if (value === undefined) placeholders[name] = `<${name}>`;
    else params[name] = value;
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
    placeholderData: { [alias]: { ...params, ...placeholders } },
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
    // gives no value. Not its default either: the document leaves such a parameter out, and uses the
    // default only for one that is not bound (#1641).
    if (cached.found) return cached.value;
    // Kick off the async eval; the result populates the cache and triggers
    // ExpressionNodeView.refreshAll, which re-renders chips against the
    // updated scope. While pending we fall through to defaults below.
    evaluateParamAsync(nodeId, alias, name, trimmed, outer);
  }
  return (propSchema as (JsonSchemaProperty & { default?: unknown }) | undefined)?.default;
}
