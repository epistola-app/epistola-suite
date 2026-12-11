// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only
// @vitest-environment happy-dom

/**
 * The data types a schema has a field of, as a rich-text field's offer reads them (ADR 0059): a
 * text is offered for a field of its data type outside any list, or the type the schema is based on.
 */

import { describe, expect, it } from 'vitest';
import { dataTypeRefsOf } from './EpistolaSchemaEditor.js';

describe('dataTypeRefsOf', () => {
  it('names the type the schema is based on and each data type field outside a list', () => {
    expect(
      dataTypeRefsOf({
        basedOn: 'epistola:dataType/letter',
        fields: [
          {
            id: 'case',
            name: 'case',
            type: 'dataType',
            required: true,
            ref: 'epistola:dataType/case',
          },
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
            ],
          },
          {
            id: 'decisions',
            name: 'decisions',
            type: 'array',
            required: false,
            arrayItemType: 'dataType',
            itemRef: 'epistola:dataType/decision',
          },
        ],
      }),
    ).toEqual([
      'epistola:dataType/letter',
      'epistola:dataType/case',
      'epistola:dataType/shared/organisation',
    ]);
  });
});
