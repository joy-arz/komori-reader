# Native glass dock and component references

| Reference | Applied to Komori |
|---|---|
| [UI Layouts Animated Tabs](https://www.ui-layouts.com/components/tabs) | Native adaptation of the shared moving indicator. One pill travels between destinations as the active slot widens. No hover selection, page delays, or wobble. |
| [Glassmorphism](https://www.ui-layouts.com/components/glassmorphism), [Liquid Glass](https://www.ui-layouts.com/components/liquid-glass), [Blur Vignette](https://www.ui-layouts.com/components/blur-vignette) | Theme-matched tinted shell, edge highlight, soft shadow, and a feathered scrim. These are composited colors, not backdrop blur or live lens refraction. The dock stays clear of scrolling covers. |
| [UI Layouts tools](https://github.com/ui-layouts/ui-tools) | Web tooling reference, not an Android dependency. |
| [shadcn UI](https://www.shadcn.io/ui), [Blocks](https://www.shadcn.io/blocks), [Icons](https://www.shadcn.io/icons) | Compact shared outline treatment for Library and Discover search, aligned card/control spacing, and restrained icon sizing. The dock uses the released Komori icons for continuity. |
| [Supabase](https://www.shadcn.io/design/supabase), [Spotify](https://www.shadcn.io/design/spotify) | Neutral chrome, one emerald action color, reserve saturated green for reading and focus, and give covers the strongest visual weight. |

The dock starts from `v0.8.25` rather than the previous redesign: 18dp side and 10dp vertical insets on phone widths, 32dp outer radius, 5dp inner padding, 48dp destinations, and a 1.9× active slot with the original short label. Wider windows cap the dock width. Narrow windows and large fonts get equal slots with icon-only visuals and full accessible destination names. Selection and routing are immediate; the 240ms Compose transition changes only the dock's indicator, weights, and label reveal. No web code or additional graphics dependency was installed.

Storage, source logic, application identity, routes, and reader geometry are unchanged.

## Native checks

Debug and instrumentation builds and debug lint passed, along with 262 unit tests (9 skipped) and 14 Python tests. On the API 30 emulator, the 360×640 capture flow passed in both themes at normal and 200% text (with Android animations disabled for the latter). All [seven targeted device tests](evidence/glass-dock/device-api30.log) passed, including dock contrast, real navigation and search taps, and reader controls.

[Light Library](evidence/glass-dock/komori-360x640-light-library.png) · [Dark Library](evidence/glass-dock/komori-360x640-dark-library.png) · [Dark Discover](evidence/glass-dock/komori-360x640-dark-discover.png)
