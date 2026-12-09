# Minimalist refinement

The first pass put too many controls in filled containers. The refinement uses warm paper and neutral charcoal, flat rules, and small editorial headings. Covers provide the color and texture; jade identifies the active destination and the main action.

## References

- [Cursor](https://www.designmd.co/d/cursor): warm editorial canvas, subtle neutral surfaces, and contrast between serif and sans. Use Android system fonts; do not copy brand typography or assets.
- [Wise](https://www.designmd.co/d/wise): a clear primary action and strong foreground/background contrast. Keep Komori jade rather than applying a full lime canvas.
- [Blocks](https://www.designmd.co/blocks/catalog): align repeated rows and grids; do not import website sections or code into Compose.
- [Motion](https://www.designmd.co/motion): default to immediate state changes; keep native feedback and avoid staggers, parallax and page choreography. No custom motion was added.

## Decisions

- Selected destinations use a small jade rule instead of a filled background. Very large font sizes use labeled icons through accessibility semantics rather than splitting destination words over multiple lines.
- Library keeps both levels of navigation visible, with text tabs and a neutral Continue row. Covers have no resting outline and use a smaller visual play affordance inside the same 48dp target. At 360dp, compact covers fit in two columns rather than cramming in three.
- Discover uses the same text-tab pattern for sources, and the empty/error message sits directly on the canvas. Retry and source verification remain available.
- Settings loses the decorative tagline and duplicate browse button. Downloads uses a flat list and keeps grouping and queue order in its existing menu. Reader footer uses fewer filled surfaces; the page engine and controls' actions are unchanged.

## Contrast

Measured relative luminance ratios for opaque tokens:

| Roles | Light | Dark |
|---|---:|---:|
| Main ink on canvas | 14.33:1 | 14.74:1 |
| Muted ink on panel | 5.22:1 | 7.75:1 |
| Primary button text on fill | 7.14:1 | 8.93:1 |
| Selected container text on fill | 8.42:1 | 9.77:1 |
| Active jade on canvas | 6.66:1 | 10.78:1 |
| Control outline on canvas | 3.78:1 | 5.50:1 |

This pass changes presentation only. Earlier screenshots under `evidence/screens/` represent the first overhaul pass, not this refinement.
