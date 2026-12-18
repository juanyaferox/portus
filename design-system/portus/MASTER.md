# Design System Master File — Portus "Instrument"

**Project:** Portus  
**Direction:** Option B — Hardware Instrument (Teenage Engineering / Nothing OS spirit)  
**Token file:** `tokens.json` (W3C Design Tokens Community Group JSON)

---

## Global Rules

### Color Palette (Instrument Dark Default)

| Role | Hex | Token |
|------|-----|-------|
| Canvas | `#0B0B0A` | `color.canvas` |
| Surface (raised module) | `#161614` | `color.surface` |
| Surface Elevated | `#1F1F1C` | `color.surface-elevated` |
| Ink (primary text) | `#EDEDE6` | `color.text-primary` |
| Muted text | `#A09F97` | `color.text-muted` |
| Dim text (micro labels) | `#88877F` | `color.text-dim` |
| Signal Accent (default Lime) | `#D4FF3A` | `color.accent` |
| On Signal Accent | `#0B0B0A` | `color.on-accent` |
| Dotted Rule | `#3A3A35` | `color.border` |
| Row Dotted Rule | `#2C2C28` | `color.border-subtle` |
| Destructive (delete/error only) | `#FF4B3E` | `color.danger` |
| Warning (retrying/network) | `#FFB020` | `color.warn` |

### Typography

- **Display / Dot-Matrix (`Doto` 500/700/900):** Big numbers, brand wordmark (`PORTUS`), folder titles, selection counters, transfer percentage readout, grid-cell glyphs (folder `/`, file type label). Never used for filenames or body prose.
- **UI & Filenames (`Instrument Sans` 400/500/600/700):** Host names, file/folder names, headings, buttons, sheets.
- **Telemetry & Micro Labels (`JetBrains Mono` 400/500/600):** Uppercase `+0.14em` micro labels (`10sp`), paths, addresses, row indices (`01`), sizes, dates, code viewer.

### Signature Hardware Details

- **No Material outlines:** Separation comes from warm tonal surface steps (`#0B0B0A` -> `#161614` -> `#1F1F1C`), generous radii (`24–30dp` modules, `999dp` pills, circular buttons), and dotted hairline dividers (`2dp` tall, `5dp` pitch).
- **Dot-matrix grid backdrop:** Subtle `10dp × 10dp` radial dot grid behind big Doto display panels (Hosts stats, Transfer percentage, Lock screen).
- **Typographic folder indicator:** No folder icons anywhere — a signal-colored `/` immediately after the directory name; dimmed `.ext` on files.
- **Grid cell (2–6 columns):** The list row folded into a tile on the raised surface, no outline: mono index on top, a Doto glyph (signal `/` for folders, the type label for files, the thumbnail when there is one, with a small mono tag only over PDFs), the styled name and one mono line (mode for folders, size for files, date at 2–3 columns). Sizes come from the column count in one place; at 5–6 columns only glyph and name remain.
- **Inverted selection:** Selected rows and grid cells invert to solid signal accent fill with dark ink and a check icon in place of the index.
- **Floating dock:** Bottom fade gradient + pill nav capsule with inverted active circle (`ink` on `canvas`) + circular signal action button for upload.
- **14-segment LED progress bar:** Discrete hardware segments for active transfer telemetry.
