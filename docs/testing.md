# Testing

```bat
run-tests.cmd
```

The test suite (`tests/MiniDavTest.java`, `tests/SocketTransport.java`) compiles the Java code
without Android dependencies (`dav`, `core`, `fs`, `data`) with a JDK. The WebDAV tests run against
a WebDAV server based on `com.sun.net.httpserver`.

## Coverage

| Area | Tests |
|---|---|
| Parsing | `multistatus`, namespace prefixes, href decoding, date formats, status lines |
| Paths | path building, percent-encoding in both directions |
| WebDAV methods | OPTIONS, PROPFIND, GET, PUT, HEAD, MKCOL, MOVE, COPY, DELETE; 401, 404, unreachable host, quota |
| TLS fallback | a failed handshake is repeated with TLS 1.0 settings and the switch is reported (simulated through the transport factory, because no TLS 1.0-only server is available) |
| Transfers | 300 KB upload and download with byte comparison, chunked upload of unknown length, cancellation |
| Folders | recursive MKCOL, MOVE on the same server, recursive delete |
| Local file system | listing, hidden files, rename validation, root cannot be deleted |
| Between back ends | copy and move in all directions, unique names, zip creation |
| Large files | a 9 MB resource generated as a stream; the test only passes if `FileOps.copy` streams instead of buffering, and every byte is checked |
| Connection file | round trip through `ConnectionFile.write` and `read` with all fields, including a password with `=` and `#`; a three-line file with defaults; CRLF and byte order mark; missing address, unknown field and invalid yes/no value are reported with line number |
| SMB without server | conversion of share-relative paths to SMB paths, including the trailing separator for deep paths; offered dialect; cleaning and validation of server and share input; a closed share does not reconnect; SMB connections in the connection file and the address reported by the back end |
| AES-CMAC | RFC 4493 test vectors (used for SMB3 signing) |

`DavClient` uses a `Transport` interface: `HttpUrlTransport` (`HttpURLConnection`) on the device,
`SocketTransport` (sockets) in the tests. The desktop `HttpURLConnection` does not support methods
such as `PROPFIND` and `MKCOL`, so the protocol layer could not be tested without this interface.

Not covered by the test suite: the activities (require Android) and all functions that require
an SMB server (listing, transfers, deleting folders, path cache). These are covered by the
checklist below.

## Streaming transfers

A file system can implement `FileSystem.StreamTarget`. `FileOps.copy` then lets the target read
the data from the source directly instead of using `openInput`. `LocalFileSystem` and
`SmbFileSystem` implement this interface; copies to local storage or to an SMB share are written
in blocks without loading the file into memory.

`WebDavFileSystem.openInput` must return an `InputStream` that the caller reads at its own pace.
It therefore buffers the file, limited by `DavClient.MAX_FILE_BODY` (48 MB). Before
`StreamTarget` existed, copying a 157 MB PDF to local storage stopped at 8 MB with an error message
about listings.

Current state:

- Copies where source and target are both WebDAV (same or different server) are buffered and
  fail for files larger than 48 MB.
- Copies to WebDAV from local storage or SMB use the stream of the source (`FileInputStream`,
  `SmbFileInputStream`); `WebDavFileSystem.writeFile` sends it with a chunked PUT.

## Device tests

Target device: e-paper reader with Android 4.4, 1404x1872 pixels.

WebDAV, 2026-09-16:

- A PDF of 164,769,938 bytes was copied from the server to internal storage; the copy has the
  same size.
- A file was copied from a WebDAV folder to `/sdcard/Books` (357,144 bytes).
- A folder copy was cancelled during the folder walk; it stopped 6 seconds after *CANCEL* and
  left no partial file.
- A local file was deleted via the selection bar and shown in the result bar.

SMB, against a WD My Cloud:

- browsed three levels deep over SMB3;
- a 1.1 GB file read with its first bytes checked;
- a folder created, written to, renamed and deleted;
- about 2 MB/s. Reads with 64 KB and 1 MB blocks have the same speed, so the limit is the Wi-Fi
  of the device.

The SMB library adds about 2.6 MB to the dex file and about 250 KB to the compressed APK.

Not yet tested on the device: the SMB changes made after this test (deleting folders, path
cache, closing connections). Items 11 and 12 of the checklist cover them.

Not tested at all: Android 6 (API 23) and newer. The app has only run on one Android 4.4 device.
Other verification is static: compilation against the Android API, dex for min-api 19, dex version
035, v1 and v2 signatures, and the JVM tests.

## Checklist for a new device

1. The app starts with the location list. Open a location, open a folder, go back.
2. Long-press a file (or tap its checkbox): the header shows `1 / n`. *More > Details* shows the
   correct size and date.
3. Tap a checkbox, *Copy*: the paste bar appears. Open the target folder, *Paste*: the transfer
   page runs and the result bar shows the file name and target.
4. Create a new text file, enter text, save: the file appears in the list and opens with the text.
5. Add a WebDAV server and tap *Test*: "Connection works" and the number of entries. Save.
6. Open the server, open a text file, edit and save it, refresh, check the change (e.g. in the web
   interface of the server).
7. Upload a file to a server folder, download it again, compare the sizes.
8. Rename, move (paste into another folder) and delete a file on the server.
9. Repeat these operations on local storage, then copy a local folder to the server.
10. Add an SMB connection with server, share, user name and password and tap *Test*: address,
    offered SMB version and number of entries. Save. With an empty share, the list of shares
    appears.
11. Open the share two or three levels deep. Copy a file to local storage, upload one, rename and
    delete it. The path bar shows the badge **SMB**.
12. Copy a local folder with several files into a new folder on the share, then delete that
    folder. If possible, repeat on a server with SMB1 only.
13. Switch to grid view and back; the setting is kept.
14. Export the connections, edit the file (add a server, remove a field, misspell a yes/no value),
    import it: the new server is added, the changed one updated, the invalid line reported with
    its number.
15. *About* in the overflow menu shows the credit and the version.
16. Open each type of dialog (overflow menu, delete confirmation, *About*, *New folder*): each has a
    black frame and thin separator lines.
