// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { LitElement, html, nothing } from 'lit';
import { customElement, property } from 'lit/decorators.js';
import type { TemplateDocument, NodeId, Node, PageSettings } from '../types/index.js';
import type { EditorEngine } from '../engine/EditorEngine.js';
import type {
  ComponentDefinition,
  InspectorField,
  InspectorPresentation,
  ScopeDeclaration,
} from '../engine/registry.js';
import type { BlockStylePreset, StyleProperty } from '@epistola.app/epistola-catalog';
import { getNestedValue, setNestedValue } from '../engine/props.js';
import { isEditorStyleApplicable } from '../engine/style-registry.js';
import { EDITOR_UI_ANCHORS } from './editor-ui-anchors.js';
import { fontFamilyValueToSelectValue } from '../engine/font-ref.js';
import { chooseFont } from '../engine/font-catalog.js';
import {
  isValidExpression,
  validateArrayResult,
  validateBooleanResult,
} from '../engine/resolve-expression.js';
import { openExpressionDialog } from './expression-dialog.js';
import {
  renderUnitInput,
  renderColorInput,
  renderSpacingInput,
  renderSelectInput,
  COMPOUND_STYLE_TYPES,
  DEFAULT_SPACING_UNIT,
  type BorderValue,
} from './inputs/style-inputs.js';
import './inputs/BorderInput.js';
import { pageFormatOptions } from './page-format-options.js';

@customElement('epistola-inspector')
export class EpistolaInspector extends LitElement {
  override createRenderRoot() {
    return this;
  }

  @property({ attribute: false }) engine?: EditorEngine;
  @property({ attribute: false }) doc?: TemplateDocument;
  @property({ attribute: false }) selectedNodeId: NodeId | null = null;

  private _unsubState?: () => void;
  private _lastSubscribedEngine?: EditorEngine;

  override updated(changed: Map<string, unknown>): void {
    if (changed.has('engine')) {
      this._resubscribeComponentState();
    }
  }

  override disconnectedCallback(): void {
    this._unsubState?.();
    this._unsubState = undefined;
    this._lastSubscribedEngine = undefined;
    super.disconnectedCallback();
  }

  /**
   * Re-render whenever any component-state changes. The component definition's
   * `getInspectorPresentation` hook (called from render) decides what to do
   * with the current state — this inspector stays agnostic of which keys exist.
   */
  private _resubscribeComponentState(): void {
    if (this._lastSubscribedEngine === this.engine) return;
    this._unsubState?.();
    this._unsubState = undefined;
    this._lastSubscribedEngine = this.engine;
    if (!this.engine) return;
    this._unsubState = this.engine.events.on('component-state:change', () => {
      this.requestUpdate();
    });
  }

  override render() {
    if (!this.engine || !this.doc) {
      return html`<div class="panel-empty">No document</div>`;
    }

    if (!this.selectedNodeId) {
      return this._renderDocumentInspector();
    }

    const node = this.doc.nodes[this.selectedNodeId];
    if (!node) return html`<div class="panel-error">Node not found</div>`;

    const def = this.engine.registry.get(node.type);

    // Components can customise the inspector header label and selectively
    // hide generic sections via `getInspectorPresentation`. The inspector
    // itself stays agnostic of any specific component type.
    const presentation: InspectorPresentation | undefined = def?.getInspectorPresentation?.(
      node,
      this.engine,
    );
    const label =
      presentation?.label ?? def?.getLabel?.(node, this.engine) ?? def?.label ?? node.type;

    return html`
      <div class="epistola-inspector">
        <!-- Node info -->
        <div class="inspector-node-info">
          <div class="inspector-node-label">${label}</div>
          <div
            class="inspector-node-id"
            title="The block's id, as the JSON view and support name it"
          >
            ID ${node.id}
          </div>
        </div>

        <!-- Component-specific inspector (columns, table, etc.) -->
        ${def?.renderInspector ? def.renderInspector({ node, engine: this.engine }) : nothing}

        <!-- Props -->
        ${
          !presentation?.suppressPropsSection && def?.inspector && def.inspector.length > 0
            ? this._renderInspectorFields(node, def)
            : nothing
        }

        <!-- Style preset -->
        ${
          !presentation?.suppressStylePresetSection && this._hasStyles(def?.applicableStyles)
            ? this._renderStylePresetSection(node)
            : nothing
        }

        <!-- Style properties -->
        ${
          !presentation?.suppressStylesSection && this._hasStyles(def?.applicableStyles)
            ? this._renderNodeStyleGroups(node, def?.applicableStyles)
            : nothing
        }

        <!-- Delete -->
        ${
          !presentation?.suppressDeleteSection
            ? html`
                <div
                  class="inspector-delete-section"
                  data-editor-anchor=${EDITOR_UI_ANCHORS.blockDelete}
                >
                  <button
                    class="ep-btn ep-btn-outline ep-btn-destructive ep-btn-full"
                    @click=${this._handleDelete}
                  >
                    Delete Block
                  </button>
                </div>
              `
            : nothing
        }
      </div>
    `;
  }

  // -----------------------------------------------------------------------
  // Document-level inspector (no node selected)
  // -----------------------------------------------------------------------

  private _renderDocumentInspector(): unknown {
    if (!this.engine) return nothing;

    return html`
      <div class="epistola-inspector">
        <!-- Document styles (inheritable only) -->
        ${this._renderDocumentStyleGroups()}

        <!-- Page settings -->
        ${this._renderPageSettings()}
      </div>
    `;
  }

  private _renderDocumentStyleGroups(): unknown {
    if (!this.engine) return nothing;

    const groups = this.engine.styleRegistry.groups;
    const docStyles = (this.doc?.documentStylesOverride ?? {}) as Record<string, unknown>;

    return html`
      <div class="inspector-section" data-editor-anchor=${EDITOR_UI_ANCHORS.documentStyles}>
        <div class="inspector-section-label">Document Styles</div>
        ${groups.map((group) => {
          // Only show inheritable properties for document styles
          const inheritableProps = group.properties.filter((p) => p.inheritable);
          if (inheritableProps.length === 0) return nothing;

          return html`
            <div class="inspector-style-group">
              <div class="inspector-style-group-label">${group.label}</div>
              ${inheritableProps.map((prop) =>
                this._renderStyleProperty(prop, docStyles[prop.key], (value) =>
                  this._handleDocStyleChange(prop.key, value),
                ),
              )}
            </div>
          `;
        })}
      </div>
    `;
  }

  private _renderPageSettings(): unknown {
    if (!this.engine) return nothing;

    const settings = this.engine.resolvedPageSettings;
    // Margin inputs render the OVERRIDE value (so empty input = nil = falls
    // through the cascade).
    const overrideMargins = this.doc?.pageSettingsOverride?.margins;

    return html`
      <div class="inspector-section" data-editor-anchor=${EDITOR_UI_ANCHORS.pageSettings}>
        <div class="inspector-section-label">Page Settings</div>

        <div class="inspector-field">
          <label class="inspector-field-label" for="page-settings-format">Format</label>
          <select
            id="page-settings-format"
            class="ep-select"
            @change=${(e: Event) =>
              this._handlePageSettingChange('format', (e.target as HTMLSelectElement).value)}
          >
            ${pageFormatOptions(settings.format).map(
              (o) => html`
                <option .value=${o.value} ?selected=${settings.format === o.value}>
                  ${o.label}
                </option>
              `,
            )}
          </select>
        </div>

        <div class="inspector-field">
          <label class="inspector-field-label" for="page-settings-orientation">Orientation</label>
          <select
            id="page-settings-orientation"
            class="ep-select"
            @change=${(e: Event) =>
              this._handlePageSettingChange('orientation', (e.target as HTMLSelectElement).value)}
          >
            ${['portrait', 'landscape'].map(
              (o) => html`
                <option .value=${o} ?selected=${settings.orientation === o}>
                  ${o[0].toUpperCase() + o.slice(1)}
                </option>
              `,
            )}
          </select>
        </div>

        <div class="inspector-field">
          <label class="inspector-field-label" for="page-settings-margin-top">Margins (mm)</label>
          <div class="inspector-margins-grid">
            ${(['top', 'right', 'bottom', 'left'] as const).map((side) => {
              const overrideValue = overrideMargins?.[side];
              return html`
                <div class="inspector-margin-field">
                  <span class="style-spacing-label">${side[0].toUpperCase()}</span>
                  <input
                    type="number"
                    id=${`page-settings-margin-${side}`}
                    class="ep-input style-spacing-number"
                    min="0"
                    placeholder="—"
                    .value=${overrideValue != null ? String(overrideValue) : ''}
                    @change=${(e: Event) => {
                      const target = e.target as HTMLInputElement;
                      const raw = target.value;
                      if (raw === '') {
                        this._handleMarginChange(side, undefined);
                        return;
                      }
                      let num = Number(raw);
                      if (!Number.isFinite(num) || num < 0) {
                        // Clamp typed negatives — min="0" is only enforced on submit.
                        num = 0;
                        target.value = '0';
                      }
                      this._handleMarginChange(side, num);
                    }}
                  />
                </div>
              `;
            })}
          </div>
        </div>

        <div class="inspector-field">
          <label class="inspector-field-label" for="page-settings-background-color">
            Background Color
          </label>
          ${renderColorInput(
            settings.backgroundColor ?? '',
            (value) => this._handlePageSettingChange('backgroundColor', value),
            'page-settings-background-color',
          )}
        </div>
      </div>
    `;
  }

  // -----------------------------------------------------------------------
  // Node style editing
  // -----------------------------------------------------------------------

  private _hasStyles(applicableStyles: 'all' | string[] | undefined): boolean {
    if (!applicableStyles) return false;
    if (applicableStyles === 'all') return true;
    return applicableStyles.length > 0;
  }

  private _renderStylePresetSection(node: Node): unknown {
    if (!this.engine) return nothing;

    const theme = this.engine.theme;
    const presets = theme?.blockStylePresets;

    // The catalog declares its presets (contract ADR 0007): offer exactly those, by their names,
    // saying which ones the theme leaves unstyled.
    const available = theme?.availablePresets;
    if (available && available.length > 0) {
      // A theme can keep a preset to some block types; one the block already has stays, to be seen.
      const offered = available.filter((preset) => {
        const types = presets?.[preset.key]?.applicableTo;
        return !types?.length || types.includes(node.type) || node.stylePreset === preset.key;
      });
      return html`
        <div class="inspector-section" data-editor-anchor=${EDITOR_UI_ANCHORS.stylePreset}>
          <label class="inspector-field-label" for="style-preset-select">Style Preset</label>
          <select
            id="style-preset-select"
            class="ep-select"
            @change=${(e: Event) => {
              const value = (e.target as HTMLSelectElement).value;
              this._handleStylePreset(value || undefined);
            }}
          >
            <option value="" ?selected=${!node.stylePreset}>None</option>
            ${offered.map(
              (preset) => html`
                <option
                  .value=${preset.key}
                  title=${preset.description ?? ''}
                  ?selected=${node.stylePreset === preset.key}
                >
                  ${presets?.[preset.key] ? preset.name : `${preset.name} (not styled by this theme)`}
                </option>
              `,
            )}
          </select>
        </div>
      `;
    }

    // If there's a theme with presets, show a dropdown
    if (presets && Object.keys(presets).length > 0) {
      const applicablePresets = this._getApplicablePresets(presets, node.type);

      if (applicablePresets.length > 0) {
        return html`
          <div class="inspector-section" data-editor-anchor=${EDITOR_UI_ANCHORS.stylePreset}>
            <label class="inspector-field-label" for="style-preset-select">Style Preset</label>
            <select
              id="style-preset-select"
              class="ep-select"
              @change=${(e: Event) => {
                const value = (e.target as HTMLSelectElement).value;
                this._handleStylePreset(value || undefined);
              }}
            >
              <option value="" ?selected=${!node.stylePreset}>None</option>
              ${applicablePresets.map(
                ([name, preset]) => html`
                  <option .value=${name} ?selected=${node.stylePreset === name}>
                    ${preset.label}
                  </option>
                `,
              )}
            </select>
          </div>
        `;
      }
    }

    // Fallback: text input for preset name (no theme or no applicable presets)
    return html`
      <div class="inspector-section" data-editor-anchor=${EDITOR_UI_ANCHORS.stylePreset}>
        <label class="inspector-field-label" for="style-preset-input">Style Preset</label>
        <input
          type="text"
          id="style-preset-input"
          class="ep-input"
          .value=${node.stylePreset ?? ''}
          @change=${(e: Event) => {
            const value = (e.target as HTMLInputElement).value;
            this._handleStylePreset(value || undefined);
          }}
          placeholder="None"
        />
      </div>
    `;
  }

  private _getApplicablePresets(
    presets: Record<string, BlockStylePreset>,
    nodeType: string,
  ): [string, BlockStylePreset][] {
    return Object.entries(presets).filter(([, preset]) => {
      if (!preset.applicableTo || preset.applicableTo.length === 0) return true;
      return preset.applicableTo.includes(nodeType);
    });
  }

  private _renderNodeStyleGroups(
    node: Node,
    applicableStyles: 'all' | string[] | undefined,
  ): unknown {
    if (!this.engine) return nothing;

    const groups = this.engine.styleRegistry.groups;
    const inlineStyles = node.styles ?? {};

    return html`
      <div class="inspector-section" data-editor-anchor=${EDITOR_UI_ANCHORS.blockStyles}>
        <div class="inspector-section-label">Styles</div>
        ${groups.map((group) => {
          const filteredProps = this._filterProperties(group.properties, applicableStyles);
          if (filteredProps.length === 0) return nothing;

          return html`
            <div class="inspector-style-group">
              <div class="inspector-style-group-label">${group.label}</div>
              ${filteredProps.map((prop) => {
                const compound = COMPOUND_STYLE_TYPES[prop.type];
                const value = compound
                  ? compound.read(prop.key, inlineStyles)
                  : inlineStyles[prop.key];
                return this._renderStyleProperty(prop, value, (v) =>
                  this._handleNodeStyleChange(prop.key, v, prop.type),
                );
              })}
            </div>
          `;
        })}
      </div>
    `;
  }

  private _filterProperties(
    properties: StyleProperty[],
    applicableStyles: 'all' | string[] | undefined,
  ): StyleProperty[] {
    if (!applicableStyles || applicableStyles === 'all') return properties;
    if (applicableStyles.length === 0) return [];
    return properties.filter((p) => isEditorStyleApplicable(p.key, applicableStyles));
  }

  private _renderStyleProperty(
    prop: StyleProperty,
    value: unknown,
    onChange: (value: unknown) => void,
  ): unknown {
    const inputId = `inspector-style-${prop.key}`;
    return html`
      <div class="inspector-field">
        ${
          prop.type !== 'boolean'
            ? html`<label class="inspector-field-label" for=${inputId}>${prop.label}</label>`
            : nothing
        }
        ${this._renderStyleInput(prop, value, onChange, inputId)}
      </div>
    `;
  }

  private _renderStyleInput(
    prop: StyleProperty,
    value: unknown,
    onChange: (value: unknown) => void,
    inputId: string,
  ): unknown {
    const spacingUnit = this.engine?.theme?.spacingUnit ?? DEFAULT_SPACING_UNIT;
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
        );
      case 'unit':
        return renderUnitInput(
          value,
          prop.units ?? ['px'],
          (v) => onChange(v),
          spacingUnit,
          inputId,
        );
      case 'color':
        return renderColorInput(value, (v) => onChange(v || undefined), inputId);
      case 'spacing':
        return renderSpacingInput(
          value,
          prop.units ?? ['px'],
          (v) => onChange(v),
          spacingUnit,
          inputId,
        );
      case 'border':
        return html`
          <epistola-border-input
            .value=${value as BorderValue | undefined}
            .units=${prop.units ?? ['pt', 'sp']}
            .baseUnit=${spacingUnit}
            @change=${(e: CustomEvent) => onChange(e.detail)}
          ></epistola-border-input>
        `;
      case 'number':
        return html`
          <input
            type="number"
            class="ep-input"
            id=${inputId}
            placeholder="—"
            .value=${value == null ? '' : String(value)}
            @change=${(e: Event) => {
              const raw = (e.target as HTMLInputElement).value;
              onChange(raw === '' ? undefined : Number(raw));
            }}
          />
        `;
      case 'boolean':
        return html`
          <label class="style-boolean-input">
            <input
              type="checkbox"
              id=${inputId}
              .checked=${value === true || value === 'true'}
              @change=${(e: Event) => {
                const checked = (e.target as HTMLInputElement).checked;
                onChange(checked || undefined);
              }}
            />
            ${prop.label}
          </label>
        `;
      case 'text':
      default:
        return html`
          <input
            type="text"
            class="ep-input"
            id=${inputId}
            .value=${String(value ?? '')}
            @change=${(e: Event) => onChange((e.target as HTMLInputElement).value || undefined)}
          />
        `;
    }
  }

  // -----------------------------------------------------------------------
  // Props fields (existing)
  // -----------------------------------------------------------------------

  private _renderInspectorFields(node: Node, def: ComponentDefinition): unknown {
    const props = node.props ?? {};
    return html`
      <div class="inspector-section">
        <div class="inspector-section-label">Properties</div>
        ${def.inspector
          .filter((field) => field.visibleWhen?.(props) ?? true)
          .map((field) => this._renderField(node, field))}
      </div>
    `;
  }

  private _renderField(node: Node, field: InspectorField): unknown {
    const props = node.props ?? {};
    const value = getNestedValue(props, field.key);
    const fieldId = `inspector-prop-${field.key}`;

    switch (field.type) {
      case 'text':
        return html`
          <div class="inspector-field">
            <label class="inspector-field-label" for=${fieldId}>${field.label}</label>
            <input
              type="text"
              class="ep-input"
              id=${fieldId}
              .value=${String(value ?? '')}
              @change=${(e: Event) =>
                this._handlePropChange(field.key, (e.target as HTMLInputElement).value)}
            />
          </div>
        `;
      case 'number':
        return html`
          <div class="inspector-field">
            <label class="inspector-field-label" for=${fieldId}>${field.label}</label>
            <input
              type="number"
              class="ep-input"
              id=${fieldId}
              placeholder="—"
              .value=${value == null ? '' : String(value)}
              @change=${(e: Event) => {
                const raw = (e.target as HTMLInputElement).value;
                this._handlePropChange(field.key, raw === '' ? undefined : Number(raw));
              }}
            />
          </div>
        `;
      case 'boolean':
        return html`
          <div class="inspector-checkbox-field">
            <input
              type="checkbox"
              class="ep-checkbox"
              id=${fieldId}
              .checked=${Boolean(value)}
              @change=${(e: Event) =>
                this._handlePropChange(field.key, (e.target as HTMLInputElement).checked)}
            />
            <label class="inspector-field-label" for=${fieldId}>${field.label}</label>
          </div>
        `;
      case 'unit':
        return html`
          <div class="inspector-field">
            <label class="inspector-field-label" for=${fieldId}>${field.label}</label>
            ${renderUnitInput(
              value,
              field.units ?? ['pt'],
              (v) => this._handlePropChange(field.key, v),
              this.engine?.theme?.spacingUnit ?? DEFAULT_SPACING_UNIT,
              fieldId,
            )}
          </div>
        `;
      case 'select':
        return html`
          <div class="inspector-field">
            <label class="inspector-field-label" for=${fieldId}>${field.label}</label>
            <select
              id=${fieldId}
              class="ep-select"
              @change=${(e: Event) =>
                this._handlePropChange(field.key, (e.target as HTMLSelectElement).value)}
            >
              ${(field.options ?? []).map(
                (opt) => html`
                  <option .value=${String(opt.value)} ?selected=${value === opt.value}>
                    ${opt.label}
                  </option>
                `,
              )}
            </select>
          </div>
        `;
      case 'expression': {
        const exprValue = String(value ?? '');
        const validClass = exprValue
          ? isValidExpression(exprValue)
            ? 'valid'
            : 'invalid'
          : 'empty';

        return html`
          <div class="inspector-field">
            <label class="inspector-field-label" for=${fieldId}>${field.label}</label>
            <button
              id=${fieldId}
              class="inspector-expression-trigger ${validClass}"
              @click=${() => this._openExpressionDialog(field.key, exprValue, node)}
            >
              ${
                exprValue
                  ? html`<code class="inspector-expression-value"
                      >${exprValue.length > 40 ? exprValue.slice(0, 40) + '...' : exprValue}</code
                    >`
                  : html`<span class="inspector-expression-placeholder"
                      >Click to set expression...</span
                    >`
              }
            </button>
          </div>
        `;
      }
      default:
        return html`
          <div class="inspector-field">
            <label class="inspector-field-label" for=${fieldId}>${field.label}</label>
            <div class="inspector-unsupported">Unsupported field type: ${field.type}</div>
          </div>
        `;
    }
  }

  // -----------------------------------------------------------------------
  // Event handlers
  // -----------------------------------------------------------------------

  private _handlePropChange(key: string, value: unknown) {
    if (!this.engine || !this.selectedNodeId) return;

    const node = this.doc!.nodes[this.selectedNodeId];
    if (!node) return;

    let newProps = structuredClone(node.props ?? {});

    const def = this.engine.registry.get(node.type);
    if (def?.onPropChange) {
      newProps = def.onPropChange(key, value, newProps, { engine: this.engine });
    }

    setNestedValue(newProps, key, value);

    // Validate scope conflicts if this component provides scoped variables
    if (def?.scopeProvider) {
      const tempNode = { ...node, props: newProps };
      const proposed = this.engine.getScopeDeclarationAt(this.selectedNodeId, tempNode);
      if (proposed) {
        const conflict = this._findScopeConflict(node, proposed);
        if (conflict) {
          // TODO: show inline validation error in the inspector
          return;
        }
      }
    }

    // Detect alias rename for expression auto-rewrite
    const oldAlias = (node.props ?? {})[key];
    const metadata =
      key === 'itemAlias' &&
      typeof oldAlias === 'string' &&
      typeof value === 'string' &&
      oldAlias !== value
        ? { aliasRename: { oldAlias, newAlias: value } }
        : undefined;

    this.engine.dispatch({
      type: 'UpdateNodeProps',
      nodeId: this.selectedNodeId,
      props: newProps,
      metadata,
    });
  }

  /**
   * Check if proposed scope variables conflict with any existing variable in scope.
   * Returns the conflicting variable path, or null if no conflict.
   */
  private _findScopeConflict(node: Node, proposed: ScopeDeclaration): string | null {
    if (!this.engine || !this.selectedNodeId) return null;

    // Get all visible variables at this position
    const existing = this.engine.getAvailableVariablesAt(this.selectedNodeId);

    // Exclude the current node's own scope (it's being replaced)
    const currentScope = this.engine.getScopeDeclarationAt(this.selectedNodeId, node);
    const currentScopePaths = new Set(currentScope?.variables.map((v) => v.path) ?? []);
    const existingWithoutSelf = existing.filter((f) => !currentScopePaths.has(f.path));

    // Check for any proposed variable that collides with an existing one
    const conflict = proposed.variables.find((v) =>
      existingWithoutSelf.some((e) => e.path === v.path),
    );
    return conflict?.path ?? null;
  }

  private _handleStylePreset(value: string | undefined) {
    if (!this.engine || !this.selectedNodeId) return;
    this.engine.dispatch({
      type: 'SetStylePreset',
      nodeId: this.selectedNodeId,
      stylePreset: value,
    });
  }

  private _handleNodeStyleChange(key: string, value: unknown, type?: string) {
    if (!this.engine || !this.selectedNodeId) return;

    const node = this.doc!.nodes[this.selectedNodeId];
    if (!node) return;

    const newStyles = structuredClone(node.styles ?? {});

    const compound = type ? COMPOUND_STYLE_TYPES[type] : undefined;
    if (compound && value != null && typeof value === 'object') {
      compound.write(key, value, newStyles);
    } else if (value === undefined || value === '') {
      delete newStyles[key];
    } else {
      newStyles[key] = value;
    }

    this.engine.dispatch({
      type: 'UpdateNodeStyles',
      nodeId: this.selectedNodeId,
      styles: newStyles,
    });
  }

  private _handleDocStyleChange(key: string, value: unknown) {
    if (!this.engine || !this.doc) return;

    const newStyles = structuredClone(this.doc.documentStylesOverride ?? {}) as Record<
      string,
      unknown
    >;

    if (value === undefined || value === '') {
      delete newStyles[key];
    } else {
      newStyles[key] = value;
    }

    this.engine.dispatch({
      type: 'UpdateDocumentStyles',
      styles: Object.keys(newStyles).length > 0 ? newStyles : undefined,
    });
  }

  private _handlePageSettingChange(key: string, value: unknown) {
    if (!this.engine || !this.doc) return;

    const current = this.doc.pageSettingsOverride ?? ({} as Partial<PageSettings>);
    const newSettings = { ...current, [key]: value } as PageSettings;

    this.engine.dispatch({
      type: 'UpdatePageSettings',
      settings: newSettings,
    });
  }

  private _handleMarginChange(
    side: 'top' | 'right' | 'bottom' | 'left',
    value: number | undefined,
  ) {
    if (!this.engine || !this.doc) return;

    // Only persist the side the user actually edited. Other sides remain nil
    // and cascade through theme → engine defaults at render time. An undefined
    // value (cleared input) removes the side from the override entirely, leaving
    // it absent so theme/engine defaults apply at render time.
    const existing = (this.doc.pageSettingsOverride?.margins ?? {}) as Partial<
      NonNullable<PageSettings['margins']>
    >;
    const newMargins: NonNullable<PageSettings['margins']> = { ...existing };
    if (value !== undefined && Number.isFinite(value)) {
      newMargins[side] = value;
    } else {
      delete newMargins[side];
    }
    const newSettings = {
      ...this.doc.pageSettingsOverride,
      margins: newMargins,
    } as PageSettings;

    this.engine.dispatch({
      type: 'UpdatePageSettings',
      settings: newSettings,
    });
  }

  private _openExpressionDialog(key: string, currentValue: string, node: Node): void {
    if (!this.engine || !this.selectedNodeId) return;

    // For loop/datatable expressions, highlight array-type fields
    const isLoopExpr =
      (node.type === 'loop' || node.type === 'datatable' || node.type === 'datalist') &&
      key === 'expression.raw';
    const isConditionalExpr = node.type === 'conditional' && key === 'condition.raw';
    const placeholder = isLoopExpr
      ? 'e.g. items'
      : isConditionalExpr
        ? 'e.g. customer.active'
        : 'e.g. customer.name';

    const resultValidator = isLoopExpr
      ? validateArrayResult
      : isConditionalExpr
        ? validateBooleanResult
        : undefined;

    // Component-declared binding rules: each inspector field of type
    // 'expression' may carry a `pathDisabled` predicate. The inspector is
    // generic — it just plumbs the predicate through to the dialog.
    const fieldDef = this.engine.registry.get(node.type)?.inspector.find((f) => f.key === key);

    openExpressionDialog({
      initialValue: currentValue,
      fieldPaths: this.engine.getAvailableVariablesAt(this.selectedNodeId),
      getExampleData: () => this.engine?.getEvaluationContextAt(this.selectedNodeId!) ?? {},
      locale: this.engine.locale,
      label: isLoopExpr ? 'Loop Expression' : isConditionalExpr ? 'Condition' : 'Expression',
      placeholder,
      fieldPathFilter: isLoopExpr ? (fp) => fp.type === 'array' : undefined,
      resultValidator,
      pathDisabled: fieldDef?.pathDisabled,
    }).then(({ value }) => {
      if (value !== null) {
        this._handlePropChange(key, value);
      }
    });
  }

  private _handleDelete() {
    if (!this.engine || !this.selectedNodeId) return;
    const nextSelection = this.engine.getNextSelectionAfterRemove(this.selectedNodeId);
    const result = this.engine.dispatch({
      type: 'RemoveNode',
      nodeId: this.selectedNodeId,
    });
    if (result.ok) {
      this.engine.selectNode(nextSelection);
    }
  }
}

declare global {
  interface HTMLElementTagNameMap {
    'epistola-inspector': EpistolaInspector;
  }
}
