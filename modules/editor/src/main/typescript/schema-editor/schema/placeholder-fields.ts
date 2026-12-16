// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * A field of a standard text's data type that a value placeholder may name (ADR 0059), as the page
 * gets it from the server (`TextFields.simpleFields`): a property holding one scalar value, outside
 * any list, by its path (names by dots), labelled by its `title`, else its name.
 */
export interface PlaceholderField {
  path: string;
  label: string;
  type?: string | null;
  format?: string | null;
  required?: boolean;
}
