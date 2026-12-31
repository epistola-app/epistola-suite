// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * The data types the schema editor follows (contract ADR 0009, suite ADR 0061 section 5): the page
 * hands over what its catalog version reaches, and the contract module's TypeScript resolver reads
 * references in it, so the fields, the example checks and the field-type list follow every edit
 * without a round trip.
 */

import {
  dataTypeReference,
  dataTypeScope,
  type DataTypeDependency,
  type DataTypeScope,
  fieldView,
  parseSchemaReference,
  resolveExample,
  type SchemaObject,
} from '@epistola.app/epistola-catalog';
import type { JsonObject, JsonSchema, JsonValue } from './types.js';

/** One data type as the page hands it over. */
export interface ReachableDataType {
  key: string;
  name: string;
  schema: JsonObject;
  dataExamples: { key: string; name: string; data: JsonValue }[];
  /** Its page. */
  href: string;
}

/** One catalog version reached, with its data types and where its aliases lead. */
export interface ReachableCatalog {
  catalog: {
    registry: string | null;
    namespace: string | null;
    key: string;
    version?: string | null;
  };
  name: string;
  dataTypes: ReachableDataType[];
  /** The catalog version each alias names, by id; null where the tenant lacks it. */
  dependencies: Record<string, string | null>;
}

/** What the catalog version holding the schema reaches: [catalogs] by id, [root] its own. */
export interface ReachableDataTypes {
  root: string;
  catalogs: Record<string, ReachableCatalog>;
}

/** A data type the schema can name, as the field-type list offers it. */
export interface DataTypeChoice {
  /** The reference that names it, `epistola:dataType/[{alias}/]{key}`. */
  reference: string;
  name: string;
  /** The catalog it is in, when it is another catalog's. */
  catalogName: string | null;
  href: string;
  dataType: ReachableDataType;
}

/** Whether [ref] names a data type, `epistola:dataType/[{alias}/]{key}`. */
export function isDataTypeReference(ref: unknown): ref is string {
  return typeof ref === 'string' && parseSchemaReference(ref).kind === 'dataType';
}

/** Whether [schema] names a data type anywhere, so resolving it can change it. */
function namesDataType(value: unknown): boolean {
  if (Array.isArray(value)) return value.some(namesDataType);
  if (typeof value !== 'object' || value === null) return false;
  return Object.entries(value).some(([keyword, member]) =>
    keyword === '$ref' ? isDataTypeReference(member) : namesDataType(member),
  );
}

/** Whether [data] takes a value from a data type's example (`$epistolaExample`). */
function takesExample(value: unknown): boolean {
  if (Array.isArray(value)) return value.some(takesExample);
  if (typeof value !== 'object' || value === null) return false;
  return '$epistolaExample' in value || Object.values(value).some(takesExample);
}

/**
 * Reads data type references in what a page reached; with nothing reached it follows none, and
 * every schema and example is used as it is.
 */
export class DataTypeResolver {
  private readonly scopes = new Map<string, DataTypeScope>();
  readonly scope: DataTypeScope | null;

  /**
   * @param self the key of the data type being edited, when it is one: it is not offered, since
   *   naming itself is a cycle.
   */
  private readonly reach: ReachableDataTypes | null;
  private readonly self: string | null;

  constructor(reach: ReachableDataTypes | null, self: string | null = null) {
    this.reach = reach;
    this.self = self;
    this.scope = reach && reach.catalogs[reach.root] ? this.scopeOf(reach, reach.root) : null;
  }

  private scopeOf(reach: ReachableDataTypes, id: string): DataTypeScope {
    const known = this.scopes.get(id);
    if (known) return known;
    const reached = reach.catalogs[id];
    const dataTypes = Object.fromEntries(
      reached.dataTypes.map((dataType) => [dataType.key, dataType]),
    );
    const scope = dataTypeScope(reached.catalog, dataTypes, (alias): DataTypeDependency => {
      if (!(alias in reached.dependencies)) return { kind: 'undeclared' };
      const target = reached.dependencies[alias];
      return target && reach.catalogs[target]
        ? { kind: 'declared', scope: this.scopeOf(reach, target) }
        : { kind: 'unavailable' };
    });
    this.scopes.set(id, scope);
    return scope;
  }

  /** The data types the schema can name: its own catalog's, then each declared catalog's, by name. */
  choices(): DataTypeChoice[] {
    const reach = this.reach;
    if (!reach) return [];
    const root = reach.catalogs[reach.root];
    if (!root) return [];
    const own = root.dataTypes
      .filter((dataType) => dataType.key !== this.self)
      .map((dataType) => this.choice(null, dataType, null));
    const declared = Object.entries(root.dependencies).flatMap(([alias, id]) => {
      const catalog = id ? reach.catalogs[id] : undefined;
      return catalog
        ? catalog.dataTypes.map((dataType) => this.choice(alias, dataType, catalog.name))
        : [];
    });
    return [...own, ...declared];
  }

  private choice(
    alias: string | null,
    dataType: ReachableDataType,
    catalogName: string | null,
  ): DataTypeChoice {
    return {
      reference: dataTypeReference(alias, dataType.key),
      name: dataType.name,
      catalogName,
      href: dataType.href,
      dataType,
    };
  }

  /** The data type [ref] names, as the schema's catalog reads it; null when it names none reached. */
  describe(ref: string): DataTypeChoice | null {
    const parsed = parseSchemaReference(ref);
    if (parsed.kind !== 'dataType' || !this.reach) return null;
    const root = this.reach.catalogs[this.reach.root];
    if (!root) return null;
    const id = parsed.alias === null ? this.reach.root : root.dependencies[parsed.alias];
    const catalog = id ? this.reach.catalogs[id] : undefined;
    const dataType = catalog?.dataTypes.find((candidate) => candidate.key === parsed.key);
    if (!catalog || !dataType) return null;
    return this.choice(parsed.alias, dataType, parsed.alias === null ? null : catalog.name);
  }

  /**
   * [schema] with each data type it names followed and merged in (the field view, contract ADR 0009
   * part 3b): what the example form, its checks and generation read. Unchanged when it names none.
   */
  resolveSchema<T extends JsonSchema | JsonObject | null>(schema: T): T {
    if (!this.scope || !schema || !namesDataType(schema)) return schema;
    return fieldView(schema as unknown as SchemaObject, this.scope) as unknown as T;
  }

  /** The data type [ref] names as the field view sees it, or null when it names none reached. */
  private viewOf(ref: string): JsonObject | null {
    if (!this.describe(ref)) return null;
    const view = this.resolveSchema({ $ref: ref } as JsonObject);
    return view.$ref === undefined ? view : null;
  }

  /** Whether [ref] names an object data type: one a contract can be based on. */
  isObject(ref: string): boolean {
    const view = this.viewOf(ref);
    return (
      view !== null &&
      (view.type === 'object' || (view.type === undefined && view.properties !== undefined))
    );
  }

  /** The names of the fields an object data type [ref] names has; none when it is not reached. */
  fieldNames(ref: string): string[] {
    return Object.keys((this.viewOf(ref)?.properties as JsonObject | undefined) ?? {});
  }

  /** Whether [ref] names a data type that rejects the fields it does not name. */
  isClosed(ref: string): boolean {
    return this.viewOf(ref)?.additionalProperties === false;
  }

  /** [data] with each value taken from a data type's example replaced by that example's data. */
  resolveData<T extends JsonValue>(data: T): T {
    if (!this.scope || !takesExample(data)) return data;
    return resolveExample(data, this.scope).data as T;
  }
}
