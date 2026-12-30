// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Rich text with standard texts (richtext-block-v2, ADR 0059) in the data contract editor: a field of
 * that type is read and written back with what it offers, the panel's edits set it, and a type change
 * drops it, since it means nothing on another type.
 */

import { describe, expect, it } from 'vitest';
import {
  applyFieldUpdate,
  jsonSchemaToVisualSchema,
  visualSchemaToJsonSchema,
} from './conversion.js';
import { RICH_TEXT_FIELDS_SCHEMA_REF, type JsonObject, type SchemaField } from '../types.js';
import {
  inlineExpressionPathDisabled,
  richTextVariablePathDisabled,
} from '../binding-compatibility.js';
import { ARRAY_ITEM_FIELD_TYPES, CONTRACT_FIELD_TYPES } from '../field-types.js';

const decision = {
  $ref: RICH_TEXT_FIELDS_SCHEMA_REF,
  title: 'Decision',
  'x-epistola-texts': {
    sources: [{ tags: ['decision'] }, { catalog: 'shared', texts: ['upheld'] }],
  },
  'x-custom': true,
};

function read(prop: JsonObject): SchemaField {
  return jsonSchemaToVisualSchema({ type: 'object', properties: { decision: prop } }).fields[0]!;
}

function written(field: SchemaField): JsonObject {
  const schema = visualSchemaToJsonSchema({ fields: [field] }) as unknown as JsonObject;
  return (schema.properties as JsonObject).decision as JsonObject;
}

describe('rich text with standard texts', () => {
  it('is read as its own type and written back with what it offers', () => {
    const field = read(decision);

    expect(field.type).toBe('richTextFields');
    expect(written(field)).toEqual(decision);
  });

  it('is offered as a contract field, not as a list item', () => {
    expect(CONTRACT_FIELD_TYPES).toContain('richTextFields');
    expect(ARRAY_ITEM_FIELD_TYPES).not.toContain('richTextFields');
  });

  it('takes the sources the panel sets, leaving out a list it leaves empty, and none offers no text', () => {
    const field = applyFieldUpdate(read(decision), {
      textOffer: { sources: [{ catalog: 'shared', texts: [], tags: ['decision'] }] },
    });
    expect(written(field)).toEqual({
      ...decision,
      'x-epistola-texts': { sources: [{ catalog: 'shared', tags: ['decision'] }] },
    });

    const every = applyFieldUpdate(field, { textOffer: { sources: [{ texts: [], tags: [] }] } });
    expect(written(every)).toEqual({ ...decision, 'x-epistola-texts': { sources: [{}] } });

    const none = applyFieldUpdate(field, { textOffer: null });
    expect(written(none)).not.toHaveProperty('x-epistola-texts');
  });

  it('writes where each role is in the data, and leaves out roles when none is bound', () => {
    const bound = applyFieldUpdate(read(decision), {
      textOffer: { sources: [{}], roles: { case: 'case', party: '$$.parties[0]' } },
    });
    expect(written(bound)['x-epistola-texts']).toEqual({
      sources: [{}],
      roles: { case: 'case', party: '$$.parties[0]' },
    });
    // Read back as it was written.
    expect(written(read(written(bound) as never))['x-epistola-texts']).toEqual(
      written(bound)['x-epistola-texts'],
    );

    const unbound = applyFieldUpdate(bound, { textOffer: { sources: [{}], roles: {} } });
    expect(written(unbound)['x-epistola-texts']).toEqual({ sources: [{}] });
  });

  it('drops what it offers on a type change, keeping other extensions', () => {
    const block = applyFieldUpdate(read(decision), { type: 'richTextBlock' });

    expect(written(block)).not.toHaveProperty('x-epistola-texts');
    expect(written(block)['x-custom']).toBe(true);
  });

  it('binds to a Rich Text Variable, not to an inline expression', () => {
    const fp = { path: 'decision', type: 'unknown', ref: RICH_TEXT_FIELDS_SCHEMA_REF } as const;

    expect(richTextVariablePathDisabled(fp)).toBeNull();
    expect(inlineExpressionPathDisabled(fp)).toContain('Rich Text Variable');
  });
});
