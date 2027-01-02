// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// The interactive generation form in a frame on another application's page (docs/interactive-generation.md,
// "Inside another application's page"). Tells that page that the form is open, or how it ended. The server
// writes what to say, and the origins it may be said to, only into a page it was asked for in a frame.

const island = document.getElementById('form-embed');
if (island && window.parent !== window) {
  const { origins, message } = JSON.parse(island.textContent);
  // Never "*": a message goes to an origin the form's application allows. Browsers that say which
  // origin is around the frame get one message; the others, and a page that hides its origin, drop
  // those for another origin themselves.
  const around = window.location.ancestorOrigins?.[0];
  for (const origin of origins.includes(around) ? [around] : origins) {
    window.parent.postMessage(message, origin);
  }
}
