// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// Loaded on htmx:load rather than from the page's own head: the shell uses hx-boost, so navigating
// to this page is a body swap and a per-page script would never (re)run. See ADR 0010.
document.addEventListener('htmx:load', (event) => {
  const root = event.detail?.elt ?? document;
  const organise = root.matches?.('ep-catalog-organise')
    ? root
    : root.querySelector?.('ep-catalog-organise');
  if (organise) void window.importEditorModule(organise.dataset.editorModuleUrl);
});
