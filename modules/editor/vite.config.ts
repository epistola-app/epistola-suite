// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import { defineConfig } from 'vitest/config';
import path, { resolve } from 'path';

// https://vite.dev/config/
export default defineConfig(({ mode }) => ({
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src/main/typescript'),
      '@design': path.resolve(__dirname, '../design-system'),
    },
  },
  // Replace process.env.NODE_ENV for browser bundles (some dependencies reference it).
  // Excluded during tests — it causes Vitest v4 to set import.meta.env.PROD = true,
  // which disables deepFreeze and breaks the immutability test.
  define:
    mode !== 'test'
      ? {
          'process.env.NODE_ENV': JSON.stringify('production'),
        }
      : {},
  optimizeDeps: {
    include: ['jsonata'],
  },
  server: {
    port: 5174,
    cors: true,
    origin: 'http://localhost:5174',
  },
  build: {
    minify: true,
    lib: {
      entry: {
        'template-editor': resolve(__dirname, 'src/main/typescript/lib.ts'),
        'theme-editor': resolve(__dirname, 'src/main/typescript/theme-editor-lib.ts'),
        'schema-editor': resolve(__dirname, 'src/main/typescript/schema-editor-lib.ts'),
        'data-form': resolve(__dirname, 'src/main/typescript/data-form-lib.ts'),
        'text-editor': resolve(__dirname, 'src/main/typescript/text-editor-lib.ts'),
        // Rich text with fields, for the pages that load it by link: a standard text's and the form.
        'rich-text-fields': resolve(
          __dirname,
          'src/main/typescript/prosemirror/rich-text-fields.css',
        ),
        'ai-plugin': resolve(__dirname, 'src/main/typescript/ai-plugin-lib.ts'),
        'walkthrough-plugin': resolve(__dirname, 'src/main/typescript/walkthrough-plugin-lib.ts'),
        'catalog-organise': resolve(__dirname, 'src/main/typescript/catalog-organise-lib.ts'),
      },
      formats: ['es'],
    },
    rollupOptions: {
      output: {
        assetFileNames: '[name].[ext]',
      },
    },
    cssCodeSplit: true,
  },
  test: {
    globals: true,
    environment: 'node',
    include: ['src/main/typescript/**/*.test.ts'],
  },
}));
