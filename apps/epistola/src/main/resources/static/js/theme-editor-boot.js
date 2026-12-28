// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// Theme-editor bootstrap (ADR 0010: no executable inline scripts).
// Reads the page's #theme-editor-config JSON island and mounts the theme
// editor into #theme-editor-container. htmx:load-driven with an idempotency
// guard so it survives hx-boost body swaps (module top-level code only
// evaluates once per URL).

async function mount(container) {
  if (container.dataset.editorMounted) return;
  const island = document.getElementById('theme-editor-config');
  if (!island) return;
  container.dataset.editorMounted = 'true';
  const config = JSON.parse(island.textContent);

  const { mountThemeEditor, isReleasedVersionProblem, offerNextDraft } = await import(
    config.editorModuleUrl
  );

  const tenantId = config.tenantId;
  const catalogId = config.catalogId;
  // `letters`, or `letters@2.0.0` for a draft (several drafts per catalog): the theme's own
  // requests carry it, so the editor saves into the draft the page was opened in.
  const catalogSegment = config.catalogSegment || catalogId;
  // A catalog segment may name its namespace, `acme/letters` (ADR 0034): its parts are encoded apart.
  const catalogPath = (segment) => String(segment).split('/').map(encodeURIComponent).join('/');
  const themeId = config.themeId;
  const themeData = config.theme;
  // The theme's revision as last read or saved; each save names it (see editor-boot.js).
  let themeRevision = themeData?.revision ?? null;

  const editable = config.editable;

  mountThemeEditor({
    container: container,
    theme: themeData,
    readonly: !editable,
    baseOptions: config.baseOptions,
    // Null means that a base cannot be read, which only a theme with bases can have.
    resolved: themeData.inheritsFrom?.length ? config.resolved : undefined,
    presets: { catalog: config.catalogPresets, usage: config.presetUsage },
    // Makes a preset the catalog's, for all its themes and templates; gives the catalog's list again.
    declarePreset: config.mayDeclarePresets
      ? async (preset) => {
          const response = await fetch(
            '/tenants/' + tenantId + '/catalogs/' + catalogPath(catalogSegment) + '/presets',
            {
              method: 'POST',
              headers: {
                'Content-Type': 'application/json',
                Accept: 'application/json',
                'X-XSRF-TOKEN': window.getCsrfToken(),
              },
              body: JSON.stringify(preset),
            },
          );
          const result = await response.json().catch(() => null);
          if (!response.ok) {
            throw new Error(result?.error || result?.detail || 'The preset could not be added.');
          }
          return result;
        }
      : undefined,
    fontOptions: {
      listFonts: async () => {
        const resp = await fetch(
          '/tenants/' + tenantId + '/fonts/search?catalog=' + encodeURIComponent(catalogSegment),
          {
            headers: { Accept: 'application/json', 'X-XSRF-TOKEN': window.getCsrfToken() },
          },
        );
        if (!resp.ok) throw new Error('Failed to list fonts');
        return await resp.json();
      },
      // A font of a catalog this one does not declare declares it first, once the author confirms
      // (catalog-dependencies.js); only where the theme can be changed.
      declareCatalog:
        editable && window.epistolaDeclareDependency
          ? (catalog, catalogKey) =>
              window.epistolaDeclareDependency(
                '/tenants/' +
                  tenantId +
                  '/catalogs/' +
                  catalogPath(catalogSegment) +
                  '/dependencies/declare',
                catalog,
                catalogKey,
              )
          : undefined,
    },
    onSave: async function save(payload, overwrite = false) {
      const response = await fetch(
        '/tenants/' + tenantId + '/catalogs/' + catalogPath(catalogSegment) + '/themes/' + themeId,
        {
          method: 'PATCH',
          headers: {
            'Content-Type': 'application/json',
            'X-XSRF-TOKEN': window.getCsrfToken(),
          },
          body: JSON.stringify({ ...payload, expectedRevision: overwrite ? null : themeRevision }),
        },
      );

      if (response.status === 412) {
        const overwriteTheirs = window.confirm(
          'Someone else saved this theme after you opened it.\n\n' +
            'OK: replace their version with yours.\n' +
            'Cancel: reload to see their version (your changes here are lost).',
        );
        if (overwriteTheirs) return save(payload, true);
        window.location.reload();
        return;
      }

      if (!response.ok) {
        const text = await response.text().catch(() => response.statusText);
        // The catalog version was released while the theme was open here (ADR 0036): it cannot
        // change any more, and work goes on in the catalog's next draft.
        let problem = null;
        try {
          problem = JSON.parse(text);
        } catch (_) {
          problem = null;
        }
        if (
          isReleasedVersionProblem(response.status, problem?.type) &&
          offerNextDraft(problem?.detail || text)
        ) {
          return;
        }
        throw new Error('Failed to save theme: ' + (problem?.detail || problem?.error || text));
      }

      // Update page title if name changed
      const result = await response.json();
      if (typeof result.revision === 'number') themeRevision = result.revision;
      if (result.name) {
        document.title = result.name + ' - Epistola';
        const titleEl = document.getElementById('page-title-text');
        if (titleEl) titleEl.textContent = result.name;
      }

      // This save is a raw fetch(), so it bypasses htmx.js entirely — the
      // HX-Trigger mechanism other resource-changed notifications ride on
      // never fires for it. Tell the embedding bridge directly instead
      // (docs/embedding.md). No-op when the bridge isn't loaded (embedding
      // disabled, i.e. every non-demo deployment).
      window.epistolaEmbedBridge?.notifyResourceChanged(
        { resourceType: 'theme', tenantId: tenantId, catalogKey: catalogId, key: themeId },
        'update',
      );

      return result.inheritsFrom?.length ? result.resolved : undefined;
    },
  });
}

function scan(root) {
  if (!root) return;
  if (root.id === 'theme-editor-container') mount(root);
  else if (root.querySelector) {
    const container = root.querySelector('#theme-editor-container');
    if (container) mount(container);
  }
}

document.addEventListener('htmx:load', (event) => scan(event.detail.elt));
scan(document.body);
