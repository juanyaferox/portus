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
- **Grid cell (2–6 columns):** The list row folded into a tile on the raised surface, no outline: mono index on top, a Doto glyph (signal `/` for folders, the type label for files). A thumbnail shows instead in a window where the glyph goes: the photo, cropped to fill it (PDFs, and pictures over 1.6 times taller than wide, from their top), with the cell's rounding brought inside (cell corner minus its padding) and crisp edges. The window keeps 8 dp of the cell clear on both sides: below the top line's baseline (size or number) and above the name's capitals. It takes whatever height the name leaves, so a one-line name gives the photo its second line and the cell keeps its height. The texts stay on the cell's own background, so they read the same over any picture; a selected cell inverts around the window. Only PDFs keep a small mono tag over the photo. Below come the styled name and one mono line (mode for folders, size for files, date at 2–3 columns). Sizes come from the column count in one place; at 5–6 columns only glyph and name remain.
- **Inverted selection:** Selected rows and grid cells invert to solid signal accent fill with dark ink and a check icon in place of the index (a list row's type or photo too). A grid cell without an index (numbering off, or 5–6 columns) puts the check in its glyph's or its photo's top corner, in place of the type label or the PDF tag. A list row's pill (16dp rounding) grows from 6dp/4dp inside its final shape (220 ms) and the dividers on its edges fade with it; nothing moves.
- **List thumbnails:** A photo fills the left of the row, top to bottom, with the selection pill's rounding (96dp wide): solid over the index column, then fading out to the right under the start of the name, which keeps its place and gets a soft halo in the canvas colour. It fades out when the row is selected so the check takes its place.
- **Thumbnail resolution:** Cached thumbnails are sized by their short side (512px, long side at most 1536px, never enlarged), because cells crop them to fill.
- **One backdrop:** Every screen sits on `portusBackdrop()` (canvas + one faint dot grid that stays put while content scrolls and fades out from the top to half height), painted once per layer (app root, viewer, transfer sheet, lock). Screens never paint their own canvas or grid patches.
- **Floating dock:** One `PortusDockCapsule` (64dp, 6dp inset, full rounding, black shadow) with 52dp keys. Tabs use `PortusDockKey` (active key inverted, `ink` on `canvas`); while selecting, the same capsule widens to labelled `PortusDockAction`s (Bajar, Copiar, Mover, Más, Borrar in danger). Upload is a sibling capsule holding one signal key, no glow; it fades out while selecting.
- **Press feedback:** `portusPressable` everywhere: the element sinks to 94% (98% for full-width rows), its shape lifts one tone (a list row lifts a pill inset inside its selection pill, so pressing is always smaller than selecting), the look holds at least 150 ms (quick taps in lists included) and a light haptic tick confirms the click. No platform ripple.
- **Motion:** `PortusMotion` tokens only: things arrive with a decelerating curve (280 ms) and leave faster (140 ms). `PortusScreenSwitch` for tabs and folders (travel from where they were reached), `PortusAppear` for banners/strips/search, `PortusOverlay` for viewer-like layers. Scrolled lists dissolve under the header with `topFadingEdge`.
- **File names:** Always through `PortusFileName`: one line if it fits; else the line is classed snake_case / kebab-case / camelCase-PascalCase / none and breaks at the first `_`, `-` or capital going left from the last character that fits. A line with no case breaks where letters meet digits (numbers stay whole) or after an inner dot, else between syllables (light Spanish/English heuristic, no mark added), else at the width. A space always comes first. A smart break is ignored if it leaves the first line under half the width of the second; then a line with a space still breaks at it (words stay whole), else the width break moves back to the nearest syllable unless it already sits on a clean edge. A folder's `/` counts in every width: it is measured with the name and never sits alone on a line. The extension is never split; if the rest overflows its line it fades out and the extension stays pinned and visible.
- **Menus:** Always `PortusMenu` (dock language: acrylic panel — what lies right behind it blurred (24dp) under the raised surface at 50%, with a faint ink hairline, 24dp rounding, 6dp inset; the rest of the screen stays sharp. Before Android 12, with no blur, the surface is at 94% instead. As wide as its longest option (144–288dp), so the margin after the text equals the one before the icon; 48dp pill items, current choice in signal with a dot, destructive in red after a dotted divider, optional micro-label title). It opens 6dp under its button and lines up with the button's edge on the side the button sits (right-hand buttons align right edges), flipping above when there is no room. Never a stock Material menu.
- **Numbering (optional):** On: lists and grid cells show their index. Off: lists show the file type in the index column; grid cells move the bottom metadata line (folder mode, file size, then the date when it fits) to the whole top line.
- **One thing per slot:** No combination of the row and cell settings (columns, density, size, mode, type label, numbering, thumbnails), selection or font size makes two pieces overlap, leave their row or cell, or cut a value. What would compete for a spot shares it instead: the check takes the index's place, or the type's; a size (or a folder's mode) and its date are one line, and when both do not fit the date goes whole, never half. A list's index column widens to its longest number or a four-letter type at the current font size, the same in every row. A link's target stands where the size goes: in a list it takes at most half of what the index column leaves, so the name keeps the other half, and only it, having no bound, is shortened (in the middle, keeping `→` and its end). Grid glyphs (`/`, type labels) live in a box of fixed size, so they do not grow with the font size. `CellSettingsOverlapTest` sweeps every combination, in the list and at 2–6 columns, at normal and largest text, and checks that every setting turned on shows.
- **Up button:** The standard circle button at 34dp with a 16dp arrow in the path's muted colour, so it sits with the path text (touch target still 48dp). It climbs to the parent folder, never through history (that is the system back). It is always there outside selection; at the root it stays in place at 38% and does nothing, with no message, so the path never shifts.
- **System back:** The explorer is home. From Servers or Settings, back goes to the explorer. On the explorer, its own steps come first (selection, search, then the folders opened before, down to the session's first one). Only then is leaving armed.
- **Bottom messages:** Toasts and the exit hint are one capsule (`PortusMessageCapsule`) in one slot (`PortusMessageSlot`), centred 12dp above the dock. The capsule is as wide as its text (up to 340dp), 44dp tall at one line, 22dp rounding, Instrument Sans 13sp medium, at most three lines. It is a polite live region and never takes focus. The slot brings it in with `PortusMotion.arrive` (fade, half-height rise, 94% scale) and takes it out faster, and a newer message replaces the one showing the same way, so there is never more than one.
- **Toasts:** The capsule on the raised surface (`surface-elevated`) with a faint ink hairline (8%) and a soft 6dp shadow. A 6dp signal dot in the tone's colour comes before the text (accent done, info, warn, danger); the text says what happened and the dot only echoes it. No icon badge. Tapping closes it (`portusPressable`). Confirmations go after 4 s (stretched by the system's accessibility timeout). Errors stay until closed and show a muted close mark. Successful connects are not announced: the explorer opening says it.
- **Exit hint:** The capsule inverted (ink on canvas, the active dock key's inversion), so it reads as a call to act rather than news. After the text come four square pixels (4dp, 2dp gap, 0.5dp rounding, like the app icon's) that go dark from the right over the 2 s window, as decoration. No dot, no shadow. Arming it closes any toast on screen.
- **14-segment LED progress bar:** Discrete hardware segments for active transfer telemetry.
- **App icon («Matriz P»):** The P in square pixels like the Doto counters (4.6dp, 0.5dp rounding), lit in the signal accent, over the backdrop's 6dp dot grid on canvas, with no unlit pixels. The pixels share the grid's 6dp pitch, half a step off it, so each dot falls in the gap between four pixels; the P is 56% of the visible height. The grid is the adaptive icon's background layer and the P its foreground; the monochrome layer (themed icons) keeps the grid at 16%. One launcher alias per accent: the accent chosen in Settings is applied when the app goes to the background. Mockups: `design-system/mockups/app-icons.html` (the battery), `app-icon-matriz-p.html` (the grid), `app-icon-size.html` (the 81% size) and `app-icon-pixels.html` (option B, square pixels).
