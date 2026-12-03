# Rendering Upgrades

This document describes the procedures for upgrading rendering-related dependencies
and modifying rendering behavior in Epistola Suite.

## Overview

Epistola uses a three-layer defense for deterministic PDF rendering:

1. **Versioned Rendering Defaults** — All rendering constants (font sizes, margins, spacing, borders)
   are centralized in `RenderingDefaults`. Each catalog release records which defaults version was
   in effect when it was cut (`catalog_versions.rendering_defaults_version` on the release's row, and its `ReleaseInfo.metadata`). A release keeps
   rendering with its original defaults forever; one cut before that column existed renders with
   the current defaults.

2. **Releases hold their own content** — Generation renders catalog releases only. A release holds
   its theme, stencils, fonts and images as they were when it was cut, so later edits to the working
   copy never change what an existing release renders (see
   [catalog versioning](catalog-versioning.md)).

3. **Visual Regression Tests** — Canonical templates are rendered with `RenderingDefaults.V1` and
   compared against stored text baselines. Any change in text content or layout positioning is
   detected automatically.

## Upgrading iText Core

iText Core is the PDF generation library. Version upgrades can change layout algorithms,
font metrics, or internal rendering behavior — even patch releases.

### Procedure

1. **Update the version** in `gradle/libs.versions.toml`:

   ```toml
   itext = "X.Y.Z"
   ```

2. **Nothing else names the version.** The engine string in every PDF's metadata
   (`epistola-gen-<n>+itext-<version>`) reads it from the iText jar on the classpath
   (`ITextCoreProductData`), and `RenderingDefaultsTest` checks it against the jar's own Maven
   metadata.

3. **Run the regression tests** — they will likely fail:

   ```bash
   ./gradlew :modules:generation:test --tests "*.PdfRenderingRegressionTest"
   ```

4. **Review the diffs** — compare `.actual.txt` files against `.baseline.txt` files.
   Look for unexpected content changes, missing text, or reordered elements.

5. **If changes are acceptable**, regenerate baselines:

   ```bash
   ./gradlew :modules:generation:test -DupdateBaselines=true
   ```

6. **Run the full test suite** to verify nothing else broke:

   ```bash
   ./gradlew test
   ```

7. **Commit** with a clear message explaining the iText version change and any
   rendering differences observed.

### What the Regression Tests Catch

- Text content changes (missing or duplicated text)
- Layout order changes (text appearing in different spatial order)
- Heading/paragraph spacing changes (extracted text captures line breaks)
- Table cell content ordering changes

### What the Regression Tests Do NOT Catch

- Sub-point font metric shifts (e.g., slightly different kerning)
- Color or opacity changes
- Border rendering differences
- Image positioning changes

For pixel-level visual comparison, a future enhancement could convert PDF pages to
images and compare pixels. The current text extraction approach prioritizes speed and
stability over pixel-perfect detection.

## Changing Rendering Defaults

When you need to change a rendering constant (e.g., increase default heading size,
change table border width):

### Procedure

1. **Never modify an existing version** — `V1` values are frozen forever.

2. **Create a new version** in `RenderingDefaults.kt`:

   ```kotlin
   val V2 = RenderingDefaults(
       version = 2,
       // ... copy from V1 and modify as needed
   )
   ```

3. **Register it**:

   ```kotlin
   private val REGISTRY: Map<Int, RenderingDefaults> = mapOf(
       1 to V1,
       2 to V2,
   )
   ```

4. **Update CURRENT**:

   ```kotlin
   val CURRENT = V2
   ```

5. **Run all tests** — existing baselines test against `V1` so they should still pass.
   Add new baselines for `V2` if needed.

6. **After deployment**, newly cut catalog releases use `V2`. Existing releases continue to use
   `V1` (or whatever version they were cut with); previews of the working copy use `CURRENT`.

### Version history

Each version changes only what its flag names; everything else is copied from the one before.

| Version | Change                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| ------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| V1      | The 4pt spacing grid.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| V2      | List item spacing applies between sibling items only (`listItemSpacingBetweenOnly`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| V3      | Column cells lose iText's implicit padding (`columnCellPadding = 0`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| V4      | Page headers and footers are placed by section (`sectionPageBands`, #1020).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| V5      | A block's font is picked once from its merged style cascade, so bold or italic keeps the inherited family (`mergedFontSelection`, #1030). An unset stencil parameter is absent from `params` (`omitUnsetParameters`, #1031). `letterSpacing`, a page `backgroundColor` and `hideOnFirstPage` on a page header take effect (`applyLetterSpacing`, `pageBackground`, `headerHideOnFirstPage`, #1027).                                                                                                                                                                                                                                                                                            |
| V6      | The `padding`, `margin` and `border` shorthands in inline styles and theme presets expand to their per-side keys (`expandStyleShorthands`); before V6 only per-side keys took effect. `lineHeight` is a CSS multiplier of the font size (`cssLineHeight`), a header's or footer's last line survives a `lineHeight` below 1 (`bandOverflowRoom`), and `keepWithNext` keeps a block with the first block after it rather than a whole loop (`keepWithNextFirstBlock`).                                                                                                                                                                                                                          |
| V7      | Block spacing comes from the theme (`themeBlockSpacing`): a theme's `defaultBlockStyles` margins (contract `2.0.0-alpha.3`) apply to every flow block (text, rich-text variable, container, columns, table, datatable, QR code, image). Without them a flow block keeps 6pt below it in points, so a larger spacing unit no longer magnifies it (`1.5sp` was 24pt at a 16pt unit); text keeps none, the separator its own `1.5sp`. A release cut with V6 or earlier renders as it did.                                                                                                                                                                                                         |
| V8      | A container's vertical margins collapse with its first and last child's, as CSS margins do (`collapseBlockMargins`): where the two meet, the larger counts, not both, so a theme's block baseline is added once where blocks nest (two cards with one paragraph each sit as far apart as two loose paragraphs). Padding or a border on that side of the container, or a height or minimum height (bottom), keeps them apart; table cells and columns never collapse; siblings keep their own margins. Without a theme baseline nothing changes. A release cut with V7 or earlier renders as it did.                                                                                            |
| V9      | List markers line up (`alignedListMarkers`, #1509). In left-aligned or justified text every list's text starts 44pt in, its 20pt margin plus a 24pt marker column (`listMarkerColumn`), the marker right-aligned before it, so a numbered, a roman and a bulleted list start their text at the same place; before, each started it after its own widest marker. A marker wider than the column widens it for that list alone. In centred or right-aligned text the marker sits in the line and moves with the text, and the list drops its left margin; before, the marker stayed at the left margin. The editor shows lists the same way. A release cut with V8 or earlier renders as it did. |

## Engine Version Tracking

Every generated PDF embeds an `EngineVersion` metadata field in the PDF info dictionary:

```
epistola-gen-8+itext-9.8.0
```

This allows tracing which rendering engine produced a given PDF. The format is:

```
epistola-gen-<rendering-defaults-version>+itext-<itext-version>
```

You can inspect this with any PDF metadata viewer, or programmatically with iText:

```kotlin
val reader = PdfReader(inputStream)
val document = PdfDocument(reader)
val engineVersion = document.documentInfo.getMoreInfo("EngineVersion")
```

## Architecture Reference

| Component                    | Location                                                        | Purpose                              |
| ---------------------------- | --------------------------------------------------------------- | ------------------------------------ |
| `RenderingDefaults`          | `modules/generation/.../pdf/RenderingDefaults.kt`               | Versioned rendering constants        |
| `ReleaseRenderSource`        | `modules/epistola-core/.../generation/release/`                 | Render inputs read from a release    |
| `PdfContentExtractor`        | `modules/generation/src/test/.../PdfContentExtractor.kt`        | Text extraction for regression tests |
| `PdfRenderingRegressionTest` | `modules/generation/src/test/.../PdfRenderingRegressionTest.kt` | Canonical template baselines         |
| Baselines                    | `modules/generation/src/test/resources/baselines/`              | Stored expected output               |
