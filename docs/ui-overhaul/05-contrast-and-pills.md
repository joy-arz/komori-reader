# Compact contrast and pill navigation

The GitHub version used a floating shell with an expanded, labeled active pill. The equal-width replacement flattened that hierarchy and only marked selection with a small line; at large text, even the destination label disappeared. The new bar restores the inset silhouette, one emphasized destination, and original icon/short-label balance. It keeps 48dp target height, stable accessibility names and selected states. At large text or narrow widths the visual label is omitted but the active fill and spoken name remain.

- The shell stays deep forest in either theme, with a shallow gradient and modest elevation. The active leaf-green pill uses an opaque fill, not translucent text over a gradient.
- Library, source, queue and Settings tabs share a pill with a 32dp minimum visual height and a separate 48dp tap target. Settings and screen headings use system sans. Vertical gaps around the Library scope and the catalog grid are tighter without reducing touch-target height.
- The Continue strip has a gentle mint/forest gradient. No gradients on text, covers, content lists or the reader canvas.
- The tab selection tint and navigation icon emphasis use 140 ms Compose transitions. Navigation runs immediately; the tiny scale applies only to the visual content, not tap bounds or routing. Compose observes Android animation duration scaling, including zero. No scroll choreography, parallax, entrance sequence or looping decorative effects.

## Contrast

| Foreground and surface | Light | Dark |
|---|---:|---:|
| Main text on canvas | 16.03:1 | 17.10:1 |
| Muted text on panel | 6.58:1 | 7.80:1 |
| Text on primary fill | 7.49:1 | 12.14:1 |
| Text on selected tab pill | 8.27:1 | 10.22:1 |
| Continue accent on most tinted stop | 6.24:1 | 9.42:1 |

The shared navigation pill is 12.14:1; the muted icons on the lighter shell stop are 6.47:1. Previous captures document earlier visual rounds. This pass does not change storage, reader geometry, signing, or release metadata.
