# Inkfiles

File manager for Android 4.4 (API 19) and newer. It shows local storage, WebDAV servers and SMB
shares in one list and copies files between them. The interface is designed for e-paper readers:
black and white, no animations, large touch targets, and an optional full-screen refresh to remove
ghosting.

Download: the APK (about 1.3 MB) is attached to the [latest release](../../releases/latest).

Version 1.1 is published as a debug build only (`inkfiles-debug.apk`, signed with the public Android
debug key). It does not install over 1.0: run *Export connections* first, then uninstall.

## Installation

1. Copy the APK to the device or download it there.
2. Allow installation from unknown sources and open the file.

Alternatively: `adb install -r inkfiles-debug.apk`.

A self-built APK is signed with a different key than the release. Android does not install one
over the other (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`); uninstall the app first.

### Previous name

Up to version 1.1 the app was called WebDAV Files (package `com.dsh.webdavfm`, APK
`webdav-filemanager-release.apk`). Inkfiles uses the package `com.dsh.inkfiles` and is installed
as a separate app; both can be installed at the same time. To move the saved servers: *Export
connections* in the old app, then *Import connections* in Inkfiles and choose the exported file
(`Download/WebDAV/webdav-connections.txt`). The old app can be uninstalled afterwards. The version numbering starts again at 1.0 for
Inkfiles.

## Features

### Browsing

- Start screen with all locations: internal storage, SD card, saved servers, and a storage gauge
  for the device.
- Path bar with the free space of the current volume, share or WebDAV quota.
- List or grid view, sorting by name, size, date or type, optional display of hidden files.
- Each entry has a checkbox for selection. Tapping the rest of the row opens the entry.

### Copying and moving

- *Copy* or *Move* puts the selection on a clipboard. Open the target folder and tap *Paste*.
- Transfers show a separate page with progress, transfer rate, remaining time and a *Cancel*
  button. Cancelling also works while a folder is still being read.
- Works between all locations: device, WebDAV and SMB in any direction. A cancelled upload
  leaves no partial file on the target.

### Files

- Text viewer and editor (saves back to the original location), image viewer with zoom.
- *Open with* passes a file to another app. On Android 7 and newer this uses the app's own
  read-only content provider, because file links are not allowed there.
- Rename, delete (including folders), new folder, new text file, create zip archive, details.

### WebDAV

- Nextcloud, ownCloud and other WebDAV servers, via `https://` or `http://`.
- HTTPS uses BouncyCastle instead of the Android TLS implementation, which does not support
  the cipher suites many current servers require. Self-signed certificates and TLS 1.0/1.1 can be
  allowed per server.
- Quota is shown as free space (RFC 4331).
- Supported methods: `PROPFIND`, `GET`, `PUT` (streamed), `MKCOL`, `DELETE`, `MOVE`. File names
  with non-ASCII characters are supported.

### SMB

- SMB 2 and SMB 3. The client requests SMB 3.1.1; the server can choose a lower version down to
  SMB1.
- Shares support the same functions as WebDAV folders.
- Without a share name, the list of shares on the server is shown.

### E-paper

- Monochrome interface, no animations, larger rows and buttons.
- *Settings > E-book reader > Flash the screen* refreshes the whole display after every folder
  change. *Refresh screen* in the overflow menu does this once.

The interface is in English. *About* in the overflow menu shows the version.

## Adding a server

Tap **Add server** in the location list, select **WebDAV** or **SMB share**, fill in the fields
and tap **Test**. The test connects to the server and shows the result (number of entries, SMB
version or error). Saving without a successful test requires confirmation. The same applies when
an existing connection is changed in address, user name, password, domain, SMB version or the
anonymous setting.

### WebDAV

| Field | Description |
|---|---|
| Server address | Full address of the folder including the path, e.g. `https://cloud.example.com/remote.php/dav/files/name`. `http://` is possible in a local network. |
| User name, password | Alternatively *Connect without a user name*. *Show password* displays the input. |
| Accept self-signed certificates | For servers with their own certificate, e.g. a NAS. |
| Use old TLS (1.0/1.1) | For old firmware only. The test enables this option automatically if the server accepts only the old protocols, and reports it. |
| Treat as read-only | Hides all functions that write. |

If the test fails, the message includes a report of the TLS negotiation. See
[docs/tls.md](docs/tls.md).

### SMB

| Field | Description |
|---|---|
| Server | Host name or IP address. A leading `smb://` or `\\` is removed. Paths, ports and the characters `# ? @` are rejected. |
| Share | Name of one share, without slashes. Empty: list the shares of the server. |
| Port | Empty: 445. |
| Domain or workgroup | Only if the server requires it. Without it, such a server reports a logon failure. |
| SMB version | Empty: automatic (recommended). Otherwise the highest version to offer: `SMB1`, `SMB202`, `SMB210`, `SMB300`, `SMB302` or `SMB311`. |
| User name, password | Alternatively *Connect without a user name* for guest access. |

Host names are resolved via DNS only. Android does not support NetBIOS name resolution. If a NAS
is only reachable by its NetBIOS name, enter its IP address.

## Exporting and importing connections

*Export connections* and *Import connections* in the overflow menu use the file
`Download/Inkfiles/inkfiles-connections.txt`. Export and import use the same format, so the file can be
edited or created by hand:

```
[connection]
name = cloud
url = https://cloud.example.com/remote.php/dav/files/name
username = name
password = secret

[connection]
name = books
type = smb
host = nas.example.com
share = books
username = reader
password = secret
```

| Field | Meaning | Default |
|---|---|---|
| `name` | Name in the location list | server name |
| `type` | `webdav` or `smb` | `webdav` |
| `url` | WebDAV address (required for WebDAV) | |
| `host` | SMB server (required for SMB) | |
| `share`, `port`, `domain`, `dialect` | SMB share, port, domain or workgroup, version | empty, 445, empty, automatic |
| `username`, `password`, `anonymous` | Login | empty, empty, `false` |
| `selfsigned`, `legacytls` | WebDAV certificate and TLS options | `false` |
| `readonly` | Hide functions that write | `false` |

Rules:

- Empty lines and lines starting with `#` are ignored.
- The value extends to the end of the line, so passwords may contain `=` and `#`.
- `true`, `yes`, `1` and `on` mean yes.
- Existing connections with the same address are updated, new ones are added.
- Lines that cannot be read are listed with their line number.

The file contains the passwords in plain text, as the app stores them internally.

## Limitations

- Passwords are stored unencrypted in the app's private storage. Android 4.4 provides no
  keystore-based encryption for apps. Android backup is disabled for the app.
- HTTPS certificates are checked against the device's trusted certificates and must name the
  server. To reach a server by an IP address its certificate does not list, enable *Accept
  self-signed certificates* for it, which turns off certificate checking for that server.
- Protocols: WebDAV and SMB only. No FTP, SFTP or OAuth logins.
- SMB transfers reach about 2 MB/s on the test device; this is the limit of its Wi-Fi.
- IPv6 addresses cannot be entered as SMB server.
- Each WebDAV request uses a new connection (no keep-alive).
- Copies from WebDAV to WebDAV (same or different server) are buffered in memory and fail for
  files larger than 48 MB, or less on a device with little memory. Moves within one server are
  done by the server. All other combinations are streamed without a size limit.
- Zip archives can be created but not opened.
- Tested on one Android 4.4 device only. With target API 19, newer Android versions run the app
  in compatibility mode; this has not been tested.
- The screen refresh is a normal full-screen redraw, not a call to the display driver. It works
  independently of the device manufacturer, but has no effect on a display that does not react
  to full redraws.

## Building

Windows, without Gradle:

```bat
bootstrap\fetch-jdk.cmd
bootstrap\fetch-sdk-manual.cmd "platforms;android-19 platforms;android-23 build-tools;33.0.2 platform-tools"
build-app.cmd
run-tests.cmd
```

Requirements: Node.js in `PATH` and BouncyCastle 1.60 in `tools\bc\`. `build-app.cmd` creates a
debug APK in `dist\`. `build-app.cmd release` requires a separate signing key. Details are in
[docs/building.md](docs/building.md).

## Documentation

| File | Content |
|---|---|
| [docs/building.md](docs/building.md) | Toolchain, build process, release checks, signing, version number, source layout |
| [docs/testing.md](docs/testing.md) | Test suite, device tests, checklist for a new device |
| [docs/tls.md](docs/tls.md) | HTTPS implementation, TLS on Android 4.4, connection diagnostics |
| [docs/interface.md](docs/interface.md) | User interface for e-paper displays, screen refresh |
| [docs/website.md](docs/website.md) | Website in `site/` |
| [third_party/README.md](third_party/README.md) | Changes to the SMB library for Android |

## Credits

Made by mogeldev.

Included libraries:

- BouncyCastle 1.60 (TLS)
- jcifs-ng 2.1.10, reduced for Android (SMB, LGPL 2.1, source code in `third_party/`)
- slf4j 1.7.36 (MIT, logging for jcifs-ng)
