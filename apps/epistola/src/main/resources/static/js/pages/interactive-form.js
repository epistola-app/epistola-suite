// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// The interactive generation form page (contract ADR 0011). Mounts the form the server described
// (a FormDefinition; today generated from the data contract) with the data so far, keeps the
// hidden `data` field of the submit form in step, says how many required fields are left, and
// renders a preview: by itself on wide screens when the page opens and whenever the person pauses,
// and on request. It marks what is still missing; a wrong value has to be corrected first. The server validates every submission and preview; nothing here
// is trusted.

const page = document.querySelector('[data-interactive-form]');
if (page) {
  const { mountDataForm } = await import(page.dataset.editorModuleUrl);
  const requestId = page.dataset.requestId;
  const maxBytes = Number(page.dataset.maxBytes);
  /** The words the page says, written by the server in the person's language. */
  const text = {
    done: page.dataset.textDone,
    one: page.dataset.textOne,
    many: page.dataset.textMany,
    rendering: page.dataset.textRendering,
    correctMarked: page.dataset.textCorrectMarked,
    incomplete: page.dataset.textIncomplete,
    wrong: page.dataset.textWrong,
    missing: page.dataset.textMissing,
    failed: page.dataset.textFailed,
    unrenderable: page.dataset.textUnrenderable,
    tooMany: page.dataset.textTooMany,
    tooLarge: page.dataset.textTooLarge,
    gone: page.dataset.textGone,
  };
  const definition = JSON.parse(document.getElementById('form-definition').textContent);
  const problems = JSON.parse(document.getElementById('form-problems').textContent);
  const guard = document.getElementById('form-guard').value;
  const dataField = page.querySelector('[data-form-data]');
  const progress = page.querySelector('[data-form-progress]');
  const pane = page.querySelector('[data-form-preview-pane]');
  let frame = page.querySelector('[data-form-preview-frame]');
  const message = page.querySelector('[data-form-preview-message]');
  const wide = window.matchMedia('(min-width: 1024px)');

  /** How long the person pauses before the preview renders by itself. */
  const AUTO_PREVIEW_MS = 1500;
  let previewUrl = null;
  let previewed = null;
  let timer = null;
  let rendering = false;
  let again = false;
  /**
   * Why the data as it is now cannot be submitted, as its preview found: `wrong` when it has values
   * the contract refuses, `missing` when it lacks something, also what the fields cannot tell (a rule
   * across fields), `unrenderable` when no document can be made from it, `tooLarge` when there is more
   * of it than the form takes back. Null once it changes, and when
   * a preview could not be had: then the server decides on submit.
   */
  let refused = null;

  const showProgress = () => {
    const left = form.missing().length;
    progress.toggleAttribute('data-done', left === 0 && !refused);
    // What is left to fill in says more than a preview of data that is not whole yet.
    if (refused && (left === 0 || refused === 'wrong' || refused === 'tooLarge'))
      progress.textContent = text[refused];
    else if (left === 0) progress.textContent = text.done;
    else progress.textContent = left === 1 ? text.one : text.many.replace('{0}', String(left));
  };

  const current = () => JSON.stringify(form.data());

  /** Holds the data back when there is more of it than the form takes; the server says the same (413). */
  const refuseTooLarge = () => {
    refused = 'tooLarge';
    frame.hidden = true;
    message.textContent = text.tooLarge;
    showProgress();
  };

  /** Renders the data as it is now; asked for while one renders, the next follows it. */
  const preview = async () => {
    clearTimeout(timer);
    if (rendering) {
      again = true;
      return;
    }
    rendering = true;
    try {
      await renderPreview();
    } catch {
      previewFailed();
    } finally {
      rendering = false;
    }
    if (again) {
      again = false;
      if (current() !== previewed) preview();
    }
  };

  /** No answer about the data: nothing is held against it, and what was typed stays. */
  const previewFailed = () => {
    previewed = null;
    message.textContent = text.failed;
  };

  /** Each preview in a frame of its own: a second address in one frame would be a step for Back. */
  const showPdf = (base64) => {
    const bytes = Uint8Array.from(atob(base64), (c) => c.charCodeAt(0));
    const url = URL.createObjectURL(new Blob([bytes], { type: 'application/pdf' }));
    const next = frame.cloneNode();
    next.src = url;
    next.hidden = false;
    frame.replaceWith(next);
    frame = next;
    if (previewUrl) URL.revokeObjectURL(previewUrl);
    previewUrl = url;
  };

  const renderPreview = async () => {
    const body = current();
    previewed = body;
    message.textContent = text.rendering;
    const response = await fetch(`/forms/${requestId}/preview`, {
      method: 'POST',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', 'X-Form-Guard': guard },
      body,
    });
    if (response.status === 404) {
      message.textContent = text.gone;
      return;
    }
    if (response.status === 429) {
      previewed = null;
      message.textContent = text.tooMany;
      const seconds = Number(response.headers.get('Retry-After')) || 10;
      clearTimeout(timer);
      timer = setTimeout(preview, seconds * 1000);
      return;
    }
    if (response.status === 413 && current() === body) {
      refuseTooLarge();
      return;
    }
    if (response.status !== 200 && response.status !== 422) {
      previewFailed();
      return;
    }
    const answer = await response.json();
    if (current() !== body) {
      // About data that has changed since. Wide screens preview again once the person pauses.
      if (!wide.matches) again = true;
      return;
    }
    form.showProblems(answer.problems);
    if (answer.outcome === 'rendered') {
      refused = answer.incomplete ? 'missing' : null;
      showPdf(answer.pdf);
      message.textContent = answer.incomplete ? text.incomplete : '';
    } else {
      refused = answer.outcome;
      frame.hidden = true;
      message.textContent = refused === 'wrong' ? text.correctMarked : text.unrenderable;
    }
    showProgress();
  };

  const form = mountDataForm({
    container: page.querySelector('[data-form-fields]'),
    definition,
    data: JSON.parse(dataField.value || '{}'),
    problems,
    submitted: page.dataset.submitted === 'true',
    // The standard texts a rich-text field offers, filled in from the data, from this form's own route;
    // anything but an answer offers no choice.
    textOptions: async (field, data) => {
      const response = await fetch(`/forms/${requestId}/text-options`, {
        method: 'POST',
        credentials: 'same-origin',
        headers: { 'Content-Type': 'application/json', 'X-Form-Guard': guard },
        body: JSON.stringify({ field, data }),
      });
      return response.ok ? response.json() : null;
    },
    textLabels: {
      chooseText: page.dataset.textChooseText,
      loadingTexts: page.dataset.textLoadingTexts,
      missing: page.dataset.textPlaceholderMissing,
    },
    onChange: (data) => {
      dataField.value = JSON.stringify(data);
      refused = null;
      showProgress();
      if (wide.matches) {
        clearTimeout(timer);
        timer = setTimeout(() => {
          if (current() !== previewed) preview();
        }, AUTO_PREVIEW_MS);
      }
    },
  });
  showProgress();

  // Wide screens: a first preview straight away.
  if (wide.matches) preview();

  const refreshButton = page.querySelector('[data-form-preview-refresh]');
  const previewButton = page.querySelector('[data-form-preview]');
  refreshButton.addEventListener('click', preview);
  previewButton.addEventListener('click', () => {
    pane.toggleAttribute('data-open', true);
    preview();
    pane.scrollIntoView({ behavior: 'smooth', block: 'start' });
  });

  // What the preview would not render is not submitted either, and required fields left are marked
  // here, rather than a round trip to say so. The server refuses missing and wrong data by itself.
  page.querySelector('[data-form-submit]').addEventListener('submit', (event) => {
    // Far too much is not even read by the web server, and what was typed would be gone.
    if (new Blob([current()]).size > maxBytes) refuseTooLarge();
    if (refused || form.missing().length > 0) {
      event.preventDefault();
      form.revealProblems();
    }
  });

  // The page comes with these disabled: until here nothing would hold back or answer a click.
  refreshButton.disabled = false;
  previewButton.disabled = false;
  page.querySelector('[data-form-submit-button]').disabled = false;
}
