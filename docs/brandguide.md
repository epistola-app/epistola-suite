# Epistola Visual Styleguide

A comprehensive visual design system for the Epistola application. This guide documents colors, typography, spacing, components, and UI patterns for consistent design across all features.

---

## Color Palette

### Primary - Terracotta

The primary action color used for interactive elements, selections, and focus
states. Part of the "Peach Paper" scheme shared with the marketing site — a warm
terracotta, exposed as the `--ep-terracotta-*` palette tokens.

| Name           | Hex       | Tailwind         | Usage                           |
| -------------- | --------- | ---------------- | ------------------------------- |
| Terracotta 50  | `#fdf4ef` | `terracotta-50`  | Active tab background           |
| Terracotta 100 | `#f9e3d8` | `terracotta-100` | Expression chip background      |
| Terracotta 200 | `#f2c9b7` | `terracotta-200` | Expression chip hover           |
| Terracotta 400 | `#d4825f` | `terracotta-400` | Focus borders                   |
| Terracotta 500 | `#c47155` | `terracotta-500` | Primary buttons, active toggles |
| Terracotta 600 | `#b6684e` | `terracotta-600` | Button hover, active tab text   |
| Terracotta 700 | `#9d5741` | `terracotta-700` | Selected block border           |
| Terracotta 900 | `#683a2d` | `terracotta-900` | Expression chip text            |

### Neutral - Warm paper

Warm taupe/brown neutrals (not cool gray) for text, borders, backgrounds, and
disabled states, exposed as the `--ep-stone-*` palette tokens.

| Name      | Hex       | Tailwind    | Usage                           |
| --------- | --------- | ----------- | ------------------------------- |
| White     | `#ffffff` | `white`     | Panel backgrounds               |
| Stone 50  | `#fdf8f4` | `stone-50`  | Section headers, disabled bg    |
| Stone 100 | `#f6ede6` | `stone-100` | Secondary button bg, input bg   |
| Stone 200 | `#e9dace` | `stone-200` | Borders, dividers               |
| Stone 300 | `#d8c2b2` | `stone-300` | Table borders, dashed borders   |
| Stone 400 | `#b89e8c` | `stone-400` | Placeholder text, disabled text |
| Stone 500 | `#8c7163` | `stone-500` | Faint text, icons               |
| Stone 600 | `#6e5347` | `stone-600` | Icon hover                      |
| Stone 700 | `#573f38` | `stone-700` | Secondary text, labels          |
| Stone 900 | `#34221f` | `stone-900` | Headers, dark text              |

### Additional Neutral Tokens

| Name      | Hex       | CSS Variable     | Usage                               |
| --------- | --------- | ---------------- | ----------------------------------- |
| Stone 950 | `#241513` | `--ep-stone-950` | Near-black text, darkest background |
| Black     | `#000000` | `--ep-black`     | Pure black (overlays, accents)      |

### Semantic Colors

#### Success - Green

| Name      | Hex       | CSS Variable     | Usage              |
| --------- | --------- | ---------------- | ------------------ |
| Green 50  | `#f0fdf4` | `--ep-green-50`  | Success alert bg   |
| Green 100 | `#dcfce7` | `--ep-green-100` | Success badge bg   |
| Green 500 | `#22c55e` | `--ep-green-500` | Status indicator   |
| Green 700 | `#15803d` | `--ep-green-700` | Success badge text |
| Green 800 | `#166534` | `--ep-green-800` | Success alert text |

#### Warning - Amber (replaces yellow)

| Name      | Hex       | CSS Variable     | Usage                                    |
| --------- | --------- | ---------------- | ---------------------------------------- |
| Amber 50  | `#fffbeb` | `--ep-amber-50`  | Warning alert bg, conditional block bg   |
| Amber 100 | `#fef3c7` | `--ep-amber-100` | Conditional drop zone, warning badge bg  |
| Amber 200 | `#fde68a` | `--ep-amber-200` | Conditional border, warning alert border |
| Amber 500 | `#f59e0b` | `--ep-amber-500` | Active conditional toggle                |
| Amber 600 | `#d97706` | `--ep-amber-600` | Conditional text, warning semantic       |
| Amber 800 | `#92400e` | `--ep-amber-800` | Warning badge text, warning alert text   |

> **Note:** Yellow tokens (`--ep-yellow-*`) are deprecated aliases that map to amber. Use amber directly.

#### Error - Red

| Name    | Hex       | CSS Variable   | Usage                               |
| ------- | --------- | -------------- | ----------------------------------- |
| Red 50  | `#fef2f2` | `--ep-red-50`  | Error block bg, error alert bg      |
| Red 100 | `#fee2e2` | `--ep-red-100` | Error badge bg                      |
| Red 200 | `#fecaca` | `--ep-red-200` | Error border, error alert border    |
| Red 400 | `#f87171` | `--ep-red-400` | Error input border                  |
| Red 500 | `#ef4444` | `--ep-red-500` | Delete button, error states         |
| Red 600 | `#dc2626` | `--ep-red-600` | Error text, destructive semantic    |
| Red 700 | `#b91c1c` | `--ep-red-700` | Error badge text, destructive hover |

#### Info - Blue

A cool accent reserved for the **info** alert only — kept out of brand chrome
(the brand accent is terracotta) so informational notices read as distinct from
the warm brand, the red error, and the amber warning.

| Name     | Hex       | CSS Variable    | Usage             |
| -------- | --------- | --------------- | ----------------- |
| Blue 100 | `#dbeafe` | `--ep-blue-100` | Info alert bg     |
| Blue 200 | `#bfdbfe` | `--ep-blue-200` | Info alert border |
| Blue 600 | `#2563eb` | `--ep-blue-600` | Info accent bar   |
| Blue 800 | `#1e40af` | `--ep-blue-800` | Info alert text   |

#### Loop - Purple

| Name       | Hex       | CSS Variable      | Usage          |
| ---------- | --------- | ----------------- | -------------- |
| Purple 50  | `#faf5ff` | `--ep-purple-50`  | Loop block bg  |
| Purple 100 | `#f3e8ff` | `--ep-purple-100` | Loop drop zone |
| Purple 200 | `#e9d5ff` | `--ep-purple-200` | Loop border    |
| Purple 500 | `#a855f7` | `--ep-purple-500` | Loop accent    |
| Purple 600 | `#9333ea` | `--ep-purple-600` | Loop text      |

### Semantic Aliases

Higher-level design tokens that reference the palette above. Use these in components for consistent theming.

| Alias                  | CSS Variable                  | Resolves To             | Purpose                                           |
| ---------------------- | ----------------------------- | ----------------------- | ------------------------------------------------- |
| Background             | `--ep-background`             | `stone-100 / white mix` | Warm "paper" page background (white cards detach) |
| Foreground             | `--ep-foreground`             | `stone-900`             | Primary text                                      |
| Card                   | `--ep-card`                   | `white`                 | Card/panel background                             |
| Card Foreground        | `--ep-card-foreground`        | `stone-900`             | Card text                                         |
| Muted                  | `--ep-muted`                  | `stone-100`             | Muted background (secondary button bg)            |
| Muted Foreground       | `--ep-muted-foreground`       | `stone-700`             | Muted text (labels, placeholders)                 |
| Accent                 | `--ep-accent`                 | `stone-100`             | Hover/accent background                           |
| Accent Foreground      | `--ep-accent-foreground`      | `stone-900`             | Accent text                                       |
| Primary                | `--ep-primary`                | `terracotta-600`        | Primary action color                              |
| Primary Foreground     | `--ep-primary-foreground`     | `white`                 | Text on primary                                   |
| Destructive            | `--ep-destructive`            | `red-600`               | Destructive action color                          |
| Destructive Foreground | `--ep-destructive-foreground` | `white`                 | Text on destructive                               |
| Success                | `--ep-success`                | `green-700`             | Success color                                     |
| Warning                | `--ep-warning`                | `amber-600`             | Warning color                                     |
| Border Color           | `--ep-border-color`           | `stone-300`             | Default border                                    |
| Input Border           | `--ep-input-border`           | `stone-400`             | Form input border                                 |
| Ring                   | `--ep-ring`                   | `terracotta-500`        | Focus ring color                                  |

---

## Typography

### Font Stack

Loaded via [Google Fonts](https://fonts.google.com/specimen/Inter) (weights 400, 500, 600, 700).

```css
font-family: "Inter", system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
/* CSS custom property: var(--ep-font-sans) */
```

### Scale

| Name | Size | Tailwind    | Usage                         |
| ---- | ---- | ----------- | ----------------------------- |
| XS   | 12px | `text-xs`   | Labels, hints, badges         |
| SM   | 14px | `text-sm`   | Body text, inputs, buttons    |
| Base | 16px | `text-base` | Default paragraph             |
| LG   | 18px | `text-lg`   | Modal titles, section headers |

### Weights

| Name     | Value | Tailwind        | Usage                    |
| -------- | ----- | --------------- | ------------------------ |
| Normal   | 400   | `font-normal`   | Body text                |
| Medium   | 500   | `font-medium`   | Section titles, labels   |
| Semibold | 600   | `font-semibold` | Important labels         |
| Bold     | 700   | `font-bold`     | Headers, strong emphasis |

### Headings (in rich text)

| Level | Size          | Weight | Margin      |
| ----- | ------------- | ------ | ----------- |
| H1    | 1.75em (28px) | 700    | 0 0 0.5em 0 |
| H2    | 1.4em (22px)  | 700    | 0 0 0.5em 0 |
| H3    | 1.15em (18px) | 600    | 0 0 0.5em 0 |

### Monospace

```css
font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
```

Used for: Expression chips, code snippets, variable names.

---

## Spacing

### Scale

| Name | Size | Tailwind       | Usage                          |
| ---- | ---- | -------------- | ------------------------------ |
| 1    | 4px  | `p-1`, `gap-1` | Tight spacing, icon buttons    |
| 2    | 8px  | `p-2`, `gap-2` | Standard spacing, form gaps    |
| 3    | 12px | `p-3`, `gap-3` | Section padding                |
| 4    | 16px | `p-4`, `gap-4` | Large spacing, preview padding |
| 6    | 24px | `p-6`          | Modal padding                  |

### Common Patterns

| Element        | Padding        | Margin        |
| -------------- | -------------- | ------------- |
| Small button   | `px-2 py-1`    | -             |
| Regular button | `px-3 py-1.5`  | -             |
| Panel header   | `px-3 py-2`    | -             |
| Form input     | `px-2 py-1`    | -             |
| Modal content  | `p-6`          | -             |
| Block content  | `p-2` to `p-3` | -             |
| Paragraphs     | -              | `0 0 0.5em 0` |

---

## Borders

### Width

| Value | Usage                              |
| ----- | ---------------------------------- |
| 1px   | Standard borders, inputs, dividers |
| 2px   | Selected block border              |

### Radius

| Name | Size           | CSS Variable       | Usage                                      |
| ---- | -------------- | ------------------ | ------------------------------------------ |
| SM   | 0.375rem (6px) | `--ep-radius-sm`   | Small buttons, checkboxes                  |
| MD   | 0.5rem (8px)   | `--ep-radius-md`   | Inputs, standard buttons, expression chips |
| LG   | 0.75rem (12px) | `--ep-radius-lg`   | Panels, cards, blocks, modals, alerts      |
| XL   | 1rem (16px)    | `--ep-radius-xl`   | Large containers                           |
| Full | 9999px         | `--ep-radius-full` | Badges, status indicators, slider thumb    |

### Styles

| Style  | Tailwind        | Usage                        |
| ------ | --------------- | ---------------------------- |
| Solid  | `border-solid`  | Default                      |
| Dashed | `border-dashed` | Empty containers, drop zones |

---

## Shadows

Five levels with refined multi-layer values for realistic depth.

| Name | CSS Variable     | Value                                                                | Usage                             |
| ---- | ---------------- | -------------------------------------------------------------------- | --------------------------------- |
| XS   | `--ep-shadow-xs` | `0 1px 2px 0 rgb(0 0 0 / 0.03)`                                      | Subtle surface lift               |
| SM   | `--ep-shadow-sm` | `0 1px 2px 0 rgb(0 0 0 / 0.05)`                                      | Cards, panels                     |
| MD   | `--ep-shadow-md` | `0 1px 3px 0 rgb(0 0 0 / 0.1), 0 1px 2px -1px rgb(0 0 0 / 0.1)`      | Elevated cards, preview container |
| LG   | `--ep-shadow-lg` | `0 4px 6px -1px rgb(0 0 0 / 0.1), 0 2px 4px -2px rgb(0 0 0 / 0.1)`   | Dropdowns, popovers               |
| XL   | `--ep-shadow-xl` | `0 10px 15px -3px rgb(0 0 0 / 0.1), 0 4px 6px -4px rgb(0 0 0 / 0.1)` | Modals, dialogs                   |

---

## Components

Components are implemented as CSS classes in `modules/design-system/components.css`. Apply via class names rather than composing utility classes.

### Choosing a shape for a value

One shape per kind of value, and never two shapes for sibling values on one screen. The shape carries
meaning, so picking it per field makes the screen read as accidental.

| Shape      | Use for                                                                                                                                                                                       |
| ---------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `<code>`   | A machine-typed literal the reader could copy into a URL, an API call or config: slugs, keys, IDs, namespaces, SPDX expressions. The monospace and `--ep-muted` fill mean "this is literal".  |
| `.badge`   | A bounded, enumerable value: a status, type, lifecycle stage, maturity, or a member of a user-authored set (keywords, discovery attributes, scopes, tags). Never a sentence, never free text. |
| plain text | Everything else: names, versions, dates, counts, descriptions.                                                                                                                                |

A value inside a link keeps its own shape _inside_ the link. Wrap the `<code>` in the `<a>`; do not
put the value class on the anchor and drop the shape.

Two label lists side by side get the **same** variant. Reach for a different one only when the
difference is real — `badge-info` versus `badge-default` distinguishes a catalog that can be changed
here from one that cannot, which is a genuine distinction; keywords versus discovery attributes is not.

### Buttons

All buttons use the base `.ep-btn` class combined with a variant class. Buttons include built-in focus ring, disabled state, and transition support.

| Class                 | Description                       | Usage                                      |
| --------------------- | --------------------------------- | ------------------------------------------ |
| `.ep-btn`             | Base button (required)            | All buttons                                |
| `.ep-btn-primary`     | Terracotta background, white text | Primary actions (save, create)             |
| `.ep-btn-secondary`   | Muted background                  | Secondary actions                          |
| `.ep-btn-outline`     | White background, neutral border  | Tertiary actions                           |
| `.ep-btn-ghost`       | Transparent, no border            | Toolbar actions, icon buttons              |
| `.ep-btn-destructive` | Red background, white text        | Delete, remove actions                     |
| `.ep-btn-warning`     | Amber background                  | Actions whose consequence must be accepted |
| `.ep-btn-sm`          | Smaller size variant              | Compact UI areas                           |
| `.ep-btn-lg`          | Larger size variant               | Prominent CTAs                             |
| `.ep-btn-icon`        | Square (equal width/height)       | Icon-only buttons                          |
| `.ep-btn-full`        | Full width of its container       | Stacked forms, narrow panels               |

```html
<button class="ep-btn ep-btn-primary">Save</button>
<button class="ep-btn ep-btn-outline ep-btn-sm">Cancel</button>
<button class="ep-btn ep-btn-ghost ep-btn-sm ep-btn-icon">
  <svg class="ep-icon">...</svg>
</button>
```

#### Matching weight to consequence

Pick the variant from what the action _does_, not from how much room it has.

- **One `.ep-btn-primary` per region**, for the action that region exists for.
- **`.ep-btn-outline`** for a secondary action that still changes state — the common case for
  "Change" next to a value.
- **`.ep-btn-ghost`** only for tertiary or navigational actions, and never as the sole way out of a
  problem. Ghost is transparent in its resting state — no fill, no border — so beside a badge or a
  status line it reads as a second label rather than something to press.
- **`.ep-btn-destructive`** / `.ep-btn-outline.ep-btn-destructive` for removal, `.ep-btn-warning`
  for an action whose consequence has to be accepted first.

An irreversible or recovery action outweighing a routine one is the test: if "Reauthorize" is
lighter than "Change", the weights are the wrong way round.

#### Selected state

A button standing for a persistent choice carries `aria-pressed="true|false"`, and the styling
follows from it:

```html
<button class="ep-btn ep-btn-outline ep-btn-sm" aria-pressed="true">Patch</button>
```

`.ep-btn[aria-pressed="true"]` supplies the pressed look for every variant. Do not invent a bespoke
`is-*` class on a button — `is-active` exists only on `.ep-sort` and stays there — and do not rely
on colour alone with no `aria-pressed`, which leaves the choice unannounced to a screen reader.

Buttons only look like a choice; they do not behave as one. Keep whatever they set in sync both
ways, so a value typed by hand clears the selection instead of leaving a button claiming a choice
that is no longer true.

### Form Inputs

Form controls use the `.ep-*` prefix. All include built-in focus ring (box-shadow approach) and disabled styling.

| Class          | Description                             |
| -------------- | --------------------------------------- |
| `.ep-input`    | Standard text input                     |
| `.ep-select`   | Native select dropdown                  |
| `.ep-textarea` | Multi-line text area                    |
| `.ep-label`    | Form label (block display, 500 weight)  |
| `.ep-checkbox` | Styled checkbox                         |
| `.ep-toggle`   | On/off switch (wraps a hidden checkbox) |

```html
<label class="ep-label">Name</label>
<input class="ep-input" type="text" placeholder="Enter name..." />

<select class="ep-select">
  <option>Option 1</option>
</select>

<textarea class="ep-textarea" placeholder="Description..."></textarea>

<!-- Monospace input (for code/expressions) -->
<input class="ep-input mono" type="text" />

<!-- On/off switch -->
<label class="ep-toggle">
  <input type="checkbox" />
  <span class="ep-toggle-slider"></span>
</label>
```

### Panels

#### Sidebar Panel

```
bg-white rounded-lg shadow-sm
w-64 flex flex-col overflow-hidden
```

#### Panel Header

```
px-3 py-2 border-b border-stone-200 bg-stone-50
flex items-center justify-between
```

#### Collapsible Section

```
border-b border-stone-200
Header: w-full px-3 py-2 flex items-center justify-between
        text-sm font-medium text-stone-700
        hover:bg-stone-50 transition-colors
Content: px-3 pb-3 space-y-3
```

### Tabs

#### Tab Container

```
flex border-b border-stone-200
```

#### Inactive Tab

```
flex-1 px-3 py-2 text-xs font-medium
text-stone-500 hover:text-stone-700 hover:bg-stone-50
```

#### Active Tab

```
flex-1 px-3 py-2 text-xs font-medium
text-terracotta-600 border-b-2 border-terracotta-600 bg-terracotta-50/50
```

### Modal

#### Overlay

```
fixed inset-0 z-50
flex items-center justify-center
bg-black/25
```

#### Dialog

```
bg-white rounded-lg shadow-xl
max-h-[90vh] flex flex-col
w-full mx-4 max-w-md (or max-w-2xl, max-w-4xl)
```

#### Modal Header

```
flex items-center justify-between
px-6 py-4 border-b border-stone-200
Title: text-lg font-semibold text-stone-900
Close: text-stone-400 hover:text-stone-600
```

#### Modal Content

```
flex-1 overflow-auto p-6
```

### Blocks (Editor)

#### Unselected Block

```
rounded-lg border-2 border-transparent
hover:border-stone-300 transition-all
```

#### Selected Block

```
rounded-lg border-2 border-terracotta-500 shadow-md
```

#### Container Block (empty)

```
bg-stone-50 border border-dashed border-stone-300 rounded-lg
min-h-[40px] flex items-center justify-center
text-stone-400 text-sm
```

#### Conditional Block

```
bg-amber-50 border border-amber-200 rounded-lg
Header: px-3 py-2 border-b border-amber-200
```

#### Loop Block

```
bg-purple-50 border border-purple-200 rounded-lg
Header: px-3 py-2 border-b border-purple-200
```

#### Loop Block (invalid)

```
bg-red-50 border border-red-200 rounded-lg
```

### Expression Chip

```css
display: inline-flex;
align-items: center;
padding: 2px 8px;
margin: 0 2px;
background-color: #dbeafe;
border: 1px solid #93c5fd;
border-radius: 6px;
font-family: ui-monospace, monospace;
font-size: 0.875em;
color: #1e40af;
cursor: pointer;
transition: background-color 0.15s;

&:hover {
  background-color: #bfdbfe;
}
```

### Status Indicator

#### Ready

```
w-2 h-2 rounded-full bg-green-500
```

#### Loading

```
w-2 h-2 rounded-full bg-yellow-500
```

### Badges

Badges use the `.badge` base class combined with a variant. They render as inline-flex with full
border-radius. Every variant defined in `components.css` appears below; `DesignSystemClassTest`
fails the build on a badge class that is not defined, and on a defined one that is not listed here.

| Class                | Look                        | Use when                                                              |
| -------------------- | --------------------------- | --------------------------------------------------------------------- |
| `.badge`             | Base badge (required)       | Always, combined with one variant                                     |
| `.badge-primary`     | Terracotta fill, bordered   | The accented member of a set — the one worth the reader's eye first   |
| `.badge-draft`       | Terracotta fill, bordered   | A version or resource before publication                              |
| `.badge-info`        | Terracotta fill, no border  | A neutral classification carrying a real distinction from its sibling |
| `.badge-success`     | Green fill                  | A good terminal outcome: connected, allowed, passed                   |
| `.badge-published`   | Green fill                  | A version or resource that has been published                         |
| `.badge-warning`     | Amber fill                  | Needs attention but is not yet failing                                |
| `.badge-destructive` | Red fill, bordered          | A destructive or blocked state the reader must act on                 |
| `.badge-error`       | Red fill, no border         | A failed outcome being reported, not an action                        |
| `.badge-outline`     | Transparent, bordered       | A member of a user-authored set: keywords, attributes, scopes, tags   |
| `.badge-default`     | Stone fill                  | A neutral classification with no state attached                       |
| `.badge-muted`       | Stone fill                  | Present but deliberately de-emphasised                                |
| `.badge-archived`    | Stone fill, bordered        | A version or resource withdrawn from use                              |
| `.badge-beta`        | Purple fill                 | Feature maturity — set from `KnownFeatures.FeatureStage`, not by hand |
| `.badge-alpha`       | Amber fill, stronger border | Feature maturity — as above                                           |

Three pairs are deliberately identical in appearance and separate in name, because they are set from
different places and are free to diverge: `badge-primary`/`badge-draft`, `badge-success`/`badge-published`
and `badge-default`/`badge-muted`. Pick the one that describes _why_ the badge is there, and it will
still be right if the palette changes under it.

Use `.badge-list` for a wrapping row of them; it carries the spacing so the row wraps between
badges instead of being hand-gapped at each call site.

```html
<span class="badge badge-primary">Active</span>
<span class="badge badge-success">Published</span>
<span class="badge badge-destructive">Error</span>

<div class="badge-list">
  <span class="badge badge-outline">brieven</span>
  <span class="badge badge-outline">bezwaar</span>
</div>
```

### Alerts

Inline alert blocks use `.alert` with a variant class. Each variant carries a
solid 4px **left accent bar** (in the variant's `-600` color) and a `-100` fill,
so it reads by severity and detaches from the warm-paper page.

Each variant also injects a **severity icon** (via a masked `::before`, no markup
needed) so the meaning is carried by _shape_, not colour alone — a colour-blind-safe
cue per WCAG 1.4.1. The icon is suppressed automatically when the markup already
supplies its own leading `<svg>` (`.alert:has(> svg)`), so icons never double up.

| Class            | Color | Icon             | Use                   |
| ---------------- | ----- | ---------------- | --------------------- |
| `.alert`         | —     | —                | Base alert (required) |
| `.alert-info`    | Blue  | `info`           | Informational         |
| `.alert-success` | Green | `check-circle`   | Success feedback      |
| `.alert-warning` | Amber | `alert-triangle` | Warnings              |
| `.alert-error`   | Red   | `alert-circle`   | Errors                |

```html
<div class="alert alert-warning">
  <svg class="ep-icon">...</svg>
  <div>
    <div class="alert-title">Warning</div>
    <div>This action cannot be undone.</div>
  </div>
</div>
```

### Cards

Cards use the `.card` class with optional header/content/footer sub-components.

| Class               | Description                                             |
| ------------------- | ------------------------------------------------------- |
| `.card`             | Card container (white bg, border, shadow-sm, radius-lg) |
| `.card-header`      | Header with bottom border and flex-column layout        |
| `.card-title`       | Title text (lg, semibold, tight tracking)               |
| `.card-description` | Subtitle text (sm, muted)                               |
| `.card-content`     | Main content area with padding                          |
| `.card-footer`      | Footer with top border                                  |

```html
<div class="card">
  <div class="card-header">
    <h3 class="card-title">Templates</h3>
    <p class="card-description">Manage your document templates</p>
  </div>
  <div class="card-content">...</div>
</div>
```

---

## Navigation

### Top Navigation Bar

Full-width header bar for primary navigation.

```
Container:
  h-14 bg-white border-b border-stone-200
  px-4 flex items-center justify-between

Logo area:
  flex items-center gap-3
  Logo: h-8 w-auto
  App name: text-lg font-semibold text-stone-900

Nav links:
  flex items-center gap-1
  Link: px-3 py-2 text-sm text-stone-600 hover:text-stone-900 hover:bg-stone-50 rounded-lg
  Active link: text-terracotta-600 bg-terracotta-50

Right section:
  flex items-center gap-2
```

### Sidebar Navigation

Vertical navigation for main app sections.

```
Container:
  w-64 bg-white border-r border-stone-200
  flex flex-col h-full

Header:
  h-14 px-4 flex items-center border-b border-stone-200
  Logo + App name

Nav section:
  flex-1 py-4 px-3 space-y-1 overflow-y-auto

Nav item:
  flex items-center gap-3 px-3 py-2 rounded-lg
  text-sm text-stone-600
  hover:bg-stone-50 hover:text-stone-900
  transition-colors

Nav item (active):
  bg-terracotta-50 text-terracotta-600 font-medium

Nav item icon:
  w-5 h-5 text-stone-400
  Active: text-terracotta-500

Nav group label:
  px-3 py-2 text-xs font-medium text-stone-400 uppercase tracking-wider

Footer:
  p-4 border-t border-stone-200
```

### Hamburger Menu Button

Toggle button for mobile navigation.

```
Button:
  p-2 rounded-lg
  text-stone-500 hover:text-stone-700 hover:bg-stone-100
  transition-colors

Icon (closed - three lines):
  w-6 h-6
  Three horizontal lines: h-0.5 w-6 bg-current
  Spacing: space-y-1.5

Icon (open - X):
  w-6 h-6
  Two diagonal lines forming X
  rotate-45 and -rotate-45
```

### Mobile Navigation Drawer

Slide-out navigation for mobile.

```
Overlay:
  fixed inset-0 z-40 bg-black/25

Drawer:
  fixed inset-y-0 left-0 z-50 w-64
  bg-white shadow-xl
  transform transition-transform duration-200
  Closed: -translate-x-full
  Open: translate-x-0

Close button:
  absolute top-4 right-4
  p-1 rounded text-stone-400 hover:text-stone-600
```

### Breadcrumbs

Show navigation hierarchy.

```
Container:
  flex items-center gap-2 text-sm

Item:
  text-stone-500 hover:text-stone-700

Separator:
  text-stone-300
  Content: "/" or chevron icon (w-4 h-4)

Current (last item):
  text-stone-900 font-medium
  No hover effect, not clickable
```

---

## Menus

### Dropdown Menu

Triggered by button click.

```
Trigger button:
  (Use any button style)
  With chevron-down icon (w-4 h-4 ml-1)

Menu container:
  absolute mt-1 z-20
  bg-white rounded-lg shadow-lg border border-stone-200
  py-1 min-w-[160px]

Menu item:
  w-full px-3 py-2 text-left text-sm text-stone-700
  hover:bg-stone-50
  flex items-center gap-2

Menu item with icon:
  Icon: w-4 h-4 text-stone-400

Menu item (danger):
  text-red-600 hover:bg-red-50

Divider:
  my-1 border-t border-stone-200

Menu header/label:
  px-3 py-2 text-xs font-medium text-stone-400 uppercase
```

### Context Menu

Right-click triggered menu.

```
Container:
  fixed z-50
  bg-white rounded-lg shadow-xl border border-stone-200
  py-1 min-w-[180px]

(Same item styles as Dropdown Menu)
```

### Action Menu (three dots)

Compact actions menu.

```
Trigger:
  p-1 rounded hover:bg-stone-100
  Icon: w-5 h-5 text-stone-400
  Content: ••• (vertical dots)

Menu:
  (Same as Dropdown Menu)
```

### User Menu

Account/profile dropdown.

```
Trigger:
  flex items-center gap-2 px-2 py-1 rounded-lg
  hover:bg-stone-50

Avatar:
  w-8 h-8 rounded-full

User name (optional):
  text-sm text-stone-700

Chevron:
  w-4 h-4 text-stone-400

Menu:
  (Same as Dropdown Menu)
  Include: Profile, Settings, divider, Sign out
```

---

## Data Tables

### Table Container

```
Wrapper:
  bg-white rounded-lg border border-stone-200 overflow-hidden

Scrollable:
  overflow-x-auto
```

### Table Header

```
Header row:
  bg-stone-50 border-b border-stone-200

Header cell:
  px-4 py-3 text-left
  text-xs font-medium text-stone-500 uppercase tracking-wider

Sortable header:
  cursor-pointer hover:bg-stone-100
  flex items-center gap-1

Sort icon:
  w-4 h-4 text-stone-400
  Active: text-terracotta-500
```

### Table Body

```
Row:
  border-b border-stone-200 last:border-0
  hover:bg-stone-50 transition-colors

Row (selected):
  bg-terracotta-50

Row (clickable):
  cursor-pointer

Cell:
  px-4 py-3 text-sm text-stone-700

Cell (numeric):
  text-right font-mono

Cell (truncate):
  max-w-[200px] truncate
```

### Table Actions

```
Cell with actions:
  px-4 py-2

Action buttons:
  flex items-center gap-1

Action button:
  p-1 rounded text-stone-400 hover:text-stone-600 hover:bg-stone-100
```

### Table Footer

```
Footer:
  px-4 py-3 bg-stone-50 border-t border-stone-200
  flex items-center justify-between

Row count:
  text-sm text-stone-500

Pagination:
  (See Pagination component)
```

### Empty Table

```
Container:
  py-12 text-center

Icon:
  mx-auto w-12 h-12 text-stone-300

Message:
  mt-4 text-sm text-stone-500

Action:
  mt-4
  (Primary button)
```

---

## Cards

### Basic Card

```
Container:
  bg-white rounded-lg border border-stone-200
  overflow-hidden

With shadow:
  shadow-sm hover:shadow-md transition-shadow

Clickable:
  cursor-pointer hover:border-stone-300
```

### Card Header

```
Header:
  px-4 py-3 border-b border-stone-200
  flex items-center justify-between

Title:
  text-sm font-medium text-stone-900

Actions:
  flex items-center gap-2
```

### Card Body

```
Body:
  p-4
```

### Card Footer

```
Footer:
  px-4 py-3 bg-stone-50 border-t border-stone-200
  flex items-center justify-between (or justify-end)
```

### Stat Card (Dashboard)

```
Container:
  bg-white rounded-lg border border-stone-200 p-4

Label:
  text-sm text-stone-500

Value:
  mt-1 text-2xl font-semibold text-stone-900

Change indicator:
  mt-2 flex items-center gap-1 text-sm
  Positive: text-green-600
  Negative: text-red-600
  Neutral: text-stone-500

Icon:
  w-4 h-4
  Up arrow / Down arrow / Minus
```

### Stat Card with Icon

```
Container:
  bg-white rounded-lg border border-stone-200 p-4
  flex items-start gap-4

Icon container:
  p-3 rounded-lg
  Accent: bg-terracotta-100 text-terracotta-600
  Green: bg-green-100 text-green-600
  Amber: bg-amber-100 text-amber-600
  Purple: bg-purple-100 text-purple-600

Icon:
  w-6 h-6

Content:
  flex-1
  (Label, Value, Change as above)
```

### Content Card

```
Container:
  bg-white rounded-lg border border-stone-200 overflow-hidden

Image (optional):
  w-full h-40 object-cover

Body:
  p-4

Title:
  text-base font-medium text-stone-900

Description:
  mt-1 text-sm text-stone-500 line-clamp-2

Meta:
  mt-3 flex items-center gap-4 text-xs text-stone-400
```

### List Card

```
Container:
  bg-white rounded-lg border border-stone-200

Header:
  px-4 py-3 border-b border-stone-200
  flex items-center justify-between

List:
  divide-y divide-stone-200

List item:
  px-4 py-3 flex items-center justify-between
  hover:bg-stone-50

Footer:
  px-4 py-3 border-t border-stone-200 text-center
  Link: text-sm text-terracotta-600 hover:text-terracotta-700
```

---

## Lists

### Simple List

```
Container:
  divide-y divide-stone-200

Item:
  py-3 flex items-center justify-between
```

### List with Icons

```
Item:
  py-3 flex items-center gap-3

Icon:
  w-5 h-5 text-stone-400

Content:
  flex-1

Title:
  text-sm font-medium text-stone-900

Description:
  text-sm text-stone-500
```

### Action List

```
Item:
  py-2 px-3 rounded-lg
  flex items-center gap-3
  cursor-pointer
  hover:bg-stone-50 transition-colors

Item (active):
  bg-terracotta-50 text-terracotta-600

Item (danger hover):
  hover:bg-red-50 hover:text-red-600
```

### Stacked List

```
Item:
  p-4 border-b border-stone-200 last:border-0
  hover:bg-stone-50

Title row:
  flex items-center justify-between

Title:
  text-sm font-medium text-stone-900

Badge/Status:
  (See Badge component)

Description:
  mt-1 text-sm text-stone-500

Meta row:
  mt-2 flex items-center gap-4 text-xs text-stone-400
```

---

## Feedback

### Toast Notification

Temporary feedback messages.

```
Container:
  fixed bottom-4 right-4 z-50
  flex flex-col gap-2

Toast:
  px-4 py-3 rounded-lg shadow-lg
  flex items-center gap-3
  min-w-[300px] max-w-[400px]

Success:
  bg-green-50 border border-green-200
  Icon: text-green-500
  Text: text-green-800

Error:
  bg-red-50 border border-red-200
  Icon: text-red-500
  Text: text-red-800

Warning:
  bg-amber-50 border border-amber-200
  Icon: text-amber-500
  Text: text-amber-800

Info:
  bg-terracotta-50 border border-terracotta-200
  Icon: text-terracotta-500
  Text: text-terracotta-800

Icon:
  w-5 h-5 flex-shrink-0

Message:
  flex-1 text-sm

Close button:
  p-1 rounded hover:bg-black/5
  Icon: w-4 h-4 text-current opacity-50
```

### Inline Alert

Static alert within content.

```
Container:
  p-4 rounded-lg flex gap-3

Success:
  bg-green-50 border border-green-200

Error:
  bg-red-50 border border-red-200

Warning:
  bg-amber-50 border border-amber-200

Info:
  bg-terracotta-50 border border-terracotta-200

Icon:
  w-5 h-5 flex-shrink-0
  Matches alert type color

Content:
  flex-1

Title (optional):
  font-medium text-sm

Message:
  text-sm mt-1 (if title) or text-sm (if no title)
```

### Banner

Full-width notification bar.

```
Container:
  px-4 py-3
  flex items-center justify-center gap-3

Info: bg-terracotta-600 text-white
Warning: bg-amber-500 text-white
Error: bg-red-600 text-white
Success: bg-green-600 text-white

Icon:
  w-5 h-5

Message:
  text-sm font-medium

Action link:
  text-sm font-medium underline hover:no-underline

Dismiss:
  p-1 rounded hover:bg-white/20
```

### Empty State

No data or results to display.

```
Container:
  py-12 px-4 text-center

Icon:
  mx-auto w-16 h-16 text-stone-300

Title:
  mt-4 text-lg font-medium text-stone-900

Description:
  mt-2 text-sm text-stone-500 max-w-sm mx-auto

Action:
  mt-6
  (Primary button)
```

### Loading State

#### Spinner

```
Spinner:
  animate-spin rounded-full border-2
  border-stone-200 border-t-terracotta-500

Sizes:
  Small: w-4 h-4
  Medium: w-6 h-6
  Large: w-8 h-8
```

#### Skeleton

```
Skeleton:
  bg-stone-200 rounded animate-pulse

Text line:
  h-4 rounded

Heading:
  h-6 rounded

Avatar:
  rounded-full

Image:
  rounded-lg
```

#### Loading Overlay

```
Overlay:
  absolute inset-0 bg-white/75 flex items-center justify-center
  z-10

Spinner + text:
  flex flex-col items-center gap-2
  Text: text-sm text-stone-500
```

### Progress Bar

```
Container:
  w-full bg-stone-200 rounded-full overflow-hidden

Bar:
  h-2 bg-terracotta-500 rounded-full
  transition-all duration-300

With label:
  flex items-center justify-between mb-1
  Label: text-sm text-stone-700
  Percentage: text-sm text-stone-500
```

---

## Utility Components

### Avatar

```
Base:
  rounded-full bg-stone-200 flex items-center justify-center
  overflow-hidden

Sizes:
  XS: w-6 h-6 text-xs
  SM: w-8 h-8 text-sm
  MD: w-10 h-10 text-base
  LG: w-12 h-12 text-lg
  XL: w-16 h-16 text-xl

With image:
  img: w-full h-full object-cover

With initials:
  text-stone-600 font-medium
  Background colors (rotated by name):
    bg-terracotta-100, bg-green-100, bg-amber-100,
    bg-purple-100, bg-pink-100, bg-cyan-100

With status:
  relative
  Status dot: absolute bottom-0 right-0
    w-3 h-3 rounded-full border-2 border-white
    Online: bg-green-500
    Away: bg-amber-500
    Offline: bg-stone-400
```

### Avatar Group

```
Container:
  flex -space-x-2

Avatar:
  ring-2 ring-white

Overflow indicator:
  w-8 h-8 rounded-full bg-stone-100
  flex items-center justify-center
  text-xs text-stone-600 font-medium
  ring-2 ring-white
```

### Tooltip

```
Trigger:
  relative inline-block

Tooltip:
  absolute z-50
  px-2 py-1 rounded
  bg-stone-900 text-white text-xs
  whitespace-nowrap

  Positions:
    Top: bottom-full left-1/2 -translate-x-1/2 mb-1
    Bottom: top-full left-1/2 -translate-x-1/2 mt-1
    Left: right-full top-1/2 -translate-y-1/2 mr-1
    Right: left-full top-1/2 -translate-y-1/2 ml-1

Arrow:
  absolute w-2 h-2 bg-stone-900 rotate-45
```

### Popover

```
Trigger:
  (Any clickable element)

Popover:
  absolute z-50 mt-2
  bg-white rounded-lg shadow-xl border border-stone-200
  min-w-[200px]

Header (optional):
  px-4 py-3 border-b border-stone-200
  font-medium text-sm text-stone-900

Content:
  p-4

Footer (optional):
  px-4 py-3 border-t border-stone-200 bg-stone-50
```

### Pagination

```
Container:
  flex items-center gap-1

Page button:
  min-w-[32px] h-8 px-2
  text-sm text-stone-600
  rounded hover:bg-stone-100
  flex items-center justify-center

Page button (active):
  bg-terracotta-500 text-white hover:bg-terracotta-600

Page button (disabled):
  text-stone-300 cursor-not-allowed hover:bg-transparent

Prev/Next:
  px-3 h-8 text-sm text-stone-600
  rounded hover:bg-stone-100
  flex items-center gap-1

Ellipsis:
  px-2 text-stone-400
```

### Search Input

```
Container:
  relative

Input:
  w-full pl-10 pr-4 py-2 text-sm
  border border-stone-200 rounded-lg
  focus:outline-none focus:border-terracotta-400

Search icon:
  absolute left-3 top-1/2 -translate-y-1/2
  w-4 h-4 text-stone-400

Clear button (when has value):
  absolute right-3 top-1/2 -translate-y-1/2
  p-1 rounded hover:bg-stone-100
  Icon: w-4 h-4 text-stone-400
```

### Search with Dropdown

```
Container:
  relative

(Search Input as above)

Results dropdown:
  absolute top-full left-0 right-0 mt-1 z-50
  bg-white rounded-lg shadow-lg border border-stone-200
  max-h-[300px] overflow-y-auto

Result item:
  px-4 py-2 hover:bg-stone-50 cursor-pointer
  text-sm

Result item (highlighted):
  bg-terracotta-50

No results:
  px-4 py-8 text-center text-sm text-stone-500
```

### Tag/Chip

```
Base:
  inline-flex items-center gap-1
  px-2 py-0.5 rounded-full text-xs font-medium

Variants:
  Neutral: bg-stone-100 text-stone-700
  Accent: bg-terracotta-100 text-terracotta-700
  Green: bg-green-100 text-green-700
  Amber: bg-amber-100 text-amber-700
  Red: bg-red-100 text-red-700
  Purple: bg-purple-100 text-purple-700

With remove button:
  pr-1
  Button: p-0.5 rounded-full hover:bg-black/10
  Icon: w-3 h-3
```

### Divider

```
Horizontal:
  border-t border-stone-200

With text:
  flex items-center gap-4
  Line: flex-1 border-t border-stone-200
  Text: text-sm text-stone-500

Vertical:
  border-l border-stone-200 h-full
```

### Checkbox

```
Container:
  flex items-center gap-2

Input:
  w-4 h-4 rounded border-stone-300
  text-terracotta-500 focus:ring-terracotta-500

Label:
  text-sm text-stone-700
```

### Radio Button

```
Container:
  flex items-center gap-2

Input:
  w-4 h-4 border-stone-300
  text-terracotta-500 focus:ring-terracotta-500

Label:
  text-sm text-stone-700
```

### Toggle Switch

```
Container:
  relative inline-flex items-center cursor-pointer

Track:
  w-10 h-6 rounded-full transition-colors
  Off: bg-stone-200
  On: bg-terracotta-500

Thumb:
  absolute w-4 h-4 bg-white rounded-full shadow
  transition-transform
  Off: left-1 (translate-x-0)
  On: left-1 (translate-x-4)
```

---

## Interactive States

### Hover

| Element          | Effect                                       |
| ---------------- | -------------------------------------------- |
| Primary button   | `bg-terracotta-500` → `bg-terracotta-600`    |
| Secondary button | `bg-stone-100` → `bg-stone-200`              |
| Block            | `border-transparent` → `border-stone-300`    |
| Palette item     | `border-stone-200` → `border-terracotta-400` |
| Section header   | Background `bg-stone-50`                     |
| Expression chip  | `#dbeafe` → `#bfdbfe`                        |

### Focus

Focus uses a **ring-based system** via offset `box-shadow`, not border-color. This provides a visible focus indicator that does not shift layout.

```css
/* Focus ring implementation (from --ep-ring) */
box-shadow:
  0 0 0 var(--ep-ring-offset) var(--ep-white),
  /* white gap */ 0 0 0 calc(var(--ep-ring-offset) + var(--ep-ring-width)) var(--ep-ring-color); /* focus ring */

/* Default values: --ep-ring-offset: 2px, --ep-ring-width: 2px, --ep-ring-color: terracotta-500 */
```

| Element            | Effect                                                         |
| ------------------ | -------------------------------------------------------------- |
| Text input         | Border changes to `--ep-ring-color` + focus ring box-shadow    |
| Select             | Border changes to `--ep-ring-color` + focus ring box-shadow    |
| Textarea           | Border changes to `--ep-ring-color` + focus ring box-shadow    |
| Button             | Focus ring box-shadow on `:focus-visible` (no change on click) |
| Destructive button | Focus ring with `--ep-red-500` instead of terracotta           |

### Active/Selected

| Element           | Effect                                                                     |
| ----------------- | -------------------------------------------------------------------------- |
| Block             | `border-2 border-terracotta-500 shadow-md`                                 |
| Tab               | `text-terracotta-600 border-b-2 border-terracotta-600 bg-terracotta-50/50` |
| Toggle button     | `bg-terracotta-500 text-white`                                             |
| Formatting button | `bg-terracotta-500 text-white`                                             |

### Disabled

| Element | Effect                        |
| ------- | ----------------------------- |
| Input   | `bg-stone-50`                 |
| Text    | `text-stone-400`              |
| Button  | `bg-stone-100 text-stone-500` |

### Dragging

| Element             | Effect                                     |
| ------------------- | ------------------------------------------ |
| Block being dragged | `opacity-50`                               |
| Drag handle         | `opacity-0` → `opacity-100` on hover       |
| Drop zone (active)  | `bg-terracotta-50` or block-specific color |
| Drop indicator      | `bg-terracotta-400 h-4`                    |

### Error

| Element          | Effect                                |
| ---------------- | ------------------------------------- |
| Input border     | `border-red-400 focus:border-red-500` |
| Block background | `bg-red-50`                           |
| Text             | `text-red-600`                        |

---

## Layout

### Main Layout

```
[Header - h-14, border-b]
[Main Content - flex-1, flex, gap-2, p-2]
  [Left Sidebar - w-64]
  [Center Editor - flex-1]
  [Right Preview - flex-1]
```

### Sidebar

```
[Header - px-3 py-2, border-b, bg-stone-50]
[Tabs - flex, border-b]
[Content - flex-1, overflow-y-auto]
```

### Grid Patterns

| Pattern       | Tailwind                 |
| ------------- | ------------------------ |
| Two columns   | `grid grid-cols-2 gap-2` |
| Three columns | `grid grid-cols-3 gap-1` |
| Four columns  | `grid grid-cols-4 gap-2` |

### Flex Patterns

| Pattern      | Tailwind                            |
| ------------ | ----------------------------------- |
| Row centered | `flex items-center gap-2`           |
| Row spread   | `flex items-center justify-between` |
| Column       | `flex flex-col gap-2`               |
| Wrap         | `flex flex-wrap gap-2`              |

---

## Icons

All icons use [Lucide](https://lucide.dev/) -- an open-source icon set with consistent 24x24 stroke-based SVGs.

### Delivery Methods

There are **two** ways to use Lucide icons, depending on the rendering context:

#### 1. SVG Sprite (Thymeleaf / server-side templates)

A build-time sprite (`modules/design-system/icons.svg`) is generated from selected Lucide icons. Reference icons via `<use href>` in Thymeleaf.

```html
<!-- Thymeleaf fragment (fragments/icon.html) -->
<th:block th:replace="~{fragments/icon :: icon(name='file-text', class='ep-icon')}" />
<th:block th:replace="~{fragments/icon :: icon(name='plus', class='ep-icon ep-icon-lg')}" />

<!-- Rendered output -->
<svg class="ep-icon" aria-hidden="true">
  <use href="/design-system/icons.svg#icon-file-text" />
</svg>
```

#### 2. Inline SVG helper (Lit / TypeScript components)

For Lit web components, use the `icon()` helper from `ui/icons.ts`. Icons are baked into the bundle as inline SVG templates -- no runtime HTTP requests.

```typescript
import { icon } from "../ui/icons";

// In a Lit template
html`<button>${icon("undo-2")} Undo</button>`;
html`<button>${icon("plus", 20)} Add</button>`; // custom size (default: 16)
```

### Icon Size Classes

| Class         | Size            | Usage                                 |
| ------------- | --------------- | ------------------------------------- |
| `.ep-icon-sm` | 0.875rem (14px) | Compact UI, inline with small text    |
| `.ep-icon`    | 1rem (16px)     | Default — buttons, labels, list items |
| `.ep-icon-lg` | 1.25rem (20px)  | Section headers, prominent actions    |
| `.ep-icon-xl` | 1.5rem (24px)   | Empty states, large feature icons     |

### Commonly Used Icons

| Name              | Lucide Icon    | Usage             |
| ----------------- | -------------- | ----------------- |
| `file-text`       | FileText       | Document/template |
| `layout-template` | LayoutTemplate | Container block   |
| `columns-2`       | Columns2       | Column block      |
| `table`           | Table          | Table block       |
| `git-branch`      | GitBranch      | Conditional block |
| `repeat`          | Repeat         | Loop block        |
| `type`            | Type           | Text block        |
| `plus`            | Plus           | Add actions       |
| `trash-2`         | Trash2         | Delete actions    |
| `save`            | Save           | Save actions      |
| `undo-2`          | Undo2          | Undo              |
| `redo-2`          | Redo2          | Redo              |
| `search`          | Search         | Search input      |
| `x`               | X              | Close / dismiss   |
| `chevron-right`   | ChevronRight   | Expand / navigate |
| `grip-vertical`   | GripVertical   | Drag handle       |
| `box`             | Box            | Generic block     |

---

## Transitions

Three speed levels are available as CSS custom properties:

| Name | CSS Variable           | Duration   | Usage                                     |
| ---- | ---------------------- | ---------- | ----------------------------------------- |
| Fast | `--ep-transition-fast` | 100ms ease | Table row hover, quick micro-interactions |
| Base | `--ep-transition-base` | 150ms ease | Buttons, hover states, color changes      |
| Slow | `--ep-transition-slow` | 200ms ease | Panels, overlays, larger UI shifts        |

A composite `--ep-transition-colors` property transitions `color`, `background-color`, `border-color`, and `box-shadow` at the base speed. This is the default for buttons and form controls.

```css
/* Usage examples */
transition: var(--ep-transition-colors); /* color properties at 150ms */
transition: background-color var(--ep-transition-fast); /* single property, fast */
transition: all var(--ep-transition-slow); /* all properties, slow */
```

---

## Z-Index

| Layer    | Z-Index | CSS Variable      | Usage                          |
| -------- | ------- | ----------------- | ------------------------------ |
| Base     | 0       | —                 | Normal content flow            |
| Dropdown | 10      | `--ep-z-dropdown` | Select menus, dropdown panels  |
| Sticky   | 20      | `--ep-z-sticky`   | Sticky headers, toolbars       |
| Shell    | 30      | `--ep-z-shell`    | The app bar and its menus      |
| Overlay  | 40      | `--ep-z-overlay`  | Modal backdrop, drawer overlay |
| Modal    | 50      | `--ep-z-modal`    | Modal dialog, context menu     |
| Tooltip  | 60      | `--ep-z-tooltip`  | Tooltips, popovers             |

---

## Accessibility

### Color Contrast

> Contrast ratios for the "Peach Paper" palette have not been fully re-measured.
> One known constraint: `--ep-primary` (terracotta `#b6684e`) is ~4.1:1 on white —
> below WCAG AA for normal text. Use `--ep-primary-strong` (`#9d5741`, ~5.4:1) for
> primary-colored text, links, and icons; reserve `--ep-primary` for fills.

### Focus Indicators

- All interactive elements: Ring-based focus via `box-shadow` (2px terracotta-500 ring with 2px white offset)
- Inputs: Border transitions to `--ep-ring-color` + focus ring shadow
- Buttons: Focus ring on `:focus-visible` only (not on click)

### Touch Targets

- Minimum button size: 32px (w-8 h-8)
- Comfortable tap target: 44px recommended

---

## Version

| Version | Date    | Changes                                                                                                                                  |
| ------- | ------- | ---------------------------------------------------------------------------------------------------------------------------------------- |
| 2.0.0   | 2026-02 | Comprehensive UI redesign: Inter font, enhanced tokens, CSS component classes, Lucide icons, ring-based focus, shadcn/ui-inspired design |
| 1.1.0   | 2025-12 | Added app-wide components: Navigation, Menus, Data Tables, Cards, Lists, Feedback, Utility components                                    |
| 1.0.0   | 2025-12 | Initial visual styleguide for template editor                                                                                            |
