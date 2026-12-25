// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * DocumentStylesSection — Inheritable style properties from the style registry.
 *
 * Reuses the same pattern as EpistolaInspector._renderDocumentStyleGroups():
 * iterates defaultStyleRegistry groups, filters inheritable props, renders
 * with the appropriate input function from style-inputs.ts.
 */

import { html, nothing } from 'lit';
import type { StyleProperty } from '@epistola.app/epistola-catalog';
import { defaultStyleRegistry } from '../../engine/style-registry.js';
import { fontFamilyValueToSelectValue } from '../../engine/font-ref.js';
import { chooseFont } from '../../engine/font-catalog.js';
import {
  renderUnitInput,
  renderColorInput,
  renderSpacingInput,
  renderSelectInput,
} from '../../ui/inputs/style-inputs.js';
import type { ThemeEditorState } from '../ThemeEditorState.js';
import { inheritedStyle, type InheritedValue } from '../inheritance.js';
import { renderInheritedHint } from './InheritedHint.js';

export function renderDocumentStylesSection(state: ThemeEditorState, readOnly = false): unknown {
  const docStyles = state.theme.documentStyles;

  return html`
    <div class="theme-section theme-section-document">
      <h3 class="theme-section-label">Document Styles</h3>
      <p class="theme-section-hint">Default styles inherited by all templates using this theme.</p>
      ${defaultStyleRegistry.groups.map((group) => {
        const inheritableProps = group.properties.filter((p) => p.inheritable);
        if (inheritableProps.length === 0) return nothing;

        return html`
          <div class="inspector-style-group">
            <div class="inspector-style-group-label">${group.label}</div>
            ${inheritableProps.map((prop) =>
              renderStyleProperty(
                prop,
                docStyles[prop.key],
                (value) => state.updateDocumentStyle(prop.key, value),
                state.spacingUnit,
                inheritedStyle(
                  state.resolved,
                  '/documentStyles',
                  state.resolved?.theme.documentStyles,
                  docStyles,
                  prop.key,
                ),
                readOnly,
              ),
            )}
          </div>
        `;
      })}
      <div class="inspector-style-group">
        <div class="inspector-style-group-label">Block spacing</div>
        <p class="theme-section-hint">
          Space around every block. Without a value, blocks keep 6pt below them.
        </p>
        ${(['marginTop', 'marginBottom'] as const).map((key) => {
          const inputId = `theme-block-spacing-${key}`;
          return html`
            <div class="inspector-field">
              <label class="inspector-field-label" for=${inputId}
                >${key === 'marginTop' ? 'Space above' : 'Space below'}</label
              >
              ${renderUnitInput(
                state.theme.defaultBlockStyles?.[key],
                ['pt', 'sp'],
                (v) => state.updateDefaultBlockStyle(key, v),
                state.spacingUnit,
                inputId,
                readOnly,
              )}
              ${renderInheritedHint(
                inheritedStyle(
                  state.resolved,
                  '/defaultBlockStyles',
                  state.resolved?.theme.defaultBlockStyles,
                  state.theme.defaultBlockStyles,
                  key,
                ),
              )}
            </div>
          `;
        })}
      </div>
    </div>
  `;
}

function renderStyleProperty(
  prop: StyleProperty,
  value: unknown,
  onChange: (value: unknown) => void,
  spacingUnit: number,
  inherited: InheritedValue | undefined,
  readOnly = false,
): unknown {
  const inputId = `theme-doc-style-${prop.key}`;
  return html`
    <div class="inspector-field">
      <label class="inspector-field-label" for=${inputId}>${prop.label}</label>
      ${renderStyleInput(prop, value, onChange, spacingUnit, inputId, readOnly)}
      ${renderInheritedHint(inherited)}
    </div>
  `;
}

function renderStyleInput(
  prop: StyleProperty,
  value: unknown,
  onChange: (value: unknown) => void,
  spacingUnit: number,
  inputId: string,
  readOnly = false,
): unknown {
  switch (prop.type) {
    case 'select':
      return renderSelectInput(
        prop.key === 'fontFamily' ? fontFamilyValueToSelectValue(value) : value,
        prop.options ?? [],
        (v, select) =>
          prop.key === 'fontFamily'
            ? chooseFont(v, onChange, select, String(fontFamilyValueToSelectValue(value) ?? ''))
            : onChange(v || undefined),
        inputId,
        readOnly,
      );
    case 'unit':
      return renderUnitInput(
        value,
        prop.units ?? ['px'],
        (v) => onChange(v),
        spacingUnit,
        inputId,
        readOnly,
      );
    case 'color':
      return renderColorInput(value, (v) => onChange(v || undefined), inputId, readOnly);
    case 'spacing':
      return renderSpacingInput(
        value,
        prop.units ?? ['px'],
        (v) => onChange(v),
        spacingUnit,
        inputId,
        readOnly,
      );
    default:
      return html`
        <input
          type="text"
          class="ep-input"
          id=${inputId}
          .value=${String(value ?? '')}
          ?disabled=${readOnly}
          @change=${(e: Event) => onChange((e.target as HTMLInputElement).value || undefined)}
        />
      `;
  }
}
