// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { nothing } from 'lit';
import { Directive, directive, PartType, type ChildPart, type PartInfo } from 'lit/directive.js';

/**
 * Selects the option with the given value once the select's options are in
 * place. It goes after the options: parts commit in tree order, so a `.value`
 * binding on the select itself would run before its options exist. It runs on
 * every render, so the select shows the stored value again after the author
 * has used it.
 */
class SelectValueDirective extends Directive {
  constructor(partInfo: PartInfo) {
    super(partInfo);
    if (partInfo.type !== PartType.CHILD) {
      throw new Error('selectValue() belongs inside a <select>, after its options');
    }
  }

  render(_value: string): typeof nothing {
    return nothing;
  }

  override update(part: ChildPart, [value]: [string]): typeof nothing {
    if (part.parentNode instanceof HTMLSelectElement) part.parentNode.value = value;
    return nothing;
  }
}

export const selectValue = directive(SelectValueDirective);
