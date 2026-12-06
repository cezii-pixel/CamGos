# CamGo’s UI System

## Design direction

A restrained professional camera interface inspired by dedicated camera equipment and minimalist camera apps. The design must be recognizably CamGo’s, not a reproduction of Leica trademarks, logos, proprietary icons, or exact screen layouts.

## Palette

| Token | Value | Use |
|---|---|---|
| `canvas` | `#101113` | Main app background |
| `surface` | `#191B1F` | Control trays |
| `surfaceRaised` | `#24272C` | Menus and selected surfaces |
| `graphite` | `#34383E` | Secondary controls |
| `line` | `#454A52` | Hairline separators |
| `textPrimary` | `#F2F3F4` | Main labels |
| `textSecondary` | `#A6ABB2` | Metadata |
| `accent` | `#D7D9DC` | Neutral active state |
| `record` | `#D94B4B` | Recording state only |

Avoid heavy gradients, decorative cards, oversized buttons, neon colors, and excessive borders.

## Viewfinder layout

- Viewfinder occupies the largest possible area.
- Top row: camera/lens status, flash, timer, settings.
- Side/compact overlays: exposure, focus, white balance, stabilization state.
- Bottom mode rail: Photo, Video, Portrait/Depth where supported, Pro.
- Primary shutter centered; camera switch and gallery at either side.
- Zoom selector uses only verified lens/zoom states and clearly labels digital/AI zoom.
- Pro controls expand into a compact tray rather than permanently cluttering the viewfinder.

## Interaction

- Controls must be thumb reachable.
- Active states must be obvious without relying only on color.
- Taps and transitions should be fast and restrained.
- Avoid blocking dialogs during capture.
- Show a concise explanation when a requested mode is deferred or emulated.

## Accessibility and legacy performance

- Minimum 48dp touch targets where practical, without visually inflating the shutter UI.
- Dynamic type and Android accessibility labels.
- Avoid complex blur, live shader layers, and excessive animation on API 23 devices.
- Reduce nonessential animation under low-power or thermal pressure.
- Preserve contrast in bright outdoor conditions.
