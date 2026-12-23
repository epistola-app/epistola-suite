// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { html } from 'lit';
import type { ComponentDefinition } from '../../engine/registry.js';
import type { EditorEngine } from '../../engine/EditorEngine.js';
import { richTextVariablePathDisabled } from '../../schema-editor/binding-compatibility.js';
import './EpistolaRichTextVariablePreview.js';
import { LIST_MARKERS_INSIDE_CLASS, listMarkersInside } from '../../ui/list-markers.js';

/**
 * `richTextVariable` block component — renders the rich-text doc bound at the
 * given data path as block content (paragraphs, lists, marks). The inspector's
 * binding picker uses the registry-aware `richTextVariablePathDisabled`
 * predicate so only rich-text contract fields appear as compatible bindings.
 */
export function createRichTextVariableDefinition(): ComponentDefinition {
  return {
    type: 'richTextVariable',
    label: 'Rich Text Block',
    paletteHint:
      'Formatted text that comes from a data field, such as a letter body your application sends.',
    getLabel: (node, _eng) => {
      const binding = (node.props?.binding as string | undefined) ?? '';
      return binding ? `Rich Text Block — ${binding}` : 'Rich Text Block';
    },
    icon: 'type',
    category: 'content',
    slots: [],
    allowedChildren: { mode: 'none' },
    applicableStyles: 'all',
    inspector: [
      {
        key: 'binding',
        label: 'Binding',
        type: 'expression',
        defaultValue: '',
        pathDisabled: richTextVariablePathDisabled,
      },
    ],
    defaultStyles: { marginBottom: '1.5sp' },
    defaultProps: { binding: '' },
    renderCanvas: ({ node, engine: eng }) => {
      const binding = (node.props?.binding as string | undefined) ?? '';
      const markersInside = listMarkersInside(
        (eng as EditorEngine).getResolvedNodeStyles(node.id).textAlign,
      );
      return html`
        <div class="rich-text-variable-canvas ${markersInside ? LIST_MARKERS_INSIDE_CLASS : ''}">
          <epistola-rich-text-variable-preview
            .engine=${eng}
            .nodeId=${node.id}
            .binding=${binding}
          ></epistola-rich-text-variable-preview>
        </div>
      `;
    },
    examples: [
      {
        name: 'minimal',
        description:
          'Renders the rich-text value bound at the given data path as block content (paragraphs, lists, marks).',
        fragment: {
          rootNodeId: 'n-richtextvar-minimal',
          nodes: {
            'n-richtextvar-minimal': {
              id: 'n-richtextvar-minimal',
              type: 'richTextVariable',
              slots: [],
              props: { binding: 'customer.bio' },
            },
          },
          slots: {},
        },
      },
    ],
  };
}
