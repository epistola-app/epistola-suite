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

  // The page's language, for month names alone: each shape puts its parts in order itself, so it
  // reads as the server's (British English would write "Sept" where the server writes "Sep").
  const pageLanguage = document.documentElement.lang || 'en';

  // Digits in the browser's own time zone.
  function parts(date, options) {
    const out = {};
    new Intl.DateTimeFormat('en-GB', Object.assign({ hourCycle: 'h23' }, options))
      .formatToParts(date)
      .forEach(function (part) {
        out[part.type] = part.value;
      });
    return out;
  }

  function monthName(date, width, lang) {
    return new Intl.DateTimeFormat(lang, { month: width }).format(date);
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
    'day-month': function (d, lang) {
      return dayOfMonth(d) + ' ' + monthName(d, 'short', lang) + ' ' + year(d);
    },
    long: function (d, lang) {
      return (
        dayOfMonth(d) +
        ' ' +
        monthName(d, 'long', lang) +
        ' ' +
        year(d) +
        ', ' +
        clock(d, false, false)
      );
    },
    month: function (d) {
      return isoDate(d).slice(0, 7);
    },
    'month-name': function (d, lang) {
      return monthName(d, 'long', lang) + ' ' + year(d);
    },
  };

  function instant(value) {
    if (!value || !/(Z|[+-]\d{2}:?\d{2})$/.test(value)) return null;
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? null : date;
  }

  function format(code, date, lang) {
    return (formats[code] || formats.datetime)(date, lang);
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
      element.textContent = format(element.dataset.localTimeFormat, date, pageLanguage);
      // The UTC time goes in the title, unless an element around it has the full time there
      // (ep:time-title around a clock time), which an own title would hide.
      const titled =
        element.parentElement && element.parentElement.closest('[data-local-time-title]');
      if (!element.title && !titled) element.title = utc;
      element.dataset.localTimeShown = 'true';
    });
    within(scope, '[data-local-time-title]').forEach(function (element) {
      const date = instant(element.dataset.localTimeTitle);
      if (date) element.title = format(element.dataset.localTimeFormat, date, pageLanguage);
    });
    within(scope, 'input[data-browser-tz]').forEach(function (input) {
      try {
        input.value = Intl.DateTimeFormat().resolvedOptions().timeZone || '';
      } catch (e) {
        // Left blank: the server reads the time in UTC.
      }
    });
  }

  // Exposed for the browser tests, which hold each shape against the server's in a pinned zone.
  window.epistolaLocalTime = {
    format: (code, date, lang) => format(code, date, lang || pageLanguage),
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', () => localize(document));
  } else {
    localize(document);
  }
  // Every piece of HTML htmx swaps in, the first page included.
  document.addEventListener('htmx:load', (event) => localize(event.detail.elt));
})();
