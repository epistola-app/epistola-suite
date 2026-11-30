// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// ── Times in the reader's time zone (ADR 0058) ──────────────────────────────
// The server writes every time in UTC with its label, through `ep:time` / `ep:time-title`:
//   <span data-local-time="2026-11-30T12:05:00.000Z">2026-11-30 12:05 UTC</span>
//   <span data-local-time-title="…Z" title="2026-11-30 12:05 UTC">node-1</span>
// This rewrites each one in the browser's time zone and the page's language, in the shape
// `data-local-time-format` names (the shapes of TimeFormat), and keeps the UTC time in the title.
// A value without a zone names no instant and is left alone. It also fills every
// `input[data-browser-tz]` with the browser's zone, so a form can read a typed-in time in it.
(function () {
  'use strict';

  const root = document.documentElement;
  // The page's language; plain English writes the day first, as the server does.
  const lang = !root.lang || root.lang === 'en' ? 'en-GB' : root.lang;
  // A zone the page asks for (a stored choice, later); otherwise the browser's own.
  const zone = root.dataset.localTimeZone || undefined;

  function parts(date, options) {
    const out = {};
    new Intl.DateTimeFormat('en-GB', Object.assign({ timeZone: zone, hourCycle: 'h23' }, options))
      .formatToParts(date)
      .forEach(function (part) {
        out[part.type] = part.value;
      });
    return out;
  }

  function monthName(date, width) {
    return new Intl.DateTimeFormat(lang, { timeZone: zone, month: width }).format(date);
  }

  function isoDate(date) {
    const p = parts(date, { year: 'numeric', month: '2-digit', day: '2-digit' });
    return p.year + '-' + p.month + '-' + p.day;
  }

  function clock(date, seconds, millis) {
    const p = parts(date, {
      hour: '2-digit',
      minute: '2-digit',
      second: seconds ? '2-digit' : undefined,
      fractionalSecondDigits: millis ? 3 : undefined,
    });
    let text = p.hour + ':' + p.minute;
    if (seconds) text += ':' + p.second;
    if (millis) text += '.' + p.fractionalSecond;
    return text;
  }

  function dayOfMonth(date) {
    return parts(date, { day: 'numeric' }).day;
  }

  function year(date) {
    return parts(date, { year: 'numeric' }).year;
  }

  const formats = {
    datetime: function (d) {
      return isoDate(d) + ' ' + clock(d, false, false);
    },
    'datetime-seconds': function (d) {
      return isoDate(d) + ' ' + clock(d, true, false);
    },
    date: isoDate,
    time: function (d) {
      return clock(d, true, false);
    },
    'time-millis': function (d) {
      return clock(d, true, true);
    },
    'day-month': function (d) {
      return dayOfMonth(d) + ' ' + monthName(d, 'short') + ' ' + year(d);
    },
    long: function (d) {
      return (
        dayOfMonth(d) + ' ' + monthName(d, 'long') + ' ' + year(d) + ', ' + clock(d, false, false)
      );
    },
    month: function (d) {
      return isoDate(d).slice(0, 7);
    },
    'month-name': function (d) {
      return monthName(d, 'long') + ' ' + year(d);
    },
  };

  function instant(value) {
    if (!value || !/(Z|[+-]\d{2}:?\d{2})$/.test(value)) return null;
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? null : date;
  }

  function format(element, date) {
    return (formats[element.dataset.localTimeFormat] || formats.datetime)(date);
  }

  function within(scope, selector) {
    const found = [];
    if (scope.matches && scope.matches(selector)) found.push(scope);
    if (scope.querySelectorAll) scope.querySelectorAll(selector).forEach((el) => found.push(el));
    return found;
  }

  function localize(scope) {
    within(scope, '[data-local-time]').forEach(function (element) {
      if (element.dataset.localTimeShown) return;
      const date = instant(element.dataset.localTime);
      if (!date) return;
      const utc = element.textContent.trim();
      element.textContent = format(element, date);
      if (!element.title) element.title = utc;
      element.dataset.localTimeShown = 'true';
    });
    within(scope, '[data-local-time-title]').forEach(function (element) {
      const date = instant(element.dataset.localTimeTitle);
      if (date) element.title = format(element, date);
    });
    within(scope, 'input[data-browser-tz]').forEach(function (input) {
      try {
        input.value = zone || Intl.DateTimeFormat().resolvedOptions().timeZone || '';
      } catch (e) {
        // Left blank: the server reads the time in UTC.
      }
    });
  }

  // Exposed for the browser tests, which check the shapes in a pinned zone.
  window.epistolaLocalTime = { format: (code, date) => (formats[code] || formats.datetime)(date) };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', () => localize(document));
  } else {
    localize(document);
  }
  // Every piece of HTML htmx swaps in, the first page included.
  document.addEventListener('htmx:load', (event) => localize(event.detail.elt));
})();
