# TLS and connection diagnostics

This document describes the HTTPS implementation, the TLS behaviour of Android 4.4, and the tools
for analysing failed connections.

## HTTPS implementation

HTTPS uses the TLS client of BouncyCastle instead of the platform implementation:

- `BcTlsClient` offers the cipher suites, sends SNI and validates the certificate chain against
  the trust anchors of the device. The certificate must also list the host name or IP address
  (`HostNames`).
- `BcTlsTransport` implements HTTP/1.1 over this connection: streamed request bodies, responses
  with `Content-Length`, chunked transfer encoding and gzip.
- Plain `http://` uses `HttpUrlTransport` (`HttpURLConnection`).

### Reason

Measurements on the target device against the test server:

| | TLS library of the ROM | Server accepts |
|---|---|---|
| ECDHE-ECDSA-GCM | not offered | yes (only these suites) |
| ECDHE-ECDSA-CBC | offered | no |
| SNI in the ClientHello | only after the app set the host name itself | required |

Client and server had no common cipher suite, so every handshake ended with `handshake_failure`.
A probe over a plain socket from the same device received a ServerHello, which confirmed that the
address, DNS and network were working.

The Java API of the ROM reports more capabilities than the TLS library sends: it lists 57 cipher
suites and four protocol versions, while the actual ClientHello contained 23 suites. For this
reason the diagnostics record the transmitted bytes instead of the values reported by the API.

`tools\run-bc-tls-check.cmd <url>` runs the shipped transport on a desktop JVM against a server and
prints protocol, cipher suite and certificate.

### Response size limits

Responses that are parsed (listings, quota) are read completely up to a limit of 8 MB
(`DavClient.MAX_PARSED_BODY`). Larger responses are reported as too large instead of being passed
to the parser incomplete. An earlier version used the 64 KB limit for error pages for all
responses; larger listings were cut off and the parser error suggested a wrong address.
`tests\MiniDavTest.java` tests a listing of about 175 KB.

### Network access and the UI thread

All operations of a remote file system run outside the UI thread:

- The quota query (a PROPFIND) runs in the listing task. It previously ran in `onPostExecute`,
  which caused a `NetworkOnMainThreadException`.
- `SmbFileSystem` creates the jcifs client on first use, not in the constructor. jcifs resolves
  the host name of the device during initialisation, which is network access. The constructor is
  called on the UI thread when a share is opened from the location list.

### Reduced BouncyCastle jar

`tools\strip-bc.cmd` removes the packages `jce`, `jcajce`, `x509` and `pqc`, which the TLS client
does not use. This halves the size of the dex file. On Dalvik a class that references a removed
class fails verification when it is loaded, even if the reference is never executed. The desktop
JVM does not detect this, because it resolves references lazily. `tools\check-bc-strip.mjs`
therefore checks the constant pools of all remaining classes for references to removed packages.

## Platform TLS (SslCompat)

`SslCompat` configures the platform TLS implementation. It is used for diagnostics and by
`tools\TlsPlanCheck.java`, not for HTTPS requests.

Android 4.4 enables either TLS 1.2 or TLS 1.0 on a socket, not both, and the default
configuration does not include TLS 1.2. `SslCompat` therefore uses fixed protocol sets:

| Mode | Offers | Use |
|---|---|---|
| `TLS12` (default) | TLS 1.2 only, all usable cipher suites | current servers |
| `MODERN` | TLS 1.2, 1.1, 1.0 | servers without TLS 1.2 |
| `LEGACY` | additionally SSL 3.0 and all suites including RC4/3DES | old firmware |

### Why fixed protocol sets

If a socket may negotiate freely, OpenSSL uses its `SSLv23` compatibility path. There,
`ssl23_get_server_hello()` evaluates the record version of the server response, not its content.
If the version does not match an enabled protocol, OpenSSL reports
`SSL23_GET_SERVER_HELLO: unsupported protocol` and discards the actual alert of the server:

```c
/* openssl/ssl/s23_clnt.c */
else if ((p[2] == TLS1_2_VERSION_MINOR) && !(s->options & SSL_OP_NO_TLSv1_2)) { ... }
else { SSLerr(SSL_F_SSL23_GET_SERVER_HELLO, SSL_R_UNSUPPORTED_PROTOCOL); }
```

### SNI

`SNIHostName` and `SSLParameters.setServerNames` exist from API 24. On the target ROM, passing the
host name to the socket was not sufficient either; the ClientHello contained no `server_name`
extension, and reverse proxies that route by name answer such a ClientHello with a fatal alert.
`SslCompat` tries three methods and uses the first that works:

1. the platform API, if available (in a separate class, so API 19 does not load the missing
   classes);
2. the `hostname` field of the socket via reflection;
3. the native SNI setter of the platform.

BouncyCastle sends SNI itself, so this only affects the platform implementation.

### Diagnostic report

`BcTlsTransport` records protocol, cipher suite, server certificate and verification result
of each HTTPS connection. The connection test shows this information together with the
capabilities of the device:

```
Connection works
Root contains 12 items (12 folders, 0 files)
WebDAV class: 1, 2

What this device negotiated:
URL tested: https://cloud.example.com/remote.php/dav/files/user
Host sent as SNI: cloud.example.com
Transport: https, TLS 1.2 only
TLS: TLSv1.2 with TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256
Certificate: CN=cloud.example.com issued by CN=R11, O=Let's Encrypt, valid until ...
Certificate trusted by this device: yes
This device can offer: TLSv1.3/TLSv1.2/TLSv1.1/TLSv1/SSLv3, 31 suites, explicit SNI yes
```

If the connection fails, the error message contains:

- one line per handshake attempt with the offered configuration and the response;
- a probe over a plain socket with a separately built ClientHello and the first bytes of the
  response. An HTTP response indicates a captive portal or a blocking device on the network; a TLS
  alert is shown with its number;
- the ClientHello built by the device, recorded locally over loopback (nothing is sent to the
  server), and the socket creation path used by the HTTP stack. The report states whether the
  ClientHello has SSLv2 format or contains no SNI name.

The complete report is also written to logcat with the tag `Inkfiles`:

```bat
adb logcat -d -s Inkfiles
```

### Errors during class loading

AsyncTask converts an uncaught `Error` (for example `NoClassDefFoundError`, `VerifyError`,
`NoSuchMethodError`) into a `RuntimeException` on the worker thread, which ends the process
without a message. `BackgroundTask` catches `Throwable`, logs it with the stack trace and shows it
as an error message.

## If the handshake fails

Error messages in the dialog come from the device or the server. Solutions, in order of
preference:

1. Update the firmware or TLS library of the server.
2. Terminate TLS in a current reverse proxy (nginx, Caddy, Traefik) in front of the server and
   connect the app to the proxy. If the proxy serves several host names, SNI must be supported.
3. Use `http://` if the server is only reachable in the local network.

For servers that only support TLS 1.0/1.1, the option *Use old TLS (1.0/1.1)* enables these
protocols for the connection. The connection test enables it automatically if only the old
protocols work.

## Diagnostic tools

The tools require Node.js and the JDK.

### 1. Reachability and TLS support of the server

```bat
node tools\probe-webdav.mjs https://cloud.example.com/remote.php/dav/files/user
node tools\probe-webdav.mjs https://host/path -u user -p password     :: also checks the login
```

The script tests five TLS profiles, lists the TLS 1.2 cipher suites and curves the server accepts,
and sends an unauthenticated `PROPFIND`. This is the normal WebDAV challenge and does not count as
a failed login. The response is classified as WebDAV, WebDAV with authentication, plain web
server, wrong path or failed handshake. Credentials are not printed.

### 2. Shipped TLS client against the server

```bat
tools\run-bc-tls-check.cmd https://cloud.example.com/remote.php/dav/files/user
```

Compiles `BcTlsTransport` and `BcTlsClient` and runs OPTIONS and PROPFIND. Prints protocol, cipher
suite and certificate. A `401` response counts as success (the handshake completed). With
`DAV_USER` and `DAV_PASSWORD` set, upload, download, move and delete are tested as well.

### 3. SslCompat against the server

```bat
tools\run-tls-plan-check.cmd cloud.example.com 443
```

Compiles `SslCompat` for the desktop JVM and runs all three modes. Prints protocol, cipher suite,
certificate, the offered configuration and the capability line of the dialog. The desktop TLS
provider differs from the one in Android 4.4. A successful test shows that the configuration of
the app is correct; it does not show that the device can connect.

### 4. ClientHello of the device

```bat
node tools\tls-inspect.mjs 8443
```

The script prints the local network addresses. Add one as WebDAV server in the app
(`https://<ip>:8443/`) and tap **Test**. The script prints the protocol versions, cipher suites,
curves, signature algorithms and extensions offered by the device. The handshake fails because no
certificate is presented; the error in the app is expected.

If the output shows an **SSLv2-format ClientHello**, no SNI host name was set. OpenSSL only uses
this format in that case, current servers do not accept it, and the device reports the rejection
as "unsupported protocol". The solution is to pass the host name to the socket, not to change
cipher suites.

## Server behaviour with Android 4.4 ClientHellos

`node tools\tls-emulate.mjs <host>` sends ClientHellos as built by Android 4.4, prints the raw
response and the error that the device would report. Results against Caddy with an ECDSA
certificate and a strict configuration:

| ClientHello | Server response | Reported by Android 4.4 |
|---|---|---|
| TLS 1.0-1.2, ECDSA-GCM included, SNI set | ServerHello, TLS 1.2, `ECDHE-ECDSA-AES128-GCM-SHA256` | works |
| as above, without GCM suites | alert 40 `handshake_failure`, TLS 1.2 record | `sslv3 alert handshake_failure` |
| as above, without SNI | alert 80 `internal_error`, TLS 1.2 record | `sslv3 alert internal_error` |
| TLS 1.0 only, or SSLv2 format | alert 70 `protocol_version`, TLS 1.0 record | `sslv3 alert protocol_version` |
| SHA-1 signature algorithms only | ServerHello, TLS 1.2 | works (Go ignores SHA-1 instead of rejecting) |

Results:

- A current server accepts the configuration Android 4.4 can offer.
- A ClientHello without SNI is rejected.
- "unsupported protocol" only occurs if the record version of the response does not match an
  enabled protocol. This indicates a problem on the client side.
