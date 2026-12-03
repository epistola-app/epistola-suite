// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * The `conditional` block: its body renders when the condition holds, its `else` slot when it does
 * not. Its commands (adding and removing the else branch) are in `conditional-commands.ts`.
 */

import { html, nothing } from 'lit';
import type { ComponentDefinition, SlotRenderOptions } from '../../engine/registry.js';
import type { EditorEngine } from '../../engine/EditorEngine.js';
import type { Node, SlotId, TemplateDocument } from '../../types/index.js';
import {
  applyConditionalCommand,
  CONDITIONAL_COMMAND_TYPES,
  elseSlotOf,
  type ConditionalCommand,
} from './conditional-commands.js';

/** Layout style properties available on conditional nodes. */
const LAYOUT_STYLES = [
  'padding',
  'margin',
  'backgroundColor',
  'border',
  'borderRadius',
  'keepTogether',
  'keepWithNext',
];

export function createConditionalDefinition(): ComponentDefinition {
  return {
    type: 'conditional',
    label: 'Conditional',
    icon: 'git-branch',
    category: 'logic',
    // The body renders when the condition holds, the else slot when it does not.
    slots: [{ name: 'body' }, { name: 'else' }],
    allowedChildren: { mode: 'all' },
    applicableStyles: LAYOUT_STYLES,
    inspector: [
      { key: 'condition.raw', label: 'Condition', type: 'expression' },
      { key: 'inverse', label: 'Inverse', type: 'boolean', defaultValue: false },
    ],
    defaultProps: {
      condition: { raw: '', language: 'jsonata' },
      inverse: false,
    },
    // A conditional made before the else slot existed can get one ("Add else branch").
    commandTypes: CONDITIONAL_COMMAND_TYPES,
    commandHandler: (doc, _indexes, command) =>
      applyConditionalCommand(doc, command as ConditionalCommand),
    renderInspector: ({ node, engine }) => renderConditionalInspector(node, engine as EditorEngine),
    // Each branch says when it shows, also once it holds blocks (#1511).
    renderCanvas: ({ node, doc, renderSlot }) => renderConditionalCanvas(node, doc, renderSlot),
    examples: [
      {
        name: 'show-when-present',
        description:
          'Render the body only when the data field exists. Uses the JSONata $exists() helper.',
        fragment: {
          rootNodeId: 'n-cond-show',
          nodes: {
            'n-cond-show': {
              id: 'n-cond-show',
              type: 'conditional',
              slots: ['s-cond-show-body'],
              props: {
                condition: { raw: '$exists(notes)', language: 'jsonata' },
                inverse: false,
              },
            },
            'n-cond-show-text': {
              id: 'n-cond-show-text',
              type: 'text',
              slots: [],
              props: {
                content: {
                  type: 'doc',
                  content: [
                    {
                      type: 'paragraph',
                      content: [
                        { type: 'text', text: 'Notes: ' },
                        { type: 'expression', attrs: { expression: 'notes' } },
                      ],
                    },
                  ],
                },
              },
            },
          },
          slots: {
            's-cond-show-body': {
              id: 's-cond-show-body',
              nodeId: 'n-cond-show',
              name: 'body',
              children: ['n-cond-show-text'],
            },
          },
        },
      },
      {
        name: 'inverse-else',
        description:
          'Inverted condition — body renders only when the expression is FALSEY. Useful as the "else" branch.',
        fragment: {
          rootNodeId: 'n-cond-else',
          nodes: {
            'n-cond-else': {
              id: 'n-cond-else',
              type: 'conditional',
              slots: ['s-cond-else-body'],
              props: {
                condition: { raw: 'paid', language: 'jsonata' },
                inverse: true,
              },
            },
            'n-cond-else-text': {
              id: 'n-cond-else-text',
              type: 'text',
              slots: [],
              props: {
                content: {
                  type: 'doc',
                  content: [
                    {
                      type: 'paragraph',
                      content: [{ type: 'text', text: 'Payment is due.' }],
                    },
                  ],
                },
              },
            },
          },
          slots: {
            's-cond-else-body': {
              id: 's-cond-else-body',
              nodeId: 'n-cond-else',
              name: 'body',
              children: ['n-cond-else-text'],
            },
          },
        },
      },
    ],
  };
}

/** Inspector section: offers "Add else branch" when the conditional has none. */
export function renderConditionalInspector(node: Node, engine: EditorEngine): unknown {
  if (elseSlotOf(engine.doc, node)) return nothing;
  return html`
    <div class="inspector-section">
      <div class="inspector-section-label">Else</div>
      <button
        class="ep-btn ep-btn-outline ep-btn-sm"
        id=${`conditional-${node.id}-add-else`}
        @click=${() => engine.dispatch({ type: 'AddConditionalElse', nodeId: node.id })}
      >
        Add else branch
      </button>
    </div>
  `;
}

/** The longest condition a branch label shows in full; a longer one is cut off with "…". */
const LABEL_CONDITION_MAX = 48;

/**
 * What a conditional's branch is labelled on the canvas: when the body shows ("If <condition>",
 * or "If not <condition>" for an inverse conditional) and "Else" for the else branch.
 */
export function conditionalSlotLabel(node: Node, slotName: string): string | undefined {
  if (slotName === 'else') return 'Else';
  if (slotName !== 'body') return undefined;
  const condition = node.props?.condition;
  const raw =
    typeof condition === 'object' &&
    condition !== null &&
    'raw' in condition &&
    typeof condition.raw === 'string'
      ? condition.raw.trim()
      : '';
  const shown =
    raw.length > LABEL_CONDITION_MAX ? `${raw.slice(0, LABEL_CONDITION_MAX - 1)}…` : raw;
  const lead = node.props?.inverse === true ? 'If not' : 'If';
  return shown ? `${lead} ${shown}` : `${lead} (no condition yet)`;
}

/**
 * The conditional on the canvas: each branch under its label (`conditionalSlotLabel`), which stays
 * once the branch holds blocks, so the two can still be told apart (#1511).
 */
export function renderConditionalCanvas(
  node: Node,
  doc: TemplateDocument,
  renderSlot: (slotId: SlotId, options?: SlotRenderOptions) => unknown,
): unknown {
  return html`${node.slots.map((slotId) => {
    const slotName = doc.slots[slotId]?.name ?? '';
    return html`
      <div class="canvas-conditional-branch" data-slot-name=${slotName}>
        <span class="canvas-conditional-label" data-testid="conditional-branch-label"
          >${conditionalSlotLabel(node, slotName) ?? slotName}</span
        >
        ${renderSlot(slotId, { emptyHint: 'Drop blocks here' })}
      </div>
    `;
  })}`;
}
