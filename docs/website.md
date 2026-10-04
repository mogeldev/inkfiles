# Website

`site/` contains a static website with two pages (`index.html`, `download.html`), one stylesheet
and four screenshots.

- No JavaScript, web fonts, frameworks or external requests.
- The screenshots are greyscale PNGs taken on the target device; they are the only binary files.
- The logo is the geometry of the launcher icon built from boxes. The favicon is an inline SVG.
- The design is monochrome, like the app.

## Screenshots

Taken with `adb shell screencap`, then rotated, scaled to half size and converted to greyscale:

```bat
ffmpeg -i shot.png -vf "transpose=1,scale=702:936,format=gray" site\assets\shot-name.png
```

Content: location list with storage gauge, folder listing with one selected entry, transfer page,
overflow menu.

## Checks

```bat
tools\check-site.cmd
```

The checks require Node.js:

| Tool | Detects |
|---|---|
| `tools/site-lint.mjs` | unclosed tags, void elements with closing tags, duplicate `id`, skipped heading levels, unquoted attributes, `\uXXXX` escapes |
| `tools/site-check.mjs` | broken links and anchors, missing assets, CSS classes without a rule, `<script>` and inline event handlers, pages not reachable from `index.html`, private data |
| `tools/check-release.mjs` | the private data rules of the app (`site/` is part of the checked tree) |

`tools/site-measure.mjs <page> <width>` renders a page in a browser with a measurement script and
saves a screenshot of the result. It shows which element causes horizontal scrolling.

Findings:

- A `max-width` in `ch` inside a `1fr` grid column also acts as the minimum width of the column,
  so the column cannot shrink. All such widths are written as `min(<value>, 100%)`.
- With `--headless=new`, a small `--window-size` is not used as viewport width (Edge uses at least
  489 CSS px). Narrow layouts must be checked with the measured `scrollWidth`, not with the width
  of the screenshot.
