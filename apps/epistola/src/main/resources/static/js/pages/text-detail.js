// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// Page behaviour for a standard text's page (ADR 0010: no executable inline scripts in templates).
// Loaded once globally; mounting runs on htmx:load, so it covers hard loads, boosted navigation
// and swaps.
//
// Hooks (declared by templates/texts/detail.html):
//   [data-text-editor]     the form holding the text; its [data-text-content] gets the editor, a
//                          tab per language, its [data-text-panel] the selected placeholder's
//                          settings, and submitting saves it all together.
//   [data-text-roles]      the text's roles (ADR 0059): changing them changes what a value may
//                          read, and the fields of each role's data type (#text-fields).
(function () {
  'use strict';

  function csrfToken() {
    return typeof window.getCsrfToken === 'function' ? window.getCsrfToken() : '';
  }

  function parseJsonScript(id, fallback) {
    const el = document.getElementById(id);
    if (!el) return fallback;
    try {
      return JSON.parse(el.textContent) ?? fallback;
    } catch {
      return fallback;
    }
  }

  async function mountTextEditor(form) {
    if (form.dataset.editorMounted === 'true') return;
    form.dataset.editorMounted = 'true';
    const readOnly = form.dataset.readonly === 'true';
    const editorEl = form.querySelector('[data-text-content]');
    const rolesEl = form.querySelector('[data-text-roles]');
    const status = form.querySelector('#text-save-status');
    const fieldsByType = parseJsonScript('text-fields', {});
    let roles = parseJsonScript('text-roles', {});
    let revision = form.dataset.revision ? Number(form.dataset.revision) : null;

    const data = form.dataset;
    const saveButton = form.querySelector('[data-testid="text-save"]');
    // Counts the changes, so a save answered after a later change does not say all is saved.
    let changes = 0;
    const markUnsaved = () => {
      if (readOnly || !status) return;
      changes += 1;
      status.textContent = data.unsaved;
      status.className = 'form-hint';
      if (saveButton) saveButton.disabled = false;
    };

    // The closed settings still say what the text reads, and its tags.
    const summary = form.querySelector('[data-settings-summary]');
    const tagsInput = form.querySelector('#text-tags');
    const renderSummary = () => {
      if (!summary) return;
      const parts = [];
      const roleLabels = Object.values(roles).map((role) => role.label);
      parts.push(
        roleLabels.length
          ? data.summaryRoles.replace('{0}', roleLabels.join(', '))
          : data.summaryNoRoles,
      );
      const tags = (tagsInput ? tagsInput.value : '')
        .split(',')
        .map((tag) => tag.trim())
        .filter(Boolean);
      if (tags.length) parts.push(data.summaryTags.replace('{0}', tags.join(', ')));
      summary.replaceChildren(
        ...parts.map((part) => {
          const span = document.createElement('span');
          span.textContent = part;
          return span;
        }),
      );
    };
    renderSummary();

    const { mountTextEditor, mountRoleList } = await window.importEditorModule(
      data.editorModuleUrl,
    );
    let roleList = null;
    const editor = mountTextEditor({
      container: editorEl,
      panel: form.querySelector('[data-text-panel]'),
      alternatives: parseJsonScript('text-alternatives', []),
      placeholders: parseJsonScript('text-placeholders', []),
      roles,
      fieldsOf: (ref) => fieldsByType[ref] || [],
      languages: parseJsonScript('text-languages', []),
      locale: data.locale,
      readOnly,
      onChange: () => {
        markUnsaved();
        // A role a placeholder now reads, or no longer reads, can or cannot be removed.
        roleList?.refresh();
      },
      onConfigureData: () => {
        form.querySelector('#text-settings').open = true;
        rolesEl?.querySelector('input, button')?.focus();
      },
      labels: {
        languages: data.languages,
        addLanguage: data.addLanguage,
        otherLanguage: data.otherLanguage,
        newLanguage: data.newLanguage,
        add: data.add,
        removeLanguage: data.removeLanguage,
        removeConfirm: data.removeConfirm,
        languageInvalid: data.languageInvalid,
        fieldsHint: data.fieldsHint,
        noFields: data.noFields,
        blank: data.blank,
        blankHint: data.blankHint,
        blankLabel: data.blankLabel,
        insertBlank: data.insertBlank,
        expression: data.expression,
        expressionHint: data.expressionHint,
        expressionLabel: data.expressionLabel,
        expressionText: data.expressionText,
        expressionOptional: data.expressionOptional,
        selected: data.selected,
        formatHint: data.formatHint,
        asReturned: data.formatAsReturned,
        date: data.formatDate,
        dateTime: data.formatDateTime,
        number: data.formatNumber,
        boolean: data.formatBoolean,
        uppercase: data.formatUppercase,
        lowercase: data.formatLowercase,
        capitalized: data.formatCapitalized,
        insertPlaceholder: data.insertPlaceholder,
        dataValue: data.dataValue,
        dataValueFrom: data.dataValueFrom,
        searchFields: data.searchFields,
        noMatches: data.noMatches,
        configureData: data.configureData,
        advanced: data.advanced,
        languageOptions: data.languageOptions,
        label: data.placeholderLabel,
        format: data.format,
        close: data.close,
        role: data.roleReadFrom,
      },
    });
    if (rolesEl) {
      roleList = mountRoleList({
        container: rolesEl,
        roles,
        dataTypes: parseJsonScript('text-data-types', []),
        readOnly,
        inUse: () => editor.rolesInUse(),
        labels: {
          label: data.labelRole,
          name: data.labelRoleName,
          type: data.labelRoleType,
          add: data.roleAdd,
          remove: data.roleRemove,
          inUse: data.roleInUse,
          empty: data.rolesEmpty,
        },
        onChange: (next) => {
          roles = next;
          editor.setRoles(next);
          renderSummary();
          markUnsaved();
        },
      });
    }
    if (readOnly) return;
    form.addEventListener('input', renderSummary);
    form.addEventListener('change', renderSummary);
    form.addEventListener('input', markUnsaved);
    form.addEventListener('change', markUnsaved);

    form.addEventListener('submit', async (event) => {
      event.preventDefault();
      if (!form.checkValidity()) {
        form.querySelector('#text-settings').open = true;
        form.reportValidity();
        return;
      }
      const body = {
        name: form.elements.name.value,
        description: form.elements.description.value,
        tags: form.elements.tags.value.split(','),
        roles,
        placeholders: editor.getPlaceholders(),
        alternatives: editor.getAlternatives(),
        expectedRevision: revision,
      };
      status.textContent = '';
      status.className = '';
      const sent = changes;
      if (saveButton) saveButton.disabled = true;
      try {
        const response = await fetch(form.dataset.saveUrl, {
          method: 'PATCH',
          headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': csrfToken() },
          body: JSON.stringify(body),
        });
        if (response.status === 412) throw new Error(form.dataset.stale);
        if (!response.ok) {
          const problem = await response.json().catch(() => ({}));
          throw new Error(
            problem.detail ||
              problem.message ||
              window.epistolaText('request-failed', 'Request failed'),
          );
        }
        const result = await response.json();
        if (typeof result.revision === 'number') revision = result.revision;
        if (changes !== sent) {
          // Changed while saving: what was sent is stored, what came after is not yet.
          status.textContent = data.unsaved;
          if (saveButton) saveButton.disabled = false;
        } else {
          status.textContent = form.dataset.saved;
        }
        status.className = 'form-hint';
      } catch (e) {
        status.textContent = e.message;
        status.className = 'form-error';
        if (saveButton) saveButton.disabled = false;
      }
    });
  }

  // Popovers escape the table's scrolling region and dismiss on outside click or Escape.
  document.addEventListener('click', (event) => {
    const trigger = event.target.closest?.('[data-text-menu]');
    const menu = trigger && document.getElementById(trigger.getAttribute('popovertarget'));
    if (!menu) return;
    const rect = trigger.getBoundingClientRect();
    const width = Math.min(288, window.innerWidth - 24);
    menu.style.width = `${width}px`;
    menu.style.left = `${Math.max(12, Math.min(rect.right - width, window.innerWidth - width - 12))}px`;
    const above = rect.bottom + 180 > window.innerHeight;
    menu.style.top = above ? 'auto' : `${rect.bottom + 6}px`;
    menu.style.bottom = above ? `${window.innerHeight - rect.top + 6}px` : 'auto';
  });

  document.addEventListener('htmx:load', function (event) {
    const root = event.detail.elt;
    if (!root) return;
    if (root.matches && root.matches('[data-text-editor]')) void mountTextEditor(root);
    if (root.querySelectorAll)
      root.querySelectorAll('[data-text-editor]').forEach((el) => void mountTextEditor(el));
  });
})();
