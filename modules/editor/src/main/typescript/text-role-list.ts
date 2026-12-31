// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * The role list of a standard text's settings (ADR 0059), mounted by the text page beside the
 * wording editor of `text-editor-lib.ts`, which re-exports it.
 */

import { placeholderId } from './prosemirror/textContentSchema.js';
import type { TextRole } from './text-model.js';
import { element } from './text-element.js';

/** A data type a role may name, as the page lists them. */
export interface RoleDataType {
  reference: string;
  name: string;
  /** The alias of the catalog it is in; null for the text's own. */
  alias?: string | null;
}

export interface RoleListLabels {
  /** The field for what a person calls the role. */
  label?: string;
  /** The field for its name, which a template's binding uses. */
  name?: string;
  /** The choice of its data type. */
  type?: string;
  add?: string;
  /** The button that removes a role: `{0}` is its label. */
  remove?: string;
  /** Why a role cannot be removed. */
  inUse?: string;
  /** When there is none yet. */
  empty?: string;
  /** What a new role is called until it is named. */
  newRole?: string;
}

export interface RoleListOptions {
  container: HTMLElement;
  roles: Record<string, TextRole>;
  dataTypes: RoleDataType[];
  readOnly?: boolean;
  labels?: RoleListLabels;
  /** The roles a placeholder reads, which cannot be removed. */
  inUse?: () => Set<string>;
  onChange?: (roles: Record<string, TextRole>) => void;
}

export interface RoleListInstance {
  getRoles(): Record<string, TextRole>;
  /** Redraws, as what is in use changed. */
  refresh(): void;
}

/** A role's name as a template binds it: `TextFields` ids, at most 50 characters. */
export const ROLE_NAME_PATTERN = /^[a-z0-9]+(-[a-z0-9]+)*$/;

/**
 * The roles of a text (ADR 0059): each a label, a name a template's field binds, and a data type.
 * A role a placeholder reads cannot be removed; its name is fixed once a placeholder reads it, so
 * templates that bind it keep working.
 */
export function mountRoleList(options: RoleListOptions): RoleListInstance {
  const { container, dataTypes, readOnly = false, labels = {} } = options;
  const rows: Array<{ name: string; label: string; type: string }> = Object.entries(
    options.roles,
  ).map(([name, role]) => ({
    name,
    label: role.label,
    type: role.type.$ref,
  }));
  const inUse = options.inUse ?? (() => new Set<string>());
  container.classList.add('stdtext-roles');

  const getRoles = (): Record<string, TextRole> =>
    Object.fromEntries(
      rows
        .filter((row) => row.name && row.type)
        .map((row) => [
          row.name,
          { label: row.label.trim() || row.name, type: { $ref: row.type } },
        ]),
    );
  const changed = () => options.onChange?.(getRoles());

  function render(): void {
    const used = inUse();
    const list = element('div', 'stdtext-role-rows');
    if (rows.length === 0)
      list.append(element('p', 'form-hint', labels.empty ?? 'No roles: the text has only blanks.'));
    rows.forEach((row, index) => {
      const line = element('div', 'stdtext-role-row');
      line.dataset.role = row.name;
      const label = element('input', 'ep-input ep-input-sm');
      label.type = 'text';
      label.maxLength = 200;
      label.value = row.label;
      label.readOnly = readOnly;
      label.setAttribute('aria-label', labels.label ?? 'Role');
      label.dataset.roleLabel = '';
      const name = element('input', 'ep-input ep-input-sm');
      name.type = 'text';
      name.maxLength = 50;
      name.value = row.name;
      name.pattern = ROLE_NAME_PATTERN.source;
      // Templates bind it by this name: fixed once a placeholder reads it.
      name.readOnly = readOnly || used.has(row.name);
      name.setAttribute('aria-label', labels.name ?? 'Name in templates');
      name.dataset.roleName = '';
      const type = element('select', 'ep-select ep-select-sm');
      type.disabled = readOnly;
      type.setAttribute('aria-label', labels.type ?? 'Data type');
      type.dataset.roleType = '';
      for (const dataType of dataTypes) {
        const option = element(
          'option',
          '',
          dataType.alias ? `${dataType.name} (${dataType.alias})` : dataType.name,
        );
        option.value = dataType.reference;
        type.append(option);
      }
      if (row.type && !dataTypes.some((d) => d.reference === row.type)) {
        const unlisted = element('option', '', row.type);
        unlisted.value = row.type;
        type.append(unlisted);
      }
      type.value = row.type;
      label.addEventListener('input', () => {
        row.label = label.value;
        changed();
      });
      name.addEventListener('change', () => {
        const next = name.value.trim();
        if (
          !ROLE_NAME_PATTERN.test(next) ||
          rows.some((other, i) => i !== index && other.name === next)
        ) {
          name.value = row.name;
          return;
        }
        row.name = next;
        line.dataset.role = next;
        changed();
      });
      type.addEventListener('change', () => {
        row.type = type.value;
        changed();
      });
      line.append(label, name, type);
      if (!readOnly) {
        const remove = element(
          'button',
          'ep-btn ep-btn-sm ep-btn-outline',
          (labels.remove ?? 'Remove {0}').replace('{0}', row.label || row.name),
        );
        remove.type = 'button';
        remove.dataset.testid = 'text-remove-role';
        if (used.has(row.name)) {
          remove.disabled = true;
          remove.title = labels.inUse ?? 'A placeholder reads this role: remove those first.';
        }
        remove.addEventListener('click', () => {
          rows.splice(index, 1);
          render();
          changed();
        });
        line.append(remove);
      }
      list.append(line);
    });
    const parts: HTMLElement[] = [list];
    if (!readOnly && dataTypes.length > 0) {
      const add = element('button', 'ep-btn ep-btn-sm ep-btn-outline', labels.add ?? 'Add a role');
      add.type = 'button';
      add.dataset.testid = 'text-add-role';
      add.addEventListener('click', () => {
        const label = labels.newRole ?? 'Role';
        const name = placeholderId(dataTypes[0]?.name ?? label, new Set(rows.map((r) => r.name)));
        rows.push({
          name,
          label: dataTypes[0]?.name ?? label,
          type: dataTypes[0]?.reference ?? '',
        });
        render();
        changed();
        container
          .querySelector<HTMLInputElement>('.stdtext-role-row:last-child [data-role-label]')
          ?.focus();
      });
      parts.push(add);
    }
    container.replaceChildren(...parts);
  }
  render();
  return { getRoles, refresh: render };
}
