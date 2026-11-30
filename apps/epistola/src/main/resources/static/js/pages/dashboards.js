// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// Dashboard page behaviors (ADR 0010: no executable inline scripts in templates).
//
// Covers: consumers/dashboard.html. Times, and the logs and audit filters' time zone, are
// local-time.js's (ADR 0058).
//
// Listeners are installed once on `document`; per-content initialization runs on
// `htmx:load` (htmx fires it for the initial page AND for every swapped-in
// element) and is idempotent, so the periodic `hx-trigger="every …"` refreshes
// and boosted navigation can re-deliver the markup safely. The polling itself is
// htmx-owned and stops automatically when the dashboard element leaves the DOM —
// this file creates no timers.

(function () {
  'use strict';

  // querySelectorAll, but also matching the root element itself (outerHTML swaps
  // can deliver the hooked element as the htmx:load root).
  function queryAll(root, selector) {
    if (!root.querySelectorAll) return [];
    const matches = Array.prototype.slice.call(root.querySelectorAll(selector));
    if (root.matches && root.matches(selector)) matches.unshift(root);
    return matches;
  }

  // ── Consumers dashboard: persist <details> open state across refreshes ────
  // Usage: <details data-consumer-id="…">
  // Open/closed state is stored per consumer in localStorage so the 10s
  // hx-trigger refresh (outerHTML swap) restores what the user expanded.
  const CONSUMER_OPEN_PREFIX = 'consumer-open:';

  function consumerOpenKey(id) {
    return CONSUMER_OPEN_PREFIX + id;
  }

  function initConsumerCards(root) {
    queryAll(root, 'details[data-consumer-id]').forEach(function (details) {
      try {
        if (localStorage.getItem(consumerOpenKey(details.dataset.consumerId)) === '1') {
          details.open = true;
        }
      } catch (e) {
        /* localStorage may be blocked; ignore */
      }
    });
  }

  // `toggle` does not bubble → listen in the capture phase.
  document.addEventListener(
    'toggle',
    function (event) {
      const details = event.target;
      if (!details.matches || !details.matches('details[data-consumer-id]')) return;
      const key = consumerOpenKey(details.dataset.consumerId);
      try {
        if (details.open) localStorage.setItem(key, '1');
        else localStorage.removeItem(key);
      } catch (e) {
        /* ignore */
      }
    },
    true,
  );

  // Usage: <button data-consumer-set-open="true">Expand all</button>
  //        <button data-consumer-set-open="false">Collapse all</button>
  // Setting `open` fires `toggle`, so the persistence listener above records it.
  document.addEventListener('click', function (event) {
    if (!event.target.closest) return;
    const button = event.target.closest('[data-consumer-set-open]');
    if (!button) return;
    const open = button.getAttribute('data-consumer-set-open') === 'true';
    const scope = button.closest('#consumer-results') || document;
    scope.querySelectorAll('details[data-consumer-id]').forEach(function (details) {
      details.open = open;
    });
  });

  // ── Per-content initialization ─────────────────────────────────────────────
  document.addEventListener('htmx:load', function (event) {
    const root = event.detail.elt;
    initConsumerCards(root);
  });
})();
