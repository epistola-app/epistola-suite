// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

/**
 * Audit page behavior (CSP-safe: no inline scripts — ADR 0010).
 *
 * Included from templates/audit/list.html as <script src=…>. HTMX re-executes
 * the tag every time the fragment is swapped in (boosted navigation), so the
 * __epAuditInit guard keeps listener installation idempotent; per-swap work
 * runs via htmx:load, which fires for the initial page and for every
 * swapped-in element.
 *
 * Hooks:
 * - #audit-tz                → filled with the browser timezone, sent so the
 *   server interprets the From/To wall-clock values in it
 * Times are written through `ep:time` and shown in the browser's zone by local-time.js.
 */
(function () {
  if (window.__epAuditInit) return;
  window.__epAuditInit = true;

  function fillTimezone() {
    var tz = document.getElementById('audit-tz');
    if (tz && !tz.value) {
      try {
        tz.value = Intl.DateTimeFormat().resolvedOptions().timeZone || '';
      } catch (e) {
        /* leave blank → server falls back to UTC */
      }
    }
  }

  function init() {
    fillTimezone();
  }

  document.addEventListener('htmx:load', init);
  init();
})();
