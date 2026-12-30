# Building and releasing

There are two ways to build the app. Both work offline after the toolchain has been downloaded
once.

## 1. Without Gradle

The published APKs are built this way.

```bat
bootstrap\fetch-jdk.cmd                  :: Temurin JDK 17 (d8 from build-tools 33 requires JDK <= 17)
bootstrap\fetch-sdk-manual.cmd "platforms;android-19 platforms;android-23 build-tools;33.0.2 platform-tools"

build-app.cmd                            :: debug APK  -> dist\inkfiles-debug.apk
build-app.cmd release                    :: minified APK, signed with a separate key (see below)
run-tests.cmd                            :: JVM test suite
```

### Requirements

| Requirement | Notes |
|---|---|
| Node.js in `PATH` | Used by the bootstrap downloads (`bootstrap/codeload.mjs`) and by three build steps: icon generation, APK verification, release check. The downloads use Node because TLS via Windows schannel did not work in the original build environment. |
| Android platforms 19 and 23, build-tools 33.0.2 | `fetch-sdk-manual.cmd` without arguments only fetches platform 19, build-tools and platform-tools. The app does not compile against platform 19 alone (see below). |
| BouncyCastle 1.60 | `tools\bc\bcprov-jdk15on-1.60.jar` from Maven Central (`org.bouncycastle:bcprov-jdk15on:1.60`). Not downloaded by any script. `tools\strip-bc.cmd` creates the reduced `bcprov-tls-1.60.jar`; the build and the tests run it if the file is missing. |
| SMB library | `tools\build-jcifs.cmd` compiles `third_party\jcifs-ng\src` to `tools\jcifs\jcifs-ng-android.jar`. The build and the tests run it if the file is missing. |

### Download verification

- Server certificates are verified.
- SDK archives are checked against the SHA-1 checksums in Google's package manifest.
- The JDK is checked against the SHA-256 checksum published by Adoptium
  (`bootstrap/fetch-jdk.mjs`).
- Files that do not match are deleted.

Behind a proxy that intercepts TLS, set `NODE_EXTRA_CA_CERTS` to the CA certificate of the proxy.

### Build steps

`build-app.cmd` runs:

1. `tools/make-icons.mjs` (icon PNGs)
2. `aapt2 compile`, `aapt2 link`
3. `javac --release 8`, classpath `platforms/android-23/android.jar`
4. `d8 --min-api 19`
5. packaging, `zipalign`, `apksigner`
6. `tools/verify-apk.mjs`: checks manifest, dex version, class list, resources, and that no type
   in the dex is missing from API 19
7. `tools/check-release.mjs` (see [Release check](#release-check))

Besides `android.jar` the classpath contains three jars: the reduced BouncyCastle, the SMB library
and slf4j (used by the SMB library for logging). All three are passed to `d8` and to
`tools/verify-apk.mjs`, so the API 19 check treats their classes as part of the app.

### Notes

- The build compiles against API 23 but sets `minSdkVersion` and `targetSdkVersion` to 19,
  because the runtime permission API is not in the API 19 jar. `javac` checks `java.*` and
  `javax.*` against the Java 8 API of the JDK and therefore accepts calls that only exist on
  newer Android versions. `javax.net.ssl.SNIHostName` and `String.join` were used in the code
  before the API 19 check in `verify-apk.mjs` existed.
- `d8` and `aapt2` are called directly from build-tools 33.0.2 (`java -cp d8.jar`). `d8.bat`
  passes `-Djava.ext.dirs`, which JDK 17 no longer supports.

## 2. With Gradle or Android Studio

The repository is also a Gradle project (`build.gradle`, `settings.gradle`, `app/build.gradle`,
`app/proguard-rules.pro`). Open the folder in Android Studio, or run:

```bat
gradle wrapper --gradle-version 7.5
gradlew assembleDebug
```

AGP 7.4.2 with Gradle 7.5 is the last combination that accepts `minSdk 19`. This build needs
network access for the AGP artifacts; the published APKs are built without Gradle.

## Releasing

### Release check

`tools/check-release.mjs` is the last step of `build-app.cmd`. It checks the source tree and the
APK (`classes.dex`, `resources.arsc`, `AndroidManifest.xml`) and fails on:

| Rule | Detects |
|---|---|
| Server address | `http(s)://host` with a host that is not an allowed placeholder |
| IP address | all except `127.0.0.1` and `0.0.0.0` |
| E-mail address | real addresses; documentation domains such as `user@example.com` are allowed |
| Home directory | `C:\Users\<name>\...`, `/home/<name>`, `/Users/<name>` |
| UI text | `\uXXXX` escapes and non-ASCII characters in layouts, menus and default strings |

Allowed hosts: XML namespaces, documentation domains from RFC 2606 (`example.com` etc.), the
placeholders `host` and `server`, the download hosts of the bootstrap scripts, some library
websites, and loopback. All other hosts count as private. The rules contain no concrete private
names, because the checker itself would then contain them. For the same reason the documentation
links to this repository only with relative links.

Consequences for the tools:

- Diagnostic scripts require the URL or host as an argument and have no default address.
- Binary files are only checked for `http(s)://`. Digit sequences in a dex file that look like IP
  addresses are ASN.1 object identifiers.

`.gitignore` excludes `tools/jdk17`, `tools/android-sdk`, `tools/downloads`, `tools/bc/*.jar`,
`tools/jcifs/*.jar`, `build/`, `dist/` and `keystore/` (about 1.3 GB in total). A new clone
recreates them with the scripts in `bootstrap/`.

### Signing key

```bat
tools\make-release-key.cmd        :: once; back up the files afterwards
build-app.cmd release
```

- The debug APK is always signed with the Android debug key.
- `build-app.cmd release` stops with an error if `keystore/release.properties` is missing. It
  does not fall back to the debug key, because that key is public and would allow anyone to sign
  updates for this package name. `app/build.gradle` leaves the release variant unsigned in this
  case.
- The generated key is 4096-bit RSA. Its password is stored in `keystore/release.properties` next
  to the keystore. Both build methods read this file.
- Keep a copy of `keystore/` in a safe place. Android only accepts updates signed with the same
  key; without it, installed copies cannot be updated.
- Debug and release use different keys. `adb install -r` of a release APK over a debug
  installation fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`.

### Version number

The version is defined in two places, which must be changed together:

- `android:versionCode` and `android:versionName` in `app/src/main/AndroidManifest.xml`
- `--version-code` and `--version-name` in `build-app.cmd`

`aapt2` uses the values from the command line. If only `build-app.cmd` is changed, the APK still
installs, but the *About* screen, which reads the version from the package, can differ from the
manifest.

Version 1.1.1 has `versionCode 3` and the tag `v1.1.1`; the release APK is attached to the GitHub
release of that tag.

## Source layout

```
app/src/main/java/com/dsh/inkfiles/
  dav/        DavClient (HTTP methods), Transport interface, DavParser, PathUtil, SslCompat,
              TlsProbe, BcTlsTransport + BcTlsClient (HTTPS via BouncyCastle), Base64
  core/       FileOps (recursive copy/move/delete), ZipUtil, Format, JvmNames, MimeUtil, Compat
  fs/         FileSystem interface, Entry, LocalFileSystem, WebDavFileSystem, SmbFileSystem,
              TransferListener
  data/       ServerConfig, ServerStore (JSON in SharedPreferences), ConnectionFile (export and
              import file)
  android/    HttpUrlTransport, BackgroundTask, TransferTask, FileListAdapter, HomeAdapter,
              CrumbBar (path bar), TransferPanel (transfer page), StorageGaugeView (storage
              gauge), AppDialogs (dialog styling), EinkRefresh (screen refresh), StorageUtil,
              FileSystems, ZoomImageView
  *.java      MainActivity, ConnectActivity, ServersActivity, ViewerActivity,
              SettingsActivity, FilesProvider, InkfilesApp
app/src/main/res/       layouts, menu, values (English only); icon PNGs are generated
docs/                   developer documentation
tools/                  make-icons.mjs (icon generation), verify-apk.mjs (APK check),
                        check-release.mjs (release check), make-release-key.cmd,
                        probe-webdav.mjs, dav-e2e.mjs, tls-inspect.mjs, tls-emulate.mjs,
                        TlsPlanCheck.java + run-tls-plan-check.cmd,
                        BcTlsCheck.java + run-bc-tls-check.cmd,
                        strings.mjs, strings-around.mjs, odex-dex.mjs, dex-unoptimize.mjs
                        (reading ROM .odex and .so files),
                        EpdProbe.java + run-epd-probe.cmd (lists the e-ink classes of the ROM,
                        which are not in android.jar),
                        site-lint.mjs, site-check.mjs, site-measure.mjs + check-site.cmd
                        (website checks),
                        build-jcifs.cmd + check-jcifs.mjs (build and check the SMB library),
                        strip-bc.cmd + check-bc-strip.mjs (reduce and check BouncyCastle)
tools/bc/               bcprov-jdk15on-1.60.jar (original) and bcprov-tls-1.60.jar (reduced)
tools/jcifs/            jcifs-ng-android.jar (built by tools\build-jcifs.cmd)
third_party/            jcifs-ng 2.1.10, reduced and adapted for Android (LGPL 2.1, source
                        included), and slf4j (MIT). Changes are listed in third_party\README.md
site/                   website (see website.md)
bootstrap/              scripts for downloading JDK and SDK
tests/                  JVM test suite (see testing.md)
build-app.cmd           build without Gradle
run-tests.cmd           runs the test suite
```
