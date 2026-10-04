# User interface

The interface is based on the layout of Cx File Explorer and designed for an e-paper reader.

```
+-----------------------------------------+  +-----------------------------------------+
| Inkfiles                        (:) |  |                                         |
+-----------------------------------------+  +-----------------------------------------+
| THIS DEVICE                             |  | <- my server                   (::) (:) |
| [disk] Internal storage               > |  | (home) > DAV > Ebooks     72.2 / 150 GB |
|        3.6 GB free                      |  |                                         |
| SERVERS                                 |  | [dir]  Ebooks                       [ ] |
| [srv]  my server                      > |  |        16 Sep 2026                      |
|        cloud.example.com                |  | [page] Boba Fett 03 - ...           [ ] |
| [+]    Add server                     > |  |        349 KB                           |
|        WebDAV                           |  | ...                                     |
+-----------------------------------------+  |                                         |
                                             | Copy Move Rename Delete More            |
                                             +-----------------------------------------+
```

Copy workflow:

```
select entry -> Copy -> paste bar stays visible -> open target folder -> Paste
                                                                |
   transfer page ----------------------------------------------+
   (From / To, percent, bytes, rate, n / N, remaining, elapsed, CANCEL)
                                                                |
   result bar: 'Boba Fett 03 - ...epub' copied to Internal storage /Books
```

## Screens

### Location list

- Shown at start. Contains a storage gauge (ring with percentage, volume name, used and total
  size), one group heading per type, one row per local volume and saved server, and a row to add
  a server.
- Rows open on tap. They cannot be selected and have no checkbox.

### Folder view

- First header row: name of the open location (tap returns to the location list), list/grid
  switch, overflow menu.
- Second header row: home button, type badge (DAV, SMB, Device, SD card), path segments, free
  space. Local volumes show the used fraction, WebDAV shows free space against the quota, SMB
  shows the free space reported by the server (the total size of a share is not available).
- Each entry has a checkbox. Tapping the checkbox or a long press starts a selection; tapping the
  rest of the row opens the entry. During a selection the header shows `selected / total` and a
  bar with the available actions appears at the bottom.

### Clipboard and transfers

- *Copy* and *Move* put the selection on the clipboard and return to the location list, because
  the target is usually on another volume. A *Cancel* / *Paste* bar stays visible until the
  clipboard is pasted or cleared.
- A transfer occupies the whole window: source, target, percentage, bytes, rate, progress bar,
  `Progress: n / N`, remaining and elapsed time, *CANCEL* button.
- *CANCEL* is checked before each folder listing, not only after transferred bytes. Listing a
  folder on a slow server transfers no file data, so a check based on bytes alone would not react
  during that time.
- After a transfer, a bar above the bottom bar shows the result, e.g.
  `'notes.txt' copied to Internal storage /Download`. It can be closed and disappears
  automatically.

## Implementation details

| Topic | Implementation | Reason |
|---|---|---|
| Colours | `res/values/colors.xml` contains black, white and two greys. The storage gauge uses two flat tones; text fields have a black underline (`AppEditText` in `styles.xml`). | E-paper displays render colours as dithered grey. The two greys are far enough apart to stay distinguishable. |
| Storage gauge text | The text block inside the ring is centred using `Paint.getTextBounds`. | Positioning by font size places the block too low, because digits and captions use different parts of the line height. |
| Icons | `tools/make-icons.mjs` generates all PNG icons from 16x16 grids during the build. | Monochrome line art is readable on e-paper; coloured icons are not. |
| Overflow and launcher icons | Vector drawables (`drawable/ic_more.xml`, solid launcher silhouette) instead of characters or thin outlines. | The KitKat system font has no glyph for U+22EF, which was shown as an empty box. Thin outlines were not recognisable at 48 px. |
| Plus icon | Two rectangles (`drawable/ic_plus.xml`). | The "+" character sits below the visual centre; the pixel-grid version was not square (10x11 cells). |
| List row focus | Row root uses `android:descendantFocusability="blocksDescendants"`; the checkbox stays clickable. | `ListView` reports no item clicks if a row contains a focusable child view. |
| Folder change | The list is cleared on navigation. A "Loading..." notice appears after 250 ms. Each listing has a generation number; results of outdated listings are discarded. | Otherwise the previous folder stays visible under the new path until the server answers, and a slow response can overwrite a newer one. |
| `TransferPanel` children | Bound in `onFinishInflate`, not in the constructor. | Child views do not exist yet when the inflater constructs the root view; `findViewById` returns null. |
| Dialogs | All dialogs are created by `android/AppDialogs`, which styles the dialog views after `show()`: frame on the card, inner panels cleared, separators replaced by hairlines, bold title. | The target reader builds its own dialog layout and ignores the dialog theme (`R.style.AppDialog` had no visible effect). Styling before `show()` causes `requestFeature() must be called before adding content`. |
| Animations | `AppWindowAnimation` sets all activity transitions to `@null`. | E-paper displays show animations as a series of partial updates; without animations each navigation is one redraw. |
| Sizes | Rows 64dp, buttons 48dp, text one step larger than usual. | Text without subpixel rendering is harder to read at small sizes. |

## Full screen refresh

E-paper controllers choose the update mode based on the size of the changed area. Small changes
use a fast partial update that leaves faint traces of the previous image (ghosting). A change of
the whole display triggers a full update that removes them.

`android/EinkRefresh` triggers a full update by drawing the window black, then white, then
redrawing the interface. It runs:

- after every folder listing, if *Settings > E-book reader > Flash the screen* is enabled
  (default: on for e-paper displays, off otherwise);
- on demand via *Refresh screen* in the overflow menu.

The implementation uses no vendor API:

- `EinkRefresh.isEinkDevice()` detects an e-paper display by the system properties
  `ro.hw.epd_resolution`, `ro.hw.epd_waveform`, `ro.product.display`, or the presence of the
  classes `ntx.fb.Screen` (Tolino, Kobo NTX) or `com.onyx.android.sdk.device.EpdController`
  (Onyx). The result only sets the default of the setting; the classes are not called.
- On the Tolino, `ntx.fb.Screen` and `ntx.epd.WindowManagerServiceEx` access the display through
  `/dev/graphics/fb0` (`root:graphics`, mode 0660), which apps cannot open. Their update-mode
  constants are undocumented. `libepd.so` exports `ScreenHelper_FullRefresh` for system
  processes only. See `tools/EpdProbe.java`.
- The intent `android.intent.action.EINK_REFRESH`, sent by the ROM's power menu
  (`GlobalActions.sendEinkRefreshIntent`), has no receiver on this build:
  `adb shell am broadcast -a android.intent.action.EINK_REFRESH --ei delay 700` returns `result=0`
  without effect.

Because the refresh is a normal redraw, it works on any e-paper reader and has no negative effect
on LCD screens. A vendor-specific implementation can be added behind
`EinkRefresh.describePanel()` if a device requires it.
