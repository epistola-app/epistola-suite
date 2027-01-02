// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// Page behaviour for a data type's page (ADR 0010: no executable inline scripts in templates).
// Loaded once globally; mounting runs on htmx:load, so it covers hard loads, boosted navigation
// and swaps.
//
// Hooks (declared by templates/data-types/detail.html):
//   [data-type-schema-editor]   mounts the schema editor for the data type's schema and examples,
//                               with a data type's rules (contract ADR 0009): no example required,
//                               and a root of any type, such as a postcode that is a plain string.
(function () {
  'use strict';

  function csrfToken() {
    return typeof window.getCsrfToken === 'function' ? window.getCsrfToken() : '';
  }

  function parseJsonScript(id, fallback) {
    const el = document.getElementById(id);
    if (!el) return fallback;
    try {
      return JSON.parse(el.textContent);
    } catch {
      return fallback;
    }
  }

  async function mountDataTypeEditor(container) {
    if (container.dataset.editorMounted === 'true') return;
    const { tenantId, catalogId, dataTypeKey } = container.dataset;
    const readonly = container.dataset.readonly === 'true';
    if (!tenantId || !catalogId || !dataTypeKey) return;
    container.dataset.editorMounted = 'true';

    const { mountSchemaEditor, ANY_ROOT } = await window.importEditorModule(
      container.dataset.editorModuleUrl,
    );
    const saveUrl = `/tenants/${tenantId}/catalogs/${catalogId}/data-types/${dataTypeKey}/schema`;
    // The data type's revision as last read or saved here: every save names it, so a save over
    // someone else's is refused (412) instead of replacing their work.
    let revision = container.dataset.revision ? Number(container.dataset.revision) : null;
    const STALE = window.epistolaText(
      'data-type-stale',
      'Someone else saved this data type after you opened it. Reload the page to see their version.',
    );
    let current = {
      schema: parseJsonScript('data-type-schema', null),
      dataExamples: parseJsonScript('data-type-examples', []),
    };

    // The editor saves an object without fields as no schema; a data type keeps it as one.
    const EMPTY_OBJECT = { type: 'object', properties: {} };

    // A data type is saved whole: the schema and the examples together.
    async function save(changes) {
      const body = { ...current, ...changes, expectedRevision: revision };
      if (body.schema === null) body.schema = EMPTY_OBJECT;
      try {
        const response = await fetch(saveUrl, {
          method: 'PATCH',
          headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': csrfToken() },
          body: JSON.stringify(body),
        });
        if (response.status === 412) return { success: false, error: STALE };
        if (!response.ok) {
          const err = await response.json().catch(() => ({}));
          return { success: false, error: err.detail ?? err.message };
        }
        const result = await response.json();
        if (typeof result.revision === 'number') revision = result.revision;
        current = { schema: body.schema, dataExamples: result.dataExamples };
        return { success: true, dataExamples: result.dataExamples };
      } catch (e) {
        return { success: false, error: e.message };
      }
    }

    mountSchemaEditor({
      container: container,
      initialSchema: current.schema,
      initialExamples: current.dataExamples,
      // The data types its references resolve in: its own catalog's and those it declares.
      dataTypes: parseJsonScript('data-type-reach', null),
      dataTypeKey: dataTypeKey,
      readonly: readonly,
      rules: { examplesRequired: false, rootTypes: ANY_ROOT },
      subject: 'data type',
      saveControlsContainer: document.getElementById('data-type-save-controls'),
      validationAlertContainer: document.getElementById('data-type-validation-alert'),
      callbacks: readonly
        ? {}
        : {
            onSaveSchema: (schema, forceUpdate, dataExamples) =>
              save(dataExamples ? { schema, dataExamples } : { schema }),
            onSaveDataExamples: (dataExamples) => save({ dataExamples }),
            // Deleting a saved example saves the data type without it, keeping what else is saved.
            onDeleteDataExample: async (exampleId) => {
              const dataExamples = current.dataExamples.filter((e) => e.id !== exampleId);
              const result = await save({ dataExamples });
              return { success: result.success };
            },
          },
    });
  }

  document.addEventListener('htmx:load', function (event) {
    const root = event.detail.elt;
    if (!root) return;
    if (root.matches && root.matches('[data-type-schema-editor]')) void mountDataTypeEditor(root);
    if (root.querySelectorAll) {
      root
        .querySelectorAll('[data-type-schema-editor]')
        .forEach((el) => void mountDataTypeEditor(el));
    }
  });
})();
