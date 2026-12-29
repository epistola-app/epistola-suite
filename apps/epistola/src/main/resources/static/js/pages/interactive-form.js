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
  const { mountDataForm } = await import('/editor/data-form.js');
  const requestId = page.dataset.requestId;
  /** The words the page says, written by the server in the person's language. */
  const text = {
    done: page.dataset.textDone,
    one: page.dataset.textOne,
    many: page.dataset.textMany,
    rendering: page.dataset.textRendering,
    correctMarked: page.dataset.textCorrectMarked,
    incomplete: page.dataset.textIncomplete,
    wrong: page.dataset.textWrong,
    unrenderable: page.dataset.textUnrenderable,
    tooMany: page.dataset.textTooMany,
    gone: page.dataset.textGone,
  };
  const definition = JSON.parse(document.getElementById('form-definition').textContent);
  const problems = JSON.parse(document.getElementById('form-problems').textContent);
  const guard = document.getElementById('form-guard').value;
  const dataField = page.querySelector('[data-form-data]');
  const progress = page.querySelector('[data-form-progress]');
  const pane = page.querySelector('[data-form-preview-pane]');
  const frame = page.querySelector('[data-form-preview-frame]');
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
   * the contract refuses, `unrenderable` when no document could be made from it. Null once it changes.
   */
  let refused = null;

  const showProgress = () => {
    const left = form.missing().length;
    progress.toggleAttribute('data-done', left === 0 && !refused);
    progress.textContent = refused
      ? text[refused]
      : left === 0
        ? text.done
        : left === 1
          ? text.one
          : text.many.replace('{0}', String(left));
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
      message.textContent = text.gone;
    } finally {
      rendering = false;
    }
    if (again) {
      again = false;
      if (JSON.stringify(form.data()) !== previewed) preview();
    }
  };

  const renderPreview = async () => {
    const body = JSON.stringify(form.data());
    previewed = body;
    // An answer about data that has changed since says nothing about what would be submitted.
    const refuse = (reason) => {
      refused = JSON.stringify(form.data()) === body ? reason : null;
      showProgress();
    };
    message.textContent = text.rendering;
    const response = await fetch(`/forms/${requestId}/preview`, {
      method: 'POST',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', 'X-Form-Guard': guard },
      body,
    });
    if (response.ok) {
      refuse(null);
      if (previewUrl) URL.revokeObjectURL(previewUrl);
      previewUrl = URL.createObjectURL(await response.blob());
      frame.src = previewUrl;
      frame.hidden = false;
      message.textContent =
        response.headers.get('X-Form-Incomplete') === 'true' ? text.incomplete : '';
    } else if (response.status === 422) {
      const answer = await response.json();
      form.showProblems(answer.problems);
      refuse('wrong');
      frame.hidden = true;
      message.textContent = text.correctMarked;
    } else if (response.status === 429) {
      message.textContent = text.tooMany;
    } else if (response.status === 404) {
      message.textContent = text.gone;
    } else {
      refuse('unrenderable');
      frame.hidden = true;
      message.textContent = text.unrenderable;
    }
  };

  const form = mountDataForm({
    container: page.querySelector('[data-form-fields]'),
    definition,
    data: JSON.parse(dataField.value || '{}'),
    problems,
    submitted: page.dataset.submitted === 'true',
    onChange: (data) => {
      dataField.value = JSON.stringify(data);
      refused = null;
      showProgress();
      clearTimeout(timer);
      if (wide.matches) {
        timer = setTimeout(() => {
          if (JSON.stringify(form.data()) !== previewed) preview();
        }, AUTO_PREVIEW_MS);
      }
    },
  });
  showProgress();

  // Wide screens: a first preview straight away.
  if (wide.matches) preview();

  page.querySelector('[data-form-preview-refresh]').addEventListener('click', preview);
  page.querySelector('[data-form-preview]').addEventListener('click', () => {
    pane.toggleAttribute('data-open', true);
    preview();
    pane.scrollIntoView({ behavior: 'smooth', block: 'start' });
  });

  // What the preview would not render is not submitted either, and required fields left are marked
  // here, rather than a round trip to say so. The server refuses missing and wrong data by itself.
  page.querySelector('[data-form-submit]').addEventListener('submit', (event) => {
    if (refused || form.missing().length > 0) {
      event.preventDefault();
      form.revealProblems();
    }
  });
}
