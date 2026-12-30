# Inkfiles

[![Build Status](../../actions/workflows/build.yml/badge.svg)](../../actions/workflows/build.yml)

File manager for Android 4.4 (API 19) and newer, designed for e-paper readers. It copies files
between local storage, WebDAV servers and SMB shares.

## Install

Get the APK (about 1.3 MB) from the [latest release](../../releases/latest), allow installation from
unknown sources and open it, or run `adb install -r inkfiles-debug.apk`.

Version 1.1 is a debug build only, signed with the public Android debug key. Android does not
install an APK over one signed with a different key (this also applies to self-built APKs): run
*Export connections*, uninstall, install, then *Import connections*.

Coming from **WebDAV Files** (the old name): Inkfiles installs as a separate app. Export the
connections there, then import `Download/WebDAV/webdav-connections.txt` in Inkfiles.

## Features

- Internal storage, SD card and saved servers on one start screen, with free space.
- List or grid view, sorting by name, size, date or type, hidden files.
- Copy and move in any direction, with progress, speed, remaining time and cancel.
- Rename, delete, new folder, new text file, zip (create only), details.
- Text viewer and editor, image viewer with zoom, *Open with* another app.
- **WebDAV** (Nextcloud, ownCloud and others) over `https://` or `http://`, with quota. HTTPS uses
  BouncyCastle, because Android 4.4 lacks the cipher suites many servers require.
- **SMB** 1 to 3.1.1. Without a share name, the server's shares are listed.
- **E-paper:** black and white, no animations, large touch targets, optional screen flash after
  folder changes (*Settings > E-book reader*) or on demand (*Refresh screen*).
- English interface.

## Adding a server

Tap **Add server**, choose **WebDAV** or **SMB share**, fill in the fields and tap **Test**. Saving
without a successful test asks for confirmation.

| WebDAV field | Description |
|---|---|
| Server address | Full folder address, e.g. `https://cloud.example.com/remote.php/dav/files/name` |
| User name, password | Or *Connect without a user name* |
| Accept self-signed certificates | For your own certificate, e.g. a NAS. Turns off certificate checks for this server |
| Use old TLS (1.0/1.1) | Old firmware only; the test enables it if needed |
| Treat as read-only | Disables all writing |

A failed test includes a TLS report, see [docs/tls.md](docs/tls.md).

| SMB field | Description |
|---|---|
| Server | Host name or IP address (no path, port or `# ? @`; no IPv6) |
| Share | One share name; empty lists all shares |
| Port | Empty: 445 |
| Domain or workgroup | Only if the server requires it |
| SMB version | Empty: automatic. Otherwise the highest to offer: `SMB1`, `SMB202`, `SMB210`, `SMB300`, `SMB302`, `SMB311` |
| User name, password | Or *Connect without a user name* (guest) |

Names are resolved by DNS only, not NetBIOS. Use the IP address if a name is not found.

## Export and import

The overflow menu reads and writes `Download/Inkfiles/inkfiles-connections.txt`, which you can also
edit by hand. **It holds passwords in plain text.**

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

Other keys: `port`, `domain`, `dialect` (SMB), `selfsigned`, `legacytls` (WebDAV), `anonymous`,
`readonly`. `type` defaults to `webdav`; yes is `true`, `yes`, `1` or `on`. Lines starting with `#`
are ignored, and a value runs to the end of its line. Import updates connections with the same
address, adds new ones and lists lines it cannot read.

## Limitations

- Passwords are stored unencrypted in the app's private storage (Android backup is disabled).
- HTTPS certificates must be trusted by the device and name the server.
- No FTP, SFTP or OAuth.
- WebDAV to WebDAV copies are buffered in memory: 48 MB at most, less on low-memory devices. Moves
  within one server are not affected.
- Each WebDAV request uses a new connection.
- SMB reaches about 2 MB/s on the test device (its Wi-Fi limit).
- Tested on one Android 4.4 device only; newer versions (compatibility mode) are untested.
- The screen flash is a normal redraw, so some displays do not react to it.

## Building

Windows, without Gradle. Needs Node.js in `PATH` and BouncyCastle 1.60 in `tools\bc\`.

```bat
bootstrap\fetch-jdk.cmd
bootstrap\fetch-sdk-manual.cmd "platforms;android-19 platforms;android-23 build-tools;33.0.2 platform-tools"
build-app.cmd
run-tests.cmd
```

This creates a debug APK in `dist\`; `build-app.cmd release` needs a signing key.

## Documentation

- [Building](docs/building.md): toolchain, signing, version number, source layout
- [Testing](docs/testing.md): test suite and device checklist
- [TLS](docs/tls.md): HTTPS and connection diagnostics
- [Interface](docs/interface.md): e-paper design
- [Website](docs/website.md): the site in `site/`
- [SMB library changes](third_party/README.md)

## Credits

Made by mogeldev. Includes BouncyCastle 1.60 (TLS), jcifs-ng 2.1.10 reduced for Android (LGPL 2.1,
source in `third_party/`) and slf4j 1.7.36 (MIT).

## License

The code written for this project is under the [MIT License](LICENSE). The third-party code keeps its own
license: jcifs-ng in `third_party/jcifs-ng/` stays under the [LGPL 2.1](third_party/jcifs-ng/LICENSE),
including the changes made to it here. BouncyCastle and slf4j also stay under their own licenses.
