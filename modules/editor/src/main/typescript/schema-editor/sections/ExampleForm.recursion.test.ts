// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { render } from 'lit';
import { describe, expect, it } from 'vitest';
import type { JsonObject, JsonSchema } from '../types.js';
import { renderExampleForm } from './ExampleForm.js';

/** A schema that refers to itself describes fields without end; the form shows only so many. */

function paths(schema: object, data: JsonObject = {}): string[] {
  const container = document.createElement('div');
  render(
    renderExampleForm(schema as unknown as JsonSchema, data, () => {}),
    container,
  );
  return [...container.querySelectorAll('input[id]')].map((input) =>
    input.id.replace('dc-field-', ''),
  );
}

const person = {
  type: 'object',
  properties: { person: { $ref: '#/$defs/person' } },
  $defs: {
    person: {
      type: 'object',
      properties: { name: { type: 'string' }, partner: { $ref: '#/$defs/person' } },
    },
  },
};

describe('the example form of a schema that refers to itself', () => {
  it('shows the fields of an object without a value once', () => {
    expect(paths(person)).toEqual(['person-name', 'person-partner-name']);
  });

  it('shows one level more than there are values', () => {
    expect(paths(person, { person: { partner: { name: 'Ada' } } })).toEqual([
      'person-name',
      'person-partner-name',
      'person-partner-partner-name',
    ]);
  });

  it('says why the next level is not shown', () => {
    const container = document.createElement('div');
    render(
      renderExampleForm(person as unknown as JsonSchema, {}, () => {}),
      container,
    );
    expect(container.textContent).toContain('Fill in partner first');
  });

  it('stops for definitions that refer to each other, and for a branch', () => {
    const schema = {
      type: 'object',
      properties: { a: { $ref: '#/$defs/a' } },
      $defs: {
        a: { type: 'object', properties: { x: { type: 'string' }, b: { $ref: '#/$defs/b' } } },
        b: {
          type: 'object',
          properties: { y: { type: 'string' }, a: { oneOf: [{ $ref: '#/$defs/a' }] } },
        },
      },
    };
    expect(paths(schema)).toEqual(['a-x', 'a-b-y', 'a-b-a-x']);
  });

  it('shows a definition used by two fields under both', () => {
    const schema = {
      type: 'object',
      properties: { home: { $ref: '#/$defs/address' }, work: { $ref: '#/$defs/address' } },
      $defs: { address: { type: 'object', properties: { city: { type: 'string' } } } },
    };
    expect(paths(schema)).toEqual(['home-city', 'work-city']);
  });

  it('shows each field once for a definition that refers to itself in several fields', () => {
    const relatives = ['partner', 'mother', 'father', 'child', 'friend'];
    const schema = {
      type: 'object',
      properties: { person: { $ref: '#/$defs/person' } },
      $defs: {
        person: {
          type: 'object',
          properties: {
            name: { type: 'string' },
            ...Object.fromEntries(relatives.map((r) => [r, { $ref: '#/$defs/person' }])),
          },
        },
      },
    };
    expect(paths(schema)).toEqual(['person-name', ...relatives.map((r) => `person-${r}-name`)]);
  });
});

describe('adding an item whose schema refers to itself', () => {
  it('gives it its fields up to where they repeat', () => {
    const schema = {
      type: 'object',
      properties: { people: { type: 'array', items: { $ref: '#/$defs/person' } } },
      $defs: person.$defs,
    };
    const changes: unknown[] = [];
    const container = document.createElement('div');
    render(
      renderExampleForm(schema as unknown as JsonSchema, { people: [] }, (path, value) =>
        changes.push([path, value]),
      ),
      container,
    );
    container.querySelector<HTMLButtonElement>('button[aria-label^="Add item to"]')!.click();

    expect(changes).toEqual([['people', [{ name: '' }]]]);
  });
});
