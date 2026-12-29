// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
import { EpistolaSchemaEditor } from './EpistolaSchemaEditor.js';
import type { JsonSchema } from './types.js';

afterEach(() => document.body.replaceChildren());

const schema: JsonSchema = {
  type: 'object',
  properties: {
    a: { type: 'string' },
    b: { type: 'integer' },
    address: { type: 'object', properties: { city: { type: 'string' } } },
  },
  required: ['a', 'b'],
};
const data = { a: 'first', b: 2, address: { city: 'Utrecht' } };

async function rename(to: string) {
  const editor = new EpistolaSchemaEditor();
  editor.init(schema, [{ id: 'example-1', name: 'Example 1', data }], {});
  document.body.append(editor);
  await editor.updateComplete;

  // The first field, `a`, is selected on open.
  const name = editor.querySelector<HTMLInputElement>('[data-schema-field-name]')!;
  name.value = to;
  name.dispatchEvent(new Event('change'));
  await editor.updateComplete;
  return { editor, name };
}

describe('renaming a field', () => {
  it('refuses the name of a field beside it, keeping both and their example values', async () => {
    const { editor, name } = await rename('b');

    expect(editor.contractState?.schema).toEqual(schema);
    expect(editor.contractState?.dataExamples[0].data).toEqual(data);
    expect(name.value).toBe('a');
  });

  it('accepts the name of a field in another object', async () => {
    const { editor } = await rename('city');

    expect(Object.keys(editor.contractState!.schema!.properties!)).toEqual([
      'city',
      'b',
      'address',
    ]);
    expect(editor.contractState?.dataExamples[0].data).toEqual({
      city: 'first',
      b: 2,
      address: { city: 'Utrecht' },
    });
  });
});
