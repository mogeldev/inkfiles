# Third-party code

Two things live here that this project did not write. Neither is a build product, so unlike the
toolchain downloads in `tools/` they are committed.

## jcifs-ng — the SMB client

`jcifs-ng/src` is [jcifs-ng](https://github.com/agno3/jcifs-ng) 2.1.10
(`eu.agno3.jcifs:jcifs-ng:2.1.10`), the maintained pure-Java SMB client. It is **modified** to
run on Android 4.4 (API 19).

**Licence: LGPL 2.1** — see `jcifs-ng/LICENSE`. This tree is a modified version of the library,
and the LGPL requires the modified source to be available to anyone who receives a binary built
from it. This directory is that source. The upstream author is Michael B. Allen and the
jcifs-ng maintainers; this project only removed the parts Android cannot run and moved four
call sites onto the BouncyCastle build the app already carries.

### Why it cannot be used as published

jcifs-ng targets Java 7 SE, and Android 4.4 is not Java 7 SE. It also expects
BouncyCastle 1.76, while this app ships 1.60 for its TLS client:

| Referenced by jcifs-ng | On the device |
| --- | --- |
| `javax.servlet.*` | absent — the HTTP servlet helpers, which a file manager never uses |
| `javax.security.auth.login.*`, `javax.security.auth.kerberos.*` | absent |
| `org.ietf.jgss.*` | absent |
| `java.nio.channels.Asynchronous*` | absent on every Android release, not just this one |
| `org.bouncycastle.jce.provider.BouncyCastleProvider` | not in the stripped BouncyCastle this app ships |
| `ASN1OutputStream.create`, `ASN1TaggedObject.getTagClass`/`getBaseObject`, the four-argument `DERTaggedObject` | all added after BouncyCastle 1.60 |
| `java.time.Instant`, `java.util.function.*` | absent (jcifs-ng 3.x needs these; 2.1.10 does not) |

Note what is *not* in that list: `javax.security.auth.Subject`, `CallbackHandler` and
`PasswordCallback` are all present on the ROM, so the NTLM path was never the problem. Only the
Kerberos path was.

### Deleted

These 18 classes are the only ones that touch the absent types, and nothing else in the tree
refers to them — after deleting them the fork compiles, which is itself the proof:

- `jcifs/http`, `jcifs/https` — the servlet helpers
- `jcifs/pac` — Kerberos PAC data structures
- `jcifs/smb/JAASAuthenticator.java`, `Kerb5Authenticator.java`, `Kerb5Context.java`,
  `StaticJAASConfiguration.java` — the Kerberos authenticator

### Modified

1. **`jcifs/util/Crypto.java`** — `getMD4()` returns the new `Md4MessageDigest` instead of asking
   a JCE provider, and `getProvider()` returns the new `AesCmacProvider` instead of a
   `BouncyCastleProvider`. Two different gaps, and it is worth keeping them apart: NTLM needs
   MD4, which no Android release provides, while SMB3 signs with AES-CMAC, which no Android
   provider carries. Both used to come from BouncyCastle's *provider*, which lives in the package
   this app strips.
2. **`jcifs/util/Md4MessageDigest.java`** *(new)* — MD4 as a `java.security.MessageDigest` over
   `org.bouncycastle.crypto.digests.MD4Digest`, which the bundled BouncyCastle already contains.
   Constructed directly rather than through `MessageDigest.getInstance`, which would only lead
   back to a provider that does not exist here.
3. **`jcifs/util/AesCmacProvider.java`**, **`jcifs/util/AesCmacSpi.java`** *(new)* — exactly one
   JCE service, `Mac.AESCMAC`, over `org.bouncycastle.crypto.macs.CMac` with a 128-bit MAC.
   Supplying the single service is far cheaper than pulling the whole stripped provider back in.
   The key is re-applied rather than trusting `CMac.reset()` to restore it, because jcifs signs
   message after message with no `init` in between and relies on `doFinal` leaving the Mac ready,
   as the platform's own implementations do.
4. **`jcifs/spnego/NegTokenInit.java`** — the `[APPLICATION 0] IMPLICIT` wrapper is written with
   `DERApplicationSpecific(false, 0, …)` and read back with
   `ASN1ApplicationSpecific.getObject(BERTags.SEQUENCE)`. BouncyCastle 1.60 spells an
   application-tagged object as `DERApplicationSpecific` rather than an application-class
   `DERTaggedObject`, and keeps no tag class on a tagged object, so there is no `getBaseObject()`.
5. **`jcifs/spnego/NegTokenTarg.java`**, **`jcifs/smb/SpnegoContext.java`** — `new
   DEROutputStream(out)` in place of the later `ASN1OutputStream.create(out, ASN1Encoding.DER)`.

BouncyCastle is deliberately **not** upgraded to 1.76. The app's TLS client is written against
1.60, and two versions of `org.bouncycastle.*` cannot coexist in one dex — the second copy would
silently satisfy some references and break others.

The first attempt at item 1 made `getProvider()` throw instead of returning one, on the reasoning
that MD4 was the only caller. That was wrong, and only a real server could show it: the SMB3
session got as far as signing and then died with `CIFSUnsupportedCryptoException`, because
`Smb2SigningDigest` asks the provider for `AESCMAC`. Everything up to that point - negotiation
included - had already succeeded, so it would have looked like a server fault.

### How this was verified

Everything below was measured, not assumed:

- compiles with `javac --release 8` against `platforms/android-23/android.jar` — 442 classes
- the build's own API-19 type guard (`tools/verify-apk.mjs`) reports **nothing** missing
- the SMB entry points are loaded and linked on the device itself via `app_process`, which is
  where a Dalvik `VerifyError` would surface rather than on a user's first tap
- `MD4("password")` on the device returns `8a9d093f14f8701df17732b2bb182c74`, the known answer
- `NegTokenInit` encodes to a leading `0x60` byte and parses back to the same fields
- the SPNEGO bytes for a fixed set of inputs are **byte-for-byte identical** to unmodified
  jcifs-ng 2.1.10 running on BouncyCastle 1.76, which is what rules out the patches having
  changed the wire format
- `AESCMAC` from the new provider matches the **RFC 4493** vectors, which the JVM suite checks

And against a real share (a WD My Cloud, reached by name over the home network, SMB3 signed):

- negotiate, session setup, tree connect and a listing of the share root
- listed a second and third level, with sizes and timestamps rendered correctly
- read a 1.1 GB Matroska file: the first bytes came back as `1a 45 df a3`, so the stream really
  carried that file, at about **1.9 MB/s**
- created a folder, wrote a file, read it back byte for byte, renamed it, deleted file and folder

The rate is the device's own ceiling, not the buffer size: 64 KB and 1 MB reads both land at
about 1.9 MB/s, and every read fills its buffer.

### Rebuilding, and updating to a newer upstream

`tools\build-jcifs.cmd` compiles this tree into `tools\jcifs\jcifs-ng-android.jar`, which the
build then treats like any other bundled jar. To move to a newer upstream release, replace `src`
with the contents of the new `-sources.jar` and reapply the deletions and the four modifications
listed above.

## slf4j

`slf4j/slf4j-api-1.7.36.jar` and `slf4j-nop-1.7.36.jar` are unmodified slf4j, **MIT licensed**
(see `slf4j/LICENSE.txt`). jcifs-ng logs through the slf4j facade from 62 classes, so the API jar
is a hard runtime dependency rather than a convenience; the no-op binding stops it from printing
a complaint about a missing one on every launch.
