// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// @vitest-environment happy-dom

import { afterEach, describe, expect, it } from 'vitest';
import './StencilParameterDefinitionsPanel.js';
import type { StencilParameterDefinitionsPanel } from './StencilParameterDefinitionsPanel.js';
import type { JsonSchema } from '../../data-contract/types.js';

/**
 * Defining a stencil's parameters with defaults (#1545): what the author types reaches the schema the
 * dialog saves, a required parameter with a default needs no binding, and a default that does not fit
 * the type is said before saving instead of refused by the server.
 */

interface Mounted {
  panel: StencilParameterDefinitionsPanel;
  /** The last schema emitted, or null while the panel reports itself invalid. */
  last: () => JsonSchema | null;
  valid: () => boolean;
}

async function mount(schema?: JsonSchema): Promise<Mounted> {
  const panel = document.createElement(
    'stencil-parameter-definitions-panel',
  ) as StencilParameterDefinitionsPanel;
  panel.schema = schema;
  let last: JsonSchema | null = schema ?? null;
  let valid = true;
  panel.addEventListener('parameter-schema-change', (e) => {
    const detail = (e as CustomEvent<{ schema: JsonSchema; valid: boolean }>).detail;
    last = detail.schema;
    valid = detail.valid;
  });
  panel.addEventListener('parameter-schema-validation', (e) => {
    valid = (e as CustomEvent<{ valid: boolean }>).detail.valid;
    if (!valid) last = null;
  });
  document.body.appendChild(panel);
  await panel.updateComplete;
  return { panel, last: () => last, valid: () => valid };
}

afterEach(() => {
  document.body.innerHTML = '';
});

async function settle(panel: StencilParameterDefinitionsPanel) {
  await panel.updateComplete;
}

function field(panel: Element, label: string): HTMLInputElement | HTMLSelectElement {
  const labels = [...panel.querySelectorAll('label')];
  const match = labels.find((l) => l.textContent?.trim().startsWith(label));
  if (!match) throw new Error(`No field labelled ${label}`);
  if (match.htmlFor) return panel.querySelector(`#${CSS.escape(match.htmlFor)}`)!;
  return match.parentElement!.querySelector('input, select, textarea')!;
}

async function type(panel: StencilParameterDefinitionsPanel, label: string, value: string) {
  const input = field(panel, label) as HTMLInputElement;
  input.value = value;
  input.dispatchEvent(new Event('input'));
  await settle(panel);
}

async function check(panel: StencilParameterDefinitionsPanel, label: string, checked = true) {
  const input = field(panel, label) as HTMLInputElement;
  input.checked = checked;
  input.dispatchEvent(new Event('change'));
  await settle(panel);
}

async function choose(panel: StencilParameterDefinitionsPanel, label: string, value: string) {
  const select = field(panel, label) as HTMLSelectElement;
  select.value = value;
  select.dispatchEvent(new Event('change'));
  await settle(panel);
}

async function addParameter(panel: StencilParameterDefinitionsPanel, name: string) {
  [...panel.querySelectorAll('button')]
    .find((b) => b.textContent?.includes('Add parameter'))!
    .click();
  await settle(panel);
  await type(panel, 'Name', name);
}

function listItem(panel: Element, name: string): HTMLElement {
  return [...panel.querySelectorAll<HTMLElement>('div[style*="cursor: pointer"]')].find((el) =>
    el.textContent?.trim().startsWith(name),
  )!;
}

describe('a required parameter with a default', () => {
  it('keeps both when the default is typed after checking Required', async () => {
    const { panel, last, valid } = await mount();
    await addParameter(panel, 'naam');
    await check(panel, 'Required');
    await type(panel, 'Default', 'Jan');

    expect(valid()).toBe(true);
    expect(last()).toEqual({
      type: 'object',
      properties: { naam: { type: 'string', default: 'Jan' } },
      required: ['naam'],
    });
  });

  it('keeps both when Required is checked after typing the default', async () => {
    const { panel, last } = await mount();
    await addParameter(panel, 'naam');
    await type(panel, 'Default', 'Jan');
    await check(panel, 'Required');

    expect(last()?.required).toEqual(['naam']);
    expect(last()?.properties?.naam).toMatchObject({ default: 'Jan' });
  });

  it('shows the saved default again when the dialog is reopened', async () => {
    const { panel } = await mount({
      type: 'object',
      properties: { naam: { type: 'string', default: 'Jan' } },
      required: ['naam'],
    });

    expect((field(panel, 'Default') as HTMLInputElement).value).toBe('Jan');
    expect((field(panel, 'Required') as HTMLInputElement).checked).toBe(true);
  });

  it('drops only the default when it is cleared', async () => {
    const { panel, last } = await mount({
      type: 'object',
      properties: { naam: { type: 'string', default: 'Jan' } },
      required: ['naam'],
    });
    await type(panel, 'Default', '');

    expect(last()).toEqual({
      type: 'object',
      properties: { naam: { type: 'string' } },
      required: ['naam'],
    });
  });

  it('edits the default of the parameter selected, not another', async () => {
    const { panel, last } = await mount();
    await addParameter(panel, 'naam');
    await type(panel, 'Default', 'Jan');
    await addParameter(panel, 'plaats');
    await check(panel, 'Required');
    await type(panel, 'Default', 'Utrecht');
    listItem(panel, 'naam').click();
    await settle(panel);

    expect((field(panel, 'Default') as HTMLInputElement).value).toBe('Jan');
    expect(last()?.properties).toEqual({
      naam: { type: 'string', default: 'Jan' },
      plaats: { type: 'string', default: 'Utrecht' },
    });
    expect(last()?.required).toEqual(['plaats']);
  });
});

describe('a default of each type', () => {
  const cases: Array<[string, boolean, string, unknown, Record<string, unknown>]> = [
    ['number', false, '12.5', 12.5, { type: 'number' }],
    ['integer', false, '3', 3, { type: 'integer' }],
    ['boolean', false, 'false', false, { type: 'boolean' }],
    ['date', false, '2026-12-04', '2026-12-04', { type: 'string', format: 'date' }],
    ['string', true, 'a, b', ['a', 'b'], { type: 'array', items: { type: 'string' } }],
    ['number', true, '1, 2', [1, 2], { type: 'array', items: { type: 'number' } }],
  ];

  for (const [type_, isList, text, expected, shape] of cases) {
    it(`stores ${isList ? 'a list of ' : ''}${type_} '${text}' typed`, async () => {
      const { panel, last, valid } = await mount();
      await addParameter(panel, 'waarde');
      await choose(panel, 'Type', type_);
      if (isList) await check(panel, 'List of values');
      await check(panel, 'Required');
      await type(panel, isList ? 'Default (comma-separated)' : 'Default', text);

      expect(valid()).toBe(true);
      expect(last()?.properties?.waarde).toMatchObject({ ...shape, default: expected });
    });
  }

  for (const [type_, text] of [
    ['number', 'twaalf'],
    ['integer', '1.5'],
    ['boolean', 'ja'],
    ['date', '4 december'],
  ] as const) {
    it(`says that '${text}' is no ${type_} before saving`, async () => {
      const { panel, valid } = await mount();
      await addParameter(panel, 'waarde');
      await choose(panel, 'Type', type_);
      await type(panel, 'Default', text);

      expect(valid()).toBe(false);
      expect(panel.textContent).toContain(`Default '${text}' is not`);
    });
  }
});
