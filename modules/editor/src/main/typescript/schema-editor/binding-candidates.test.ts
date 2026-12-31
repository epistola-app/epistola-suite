// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only
// @vitest-environment happy-dom

/**
 * Where a rich-text field's roles can be bound (ADR 0059): each object of a data type the field
 * reaches outside a list, read from the object that holds the field, and the data itself when the
 * schema is based on a data type.
 */

import { describe, expect, it } from 'vitest';
import { bindingCandidatesOf } from './EpistolaSchemaEditor.js';
import type { SchemaField, VisualSchema } from './types.js';

const note = (id: string): SchemaField => ({ id, name: 'note', type: 'string', required: false });
const schema: VisualSchema = {
  basedOn: 'epistola:dataType/letter',
  fields: [
    { id: 'case', name: 'case', type: 'dataType', required: true, ref: 'epistola:dataType/case' },
    note('note'),
    {
      id: 'sender',
      name: 'sender',
      type: 'object',
      required: false,
      nestedFields: [
        {
          id: 'sender.org',
          name: 'org',
          type: 'dataType',
          required: false,
          ref: 'epistola:dataType/shared/organisation',
        },
        {
          id: 'sender.legal-name',
          name: 'legal-name',
          type: 'dataType',
          required: false,
          ref: 'epistola:dataType/shared/organisation',
        },
        note('sender.note'),
      ],
    },
    {
      id: 'decisions',
      name: 'decisions',
      type: 'array',
      required: false,
      arrayItemType: 'object',
      nestedFields: [
        {
          id: 'decisions.party',
          name: 'party',
          type: 'dataType',
          required: false,
          ref: 'epistola:dataType/person',
        },
        note('decisions.note'),
      ],
    },
  ],
};

describe('bindingCandidatesOf', () => {
  it('reads from the data itself for a field at the root, by path, never into a list', () => {
    expect(bindingCandidatesOf(schema, 'note')).toEqual([
      { ref: 'epistola:dataType/case', binding: 'case' },
      { ref: 'epistola:dataType/shared/organisation', binding: 'sender.org' },
      { ref: 'epistola:dataType/shared/organisation', binding: 'sender.`legal-name`' },
      { ref: 'epistola:dataType/letter', binding: '$' },
    ]);
  });

  it('reads its own object by name and the rest through $$ for a nested field', () => {
    expect(bindingCandidatesOf(schema, 'sender.note')).toEqual([
      { ref: 'epistola:dataType/shared/organisation', binding: 'org' },
      { ref: 'epistola:dataType/shared/organisation', binding: '`legal-name`' },
      { ref: 'epistola:dataType/case', binding: '$$.case' },
      { ref: 'epistola:dataType/letter', binding: '$$' },
    ]);
  });

  it('reads its list item by name and the data through $$ for a field in a list', () => {
    expect(bindingCandidatesOf(schema, 'decisions.note')).toEqual([
      { ref: 'epistola:dataType/person', binding: 'party' },
      { ref: 'epistola:dataType/case', binding: '$$.case' },
      { ref: 'epistola:dataType/shared/organisation', binding: '$$.sender.org' },
      { ref: 'epistola:dataType/shared/organisation', binding: '$$.sender.`legal-name`' },
      { ref: 'epistola:dataType/letter', binding: '$$' },
    ]);
  });

  it('knows no field it cannot find', () => {
    expect(bindingCandidatesOf(schema, 'gone')).toEqual([]);
  });
});
