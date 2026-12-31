// SPDX-FileCopyrightText: Epistola Nederland B.V.
// SPDX-License-Identifier: AGPL-3.0-only
// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest';
import { mountDataForm } from './data-form-lib.ts';
import { fromData } from './prosemirror/richTextBlockV2Schema.ts';
const paragraph = (value: string) => ({
  type: 'paragraph',
  content: [{ type: 'text', text: value }],
});
const answer = (value: string) => ({
  total: 1,
  texts: [
    {
      key: 'greeting',
      name: 'Greeting',
      content: [paragraph(value)],
      placeholders: [{ id: 'name', label: 'Name', status: 'found' as const, value }],
    },
  ],
});
const deferred = () => {
  let resolve!: (v: any) => void;
  const promise = new Promise<any>((r) => {
    resolve = r;
  });
  return { promise, resolve };
};
const flush = async () => {
  for (let i = 0; i < 8; i++) await Promise.resolve();
};
function mount(load: any) {
  const container = document.createElement('div');
  document.body.append(container);
  mountDataForm({
    container,
    definition: {
      kind: 'generated',
      schema: {
        type: 'object',
        properties: {
          applicant: { type: 'string' },
          note: {
            $ref: 'https://epistola.app/schemas/richtext-block-v2.json',
            'x-epistola-texts': { sources: [{}] },
          },
        },
      },
    },
    data: { applicant: 'Ann' },
    problems: [],
    onChange: () => {},
    textOptions: load,
  });
  return {
    container,
    change(value: string) {
      const field = container.querySelector<HTMLInputElement>('#field-applicant')!;
      field.value = value;
      field.dispatchEvent(new Event('input', { bubbles: true }));
    },
    shown() {
      return (container.querySelector('epistola-rich-text-input') as any).texts[0].content[0]
        .content[0].text;
    },
  };
}
afterEach(() => {
  vi.useRealTimers();
  document.body.replaceChildren();
});
describe('standard text option refresh', () => {
  it('shows a value of the text the answer names, and only of that catalog', () => {
    const value = (catalog?: string) => ({
      type: 'doc',
      content: [
        {
          type: 'paragraph',
          content: [
            {
              type: 'value',
              attrs: {
                text: 'greeting',
                id: 'name',
                label: 'Name',
                ...(catalog ? { catalog } : {}),
              },
            },
          ],
        },
      ],
    });
    const own = fromData(value(), answer('Ann').texts) as any;
    expect(own.content[0].content[0].attrs.shown).toBe('Ann');
    const other = fromData(value('shared'), answer('Ann').texts) as any;
    expect(other.content[0].content[0].attrs.shown).toBeNull();
  });
  it('refreshes for data changed while the initial options request was pending', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    const initial = deferred();
    const load = vi
      .fn()
      .mockImplementationOnce(() => initial.promise)
      .mockResolvedValue(answer('Bob'));
    const form = mount(load);
    await flush();
    expect(load).toHaveBeenCalledTimes(1);
    form.change('Bob');
    await vi.advanceTimersByTimeAsync(700);
    initial.resolve(answer('Ann'));
    await flush();
    await vi.advanceTimersByTimeAsync(700);
    await flush();
    expect(load).toHaveBeenCalledTimes(2);
    expect(form.shown()).toBe('Bob');
  });
  it('does not replace the latest response with an older response', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    const older = deferred(),
      newer = deferred();
    const load = vi
      .fn()
      .mockResolvedValueOnce(answer('Ann'))
      .mockImplementationOnce(() => older.promise)
      .mockImplementationOnce(() => newer.promise);
    const form = mount(load);
    await flush();
    await vi.advanceTimersByTimeAsync(0);
    form.change('Bob');
    await vi.advanceTimersByTimeAsync(601);
    form.change('Cara');
    await vi.advanceTimersByTimeAsync(601);
    expect(load).toHaveBeenCalledTimes(3);
    newer.resolve(answer('Cara'));
    await flush();
    expect(form.shown()).toBe('Cara');
    older.resolve(answer('Bob'));
    await flush();
    expect(form.shown()).toBe('Cara');
  });
});
