// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

// Template-editor bootstrap (ADR 0010: no executable inline scripts).
// Reads the page's #editor-config JSON island and mounts the editor into
// #editor-container. Runs for the initial page load AND for hx-boost body
// swaps (module top-level code only evaluates once per URL, so mounting is
// driven by htmx:load with an idempotency guard).

async function mount(container) {
  if (container.dataset.editorMounted) return;
  const island = document.getElementById('editor-config');
  if (!island) return;
  container.dataset.editorMounted = 'true';
  const config = JSON.parse(island.textContent);

  const editorModule = await import(config.editorModuleUrl);
  const {
    formatPreviewErrorResponse,
    isReleasedVersionProblem,
    loadEditorPlugins,
    mountEditor,
    offerNextDraft,
  } = editorModule;

  const tenantId = config.tenantId;
  const catalogId = config.catalogId;
  // The same catalog as catalog lists name it, `acme/letters` (ADR 0034).
  const catalogAddress = config.catalogAddress || catalogId;
  const templateId = config.templateId;
  const variantId = config.variantId;
  const features = config.features ?? {};
  // The template's catalog as the route names it: `letters`, or `letters@2.0.0` for a draft of it
  // (several drafts per catalog). Every request about the template's own catalog carries it, so
  // the editor reads and writes the draft it was opened in; other catalogs are addressed plainly.
  // `catalogId` stays the bare key, which is what template documents store.
  const catalogSegment = config.catalogSegment || catalogId;
  // A catalog segment may name its namespace, `acme/letters` (ADR 0034): its parts are encoded apart.
  const catalogPath = (segment) => String(segment).split('/').map(encodeURIComponent).join('/');
  const segmentOf = (catalog) =>
    catalog === catalogId || catalog === catalogAddress ? catalogSegment : catalog;
  // Using a resource of a catalog this one does not declare declares it first, once the author
  // confirms (catalog-dependencies.js). Offered only where the template can be changed; the server
  // lists such resources only where declaring can land.
  const declareUrl =
    '/tenants/' + tenantId + '/catalogs/' + catalogPath(catalogSegment) + '/dependencies/declare';
  const declareCatalog =
    config.canSave !== false && window.epistolaDeclareDependency
      ? (catalog, name, what) => window.epistolaDeclareDependency(declareUrl, catalog, name, what)
      : undefined;
  // The variant's revision as last read or saved. Each save names it, so a save over someone else's
  // is refused (`resource-modified`) instead of silently replacing their work.
  let variantRevision = config.variantRevision ?? null;

  // The bar's status ("1 change not published", Publish) is loaded once with the page; after a
  // save it may have changed, so ask again. Trailing and coalesced, since autosave runs often
  // and working the status out builds the catalog.
  let statusRefresh = null;
  const refreshBarStatus = () => {
    clearTimeout(statusRefresh);
    statusRefresh = setTimeout(() => window.htmx?.trigger(document.body, 'ws-status-refresh'), 600);
  };

  const plugins = await loadEditorPlugins(config.plugins, {
    features,
    bundledModule: editorModule,
    csrfToken: () => window.getCsrfToken(),
  });

  mountEditor({
    container: container,
    template: config.templateModel,
    // Shown, not changed: nothing to add, nothing editable (the bar says why).
    readOnly: config.canSave === false,
    // Where data fields come from: the field picker links here when the contract has none.
    dataContractHref:
      '/tenants/' +
      tenantId +
      '/catalogs/' +
      catalogPath(catalogSegment) +
      '/templates/' +
      encodeURIComponent(templateId) +
      '/data-contract',
    // The catalog's available presets (ADR 0007) travel with the theme the inspector reads.
    theme:
      config.availablePresets && config.availablePresets.length > 0
        ? { ...config.theme, availablePresets: config.availablePresets }
        : (config.theme ?? undefined),
    dataExamples: config.dataExamples,
    dataModel: config.dataModel,
    plugins: plugins,
    features: features,
    locale: config.locale,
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
      declareCatalog:
        declareCatalog && ((catalog, catalogKey) => declareCatalog(catalog, catalogKey)),
    },
    imageOptions: {
      defaultCatalogKey: catalogId,
      pickerCatalog: catalogAddress,
      // An image is named by the alias its catalog has in this template's catalog (its key, ADR
      // 0034): asked of this catalog's address, which resolves the alias, so a key two catalogs
      // share still names the one this catalog uses.
      contentUrlPattern:
        '/tenants/' +
        tenantId +
        '/catalogs/' +
        catalogPath(catalogSegment) +
        '/images/{imageKey}/content?alias={catalogId}',
      listCatalogs: async () => {
        const params = new URLSearchParams({ for: catalogSegment });
        const resp = await fetch('/tenants/' + tenantId + '/images/catalogs?' + params.toString(), {
          headers: { Accept: 'application/json', 'X-XSRF-TOKEN': window.getCsrfToken() },
        });
        if (!resp.ok) throw new Error('Failed to list catalogs');
        return await resp.json();
      },
      listAssets: async (catalog) => {
        const params = new URLSearchParams({ catalog: segmentOf(catalog), for: catalogSegment });
        const resp = await fetch('/tenants/' + tenantId + '/images/search?' + params.toString(), {
          headers: { Accept: 'application/json', 'X-XSRF-TOKEN': window.getCsrfToken() },
        });
        if (!resp.ok) throw new Error('Failed to list assets');
        return await resp.json();
      },
      // An image is uploaded into a catalog, like every resource: the one the picker shows.
      uploadAsset: async (file, catalog) => {
        const formData = new FormData();
        formData.append('file', file);
        const url =
          '/tenants/' + tenantId + '/catalogs/' + catalogPath(segmentOf(catalog)) + '/images';
        const resp = await fetch(url, {
          method: 'POST',
          headers: { Accept: 'application/json', 'X-XSRF-TOKEN': window.getCsrfToken() },
          body: formData,
        });
        if (!resp.ok) {
          const err = await resp.json().catch(() => ({}));
          throw new Error(err.detail || err.error || 'Failed to upload asset');
        }
        return await resp.json();
      },
      declareCatalog:
        declareCatalog && ((catalog) => declareCatalog(catalog, String(catalog).split('/').pop())),
    },
    // A stencil has one working copy and no versions (contract ADRs 0002/0006): templates use it by
    // reference. The editor reads the working copy to inline it, saves it when the author edits the
    // stencil in place, and marks it ready.
    stencilOptions: (() => {
      const jsonHeaders = () => ({
        Accept: 'application/json',
        'X-XSRF-TOKEN': window.getCsrfToken(),
      });
      const stencilUrl = (ref) =>
        '/tenants/' +
        tenantId +
        '/catalogs/' +
        catalogPath(segmentOf(ref.catalogKey)) +
        '/stencils/' +
        encodeURIComponent(ref.stencilKey);
      // Each stencil's revision as last read or saved here, by its URL. A save names the revision the
      // editor based its change on, and this one only when the editor does not know that.
      const stencilRevisions = new Map();
      const errorMessage = async (resp, fallback) => {
        const err = await resp.json().catch(() => ({}));
        return err.detail || err.message || err.error || fallback;
      };
      return {
        catalogKey: catalogId,
        searchStencils: async (query) => {
          const params = new URLSearchParams();
          if (query) params.set('q', query);
          // Asked from this catalog's version: what it can use, and apart what it could declare.
          params.set('in', catalogSegment);
          const resp = await fetch('/tenants/' + tenantId + '/stencils/search?' + params, {
            headers: jsonHeaders(),
          });
          if (!resp.ok) throw new Error('Failed to search stencils');
          const data = await resp.json();
          return (data.items ?? []).map((item) => ({
            stencilKey: item.id,
            catalogKey: item.catalogKey,
            name: item.name,
            description: item.description ?? undefined,
            tags: item.tags ?? [],
            catalog: item.catalog ?? undefined,
            declared: item.declared !== false,
          }));
        },
        declareCatalog:
          declareCatalog && ((catalog, catalogKey) => declareCatalog(catalog, catalogKey)),
        getStencil: async (ref) => {
          const resp = await fetch(stencilUrl(ref) + '/content', { headers: jsonHeaders() });
          if (resp.status === 404) return null;
          if (!resp.ok) throw new Error(await errorMessage(resp, 'Failed to load the stencil'));
          const data = await resp.json();
          if (typeof data.revision === 'number')
            stencilRevisions.set(stencilUrl(ref), data.revision);
          return {
            ref: { stencilKey: data.stencilId, catalogKey: data.catalogKey },
            name: data.name ?? data.stencilId,
            editable: data.editable === true,
            content: data.content,
            parameterSchema: data.parameterSchema ?? undefined,
            parameters: data.parameters ?? undefined,
            dataTypes: data.dataTypes ?? null,
            readsTemplateData: data.readsTemplateData === true,
            revision: typeof data.revision === 'number' ? data.revision : undefined,
          };
        },
        // A stencil is created in a catalog, like every resource: the template's own.
        createStencil: async (stencilKey, name) => {
          const url =
            '/tenants/' + tenantId + '/catalogs/' + catalogPath(catalogSegment) + '/stencils';
          const resp = await fetch(url, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json', ...jsonHeaders() },
            body: JSON.stringify({ id: stencilKey, name, catalogKey: catalogSegment }),
          });
          if (!resp.ok) {
            throw new Error(await errorMessage(resp, 'Stencil key already exists or is invalid'));
          }
          const data = await resp.json();
          return {
            stencilKey: data.stencilId,
            catalogKey: data.catalogKey,
            revision: typeof data.revision === 'number' ? data.revision : undefined,
          };
        },
        saveStencil: async function saveStencil(ref, update, overwrite = false) {
          const url = stencilUrl(ref);
          const body =
            update.parameterSchema === null
              ? { content: update.content, clearParameterSchema: true }
              : { content: update.content, parameterSchema: update.parameterSchema };
          body.expectedRevision = overwrite
            ? null
            : (update.expectedRevision ?? stencilRevisions.get(url) ?? null);
          const resp = await fetch(url + '/content', {
            method: 'PUT',
            headers: { 'Content-Type': 'application/json', ...jsonHeaders() },
            body: JSON.stringify(body),
          });
          if (resp.status === 412) {
            const overwriteTheirs = window.confirm(
              'Someone else saved this stencil after you opened it.\n\n' +
                'OK: replace their version with yours.\n' +
                'Cancel: keep theirs; open the stencil again to see it.',
            );
            if (overwriteTheirs) return saveStencil(ref, update, true);
            throw new Error(
              'Not saved: someone else saved this stencil. Open it again to see their version.',
            );
          }
          if (!resp.ok) {
            const problem = await resp.json().catch(() => ({}));
            const message =
              problem.detail || problem.message || problem.error || 'Failed to save the stencil';
            // The catalog version was released while the stencil was open here (ADR 0036).
            if (isReleasedVersionProblem(resp.status, problem.type) && offerNextDraft(message))
              return;
            throw new Error(message);
          }
          const saved = await resp.json().catch(() => null);
          refreshBarStatus();
          if (typeof saved?.revision !== 'number') return;
          stencilRevisions.set(url, saved.revision);
          return saved.revision;
        },
        markStencilReady: async (ref) => {
          const resp = await fetch(stencilUrl(ref) + '/ready', {
            method: 'POST',
            headers: jsonHeaders(),
          });
          if (!resp.ok) {
            throw new Error(await errorMessage(resp, 'Failed to mark the stencil ready'));
          }
        },
      };
    })(),
    // An editor on a catalog that cannot be changed here, or for a viewer who may not change
    // templates, saves nothing (`canSave` false): it shows how the template is built, and the bar
    // says nothing is saved. Without onSave the editor keeps no save state at all.
    onSave:
      config.canSave === false
        ? undefined
        : async function save(template, overwrite = false) {
            const response = await fetch(
              '/tenants/' +
                tenantId +
                '/catalogs/' +
                catalogPath(catalogSegment) +
                '/templates/' +
                templateId +
                '/variants/' +
                variantId +
                '/content',
              {
                method: 'PUT',
                headers: {
                  'Content-Type': 'application/json',
                  Accept: 'application/problem+json',
                  'X-XSRF-TOKEN': window.getCsrfToken(),
                },
                body: JSON.stringify({
                  templateModel: template,
                  expectedRevision: overwrite ? null : variantRevision,
                }),
              },
            );

            if (response.status === 412) {
              // Someone else saved this variant since it was opened here. Ask rather than guess: keeping
              // their version means reloading (and losing what was changed here); keeping this one
              // overwrites theirs.
              const overwriteTheirs = window.confirm(
                'Someone else saved this variant after you opened it.\n\n' +
                  'OK: replace their version with yours.\n' +
                  'Cancel: reload to see their version (your changes here are lost).',
              );
              if (overwriteTheirs) return save(template, true);
              window.location.reload();
              return;
            }

            if (!response.ok) {
              let message = response.statusText || 'Failed to save';
              let type = null;
              let field = null;
              const text = await response.text().catch(() => '');
              if (text) {
                try {
                  const body = JSON.parse(text);
                  // `detail` = problem+json (unexpected errors); `message` =
                  // the validation envelope; `error` = legacy UI envelope.
                  message = body.detail || body.message || body.error || message;
                  type = body.type || null;
                  field = (body.errors && body.errors[0] && body.errors[0].field) || null;
                } catch (_) {
                  message = text;
                }
              }
              // This version was released while it was open here (ADR 0036): it cannot change any more,
              // and work goes on in the catalog's next draft, which the same page without a version opens.
              if (isReleasedVersionProblem(response.status, type) && offerNextDraft(message))
                return;
              // Carry the structured problem `type`/`field` on the Error so
              // the editor can render it inline without parsing the message.
              const err = new Error(message);
              err.type = type;
              err.field = field;
              throw err;
            }
            const saved = await response.json().catch(() => null);
            if (saved && typeof saved.revision === 'number') variantRevision = saved.revision;
            refreshBarStatus();
          },
    onFetchPreview: async (doc, data, signal) => {
      const response = await fetch(
        '/tenants/' +
          tenantId +
          '/catalogs/' +
          catalogPath(catalogSegment) +
          '/templates/' +
          templateId +
          '/variants/' +
          variantId +
          '/preview',
        {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            Accept: 'application/pdf',
            'X-XSRF-TOKEN': window.getCsrfToken(),
          },
          body: JSON.stringify({
            // A read-only editor shows the saved model, so it previews that: sending its own model
            // would need permission to edit the template (PreviewVariant), which it may not have.
            templateModel: config.canSave === false ? null : doc,
            data: data?.data ?? data,
          }),
          signal: signal,
        },
      );

      if (!response.ok) {
        const text = await response.text().catch(() => '');
        throw new Error(formatPreviewErrorResponse(text, response.statusText || 'Preview failed'));
      }

      return await response.blob();
    },
  });
}

function scan(root) {
  if (!root) return;
  if (root.id === 'editor-container') mount(root);
  else if (root.querySelector) {
    const container = root.querySelector('#editor-container');
    if (container) mount(container);
  }
}

document.addEventListener('htmx:load', (event) => scan(event.detail.elt));
scan(document.body);
