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

import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.Key;
import java.security.spec.AlgorithmParameterSpec;

import javax.crypto.MacSpi;

import org.bouncycastle.crypto.engines.AESEngine;
import org.bouncycastle.crypto.macs.CMac;
import org.bouncycastle.crypto.params.KeyParameter;


/**
 * AES-CMAC as a {@link javax.crypto.Mac}, over BouncyCastle's lightweight cipher.
 *
 * <p>SMB3 signing takes the full 128-bit CMAC of an AES block cipher, which is what the
 * two-argument {@link CMac} constructor is told here.</p>
 *
 * <p>The key is kept and re-applied rather than trusting {@code CMac.reset()} to restore it:
 * jcifs-ng signs one message after another without resetting in between, relying on
 * {@code doFinal} leaving the Mac ready to use again, which is what the platform's own Mac
 * implementations do. Getting that wrong would not fail loudly - it would produce a valid-looking
 * signature over the wrong bytes, and the server would reject every message after the first.</p>
 */
public final class AesCmacSpi extends MacSpi {

    /** SMB2 signing uses the full-length CMAC. */
    private static final int MAC_BITS = 128;

    private final CMac mac = new CMac(new AESEngine(), MAC_BITS);
    private byte[] keyBytes;


    @Override
    protected int engineGetMacLength () {
        return MAC_BITS / 8;
    }


    @Override
    protected void engineInit ( Key key, AlgorithmParameterSpec params )
            throws InvalidKeyException, InvalidAlgorithmParameterException {
        if ( key == null ) {
            throw new InvalidKeyException("no key");
        }
        byte[] encoded = key.getEncoded();
        if ( encoded == null ) {
            throw new InvalidKeyException("the key cannot be read");
        }
        this.keyBytes = encoded.clone();
        this.mac.init(new KeyParameter(this.keyBytes));
    }


    @Override
    protected void engineUpdate ( byte input ) {
        this.mac.update(input);
    }


    @Override
    protected void engineUpdate ( byte[] input, int offset, int length ) {
        this.mac.update(input, offset, length);
    }


    @Override
    protected byte[] engineDoFinal () {
        byte[] out = new byte[MAC_BITS / 8];
        this.mac.doFinal(out, 0);
        engineReset();
        return out;
    }


    @Override
    protected void engineReset () {
        if ( this.keyBytes != null ) {
            this.mac.init(new KeyParameter(this.keyBytes));
        }
    }
}
