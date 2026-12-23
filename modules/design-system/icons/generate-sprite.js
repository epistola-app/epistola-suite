#!/usr/bin/env node
// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Generate an SVG sprite sheet from lucide-static icon files.
 *
 * Each icon becomes a <symbol> element with id="icon-{name}".
 * Usage in HTML: <svg class="ep-icon"><use href="/design-system/icons.svg#icon-file-text"/></svg>
 *
 * Run: pnpm --filter @epistola/design-system generate:icons
 */

import { readFileSync, writeFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';

const __dirname = dirname(fileURLToPath(import.meta.url));
const ROOT = join(__dirname, '..');

// Use createRequire to resolve from the design-system package context
// This works correctly with pnpm's virtual store structure
const require = createRequire(join(ROOT, 'package.json'));
const lucideDir = join(dirname(require.resolve('lucide-static/package.json')), 'icons');

// The icons shipped in the sprite. Must be a superset of every icon name
// referenced from a Thymeleaf template — `IconUsageTest` fails the build if a
// template uses a name that is not generated here. Kept sorted for easy diffing.
const ICONS = [
  'activity',
  'alert-circle',
  'alert-triangle',
  'arrow-left',
  'ban',
  'book-open',
  'braces',
  'building-2',
  'check',
  'check-circle',
  'chevron-down',
  'chevron-right',
  'chevron-up',
  'circle-arrow-up',
  'circle-help',
  'clock',
  'columns-2',
  'copy',
  'database',
  'download',
  'external-link',
  'eye',
  'file-text',
  'gauge',
  'git-branch',
  'globe',
  'history',
  'house',
  'image',
  'info',
  'key',
  'layers',
  'layout-template',
  'link',
  'list',
  'log-in',
  'log-out',
  'mail',
  'menu',
  'message-square',
  'monitor',
  'palette',
  'pencil',
  'pencil-off',
  'play',
  'plus',
  'puzzle',
  'radio',
  'redo-2',
  'refresh-cw',
  'rotate-ccw',
  'save',
  'scan',
  'search',
  'settings',
  'shield',
  'shield-alert',
  'shield-check',
  'shield-question',
  'star',
  'tag',
  'trash-2',
  'type',
  'undo-2',
  'upload',
  'upload-cloud',
  'user',
  'x',
  'zap',
];

function extractSvgContent(filePath) {
  const raw = readFileSync(filePath, 'utf-8');
  const viewBoxMatch = raw.match(/viewBox="([^"]+)"/);
  const viewBox = viewBoxMatch ? viewBoxMatch[1] : '0 0 24 24';

  // Extract everything between <svg...> and </svg>
  const innerMatch = raw.match(/<svg[^>]*>([\s\S]*?)<\/svg>/);
  const inner = innerMatch ? innerMatch[1].trim() : '';

  return { viewBox, inner };
}

function generateSprite() {
  const symbols = [];

  for (const name of ICONS) {
    const filePath = join(lucideDir, `${name}.svg`);
    try {
      const { viewBox, inner } = extractSvgContent(filePath);
      symbols.push(
        `  <symbol id="icon-${name}" viewBox="${viewBox}" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">\n    ${inner}\n  </symbol>`,
      );
    } catch {
      // Fail loudly instead of silently shipping a sprite missing this symbol.
      // A missing file here means the name is misspelled or does not exist in
      // this lucide-static version — both produce a blank icon at runtime.
      throw new Error(
        `Icon "${name}" not found in lucide-static (${filePath}). ` +
          'Check the spelling against https://lucide.dev/icons and fix the ICONS list.',
      );
    }
  }

  // Assembled at runtime so license scanners don't read these literals as
  // this file's own SPDX declaration.
  const spdxTag = (name, value) => `  SPDX-${name}: ${value}`;
  const header = [
    '<!--',
    spdxTag('FileCopyrightText', 'Epistola Nederland B.V.'),
    '',
    spdxTag('License-Identifier', 'AGPL-3.0-only'),
    '-->',
    '',
    '',
  ].join('\n');
  const sprite = `${header}<svg xmlns="http://www.w3.org/2000/svg" style="display:none">\n${symbols.join('\n')}\n</svg>\n`;

  const outPath = join(ROOT, 'icons.svg');
  writeFileSync(outPath, sprite, 'utf-8');
  console.log(`Generated ${outPath} with ${symbols.length} icons`);
}

generateSprite();
