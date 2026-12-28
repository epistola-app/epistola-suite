// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { html, nothing } from 'lit';
import type { InheritedValue } from '../inheritance.js';

/** Says below a field that is not set what applies instead, and which theme sets it. */
export function renderInheritedHint(value: InheritedValue | undefined): unknown {
  if (!value) return nothing;
  return html`<span class="theme-inherited-hint"
    >Inherited from ${value.from}: ${value.text}</span
  >`;
}
