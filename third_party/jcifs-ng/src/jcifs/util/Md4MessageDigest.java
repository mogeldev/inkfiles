/*
 * Part of the Android build of jcifs-ng used by WebDAV Files.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 */
package jcifs.util;

import java.security.MessageDigest;

import org.bouncycastle.crypto.digests.MD4Digest;


/**
 * MD4 as a {@link MessageDigest}, over BouncyCastle's lightweight digest.
 *
 * <p>NTLM needs MD4 for the NT hash of the password, and no Android release provides it. The
 * usual route asks a JCE provider for "MD4", which means registering BouncyCastle's provider -
 * and that class lives in {@code org.bouncycastle.jce.provider}, which the app's build strips
 * out along with the rest of the provider machinery. The lightweight digest needs none of
 * that, so this wraps it and keeps every caller's {@code MessageDigest} shape intact.</p>
 *
 * <p>Constructed directly rather than through {@link MessageDigest#getInstance}, which would
 * only send us back to a provider that does not exist here.</p>
 */
public final class Md4MessageDigest extends MessageDigest {

    private final MD4Digest digest = new MD4Digest();


    public Md4MessageDigest () {
        super("MD4");
    }


    @Override
    protected void engineUpdate ( byte input ) {
        this.digest.update(input);
    }


    @Override
    protected void engineUpdate ( byte[] input, int offset, int length ) {
        this.digest.update(input, offset, length);
    }


    @Override
    protected byte[] engineDigest () {
        byte[] out = new byte[this.digest.getDigestSize()];
        this.digest.doFinal(out, 0);
        this.digest.reset();
        return out;
    }


    @Override
    protected void engineReset () {
        this.digest.reset();
    }
}
