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

import java.security.Provider;


/**
 * The one JCE service this build cannot get from Android: AES-CMAC.
 *
 * <p>SMB3 signs its messages with AES-CMAC, and {@code Mac.getInstance("AESCMAC")} finds nothing
 * on Android - the platform providers carry HMAC but not CMAC. The BouncyCastle bundled with this
 * app has the cipher, but its JCE provider lives in {@code org.bouncycastle.jce.provider}, which
 * the build strips out along with the rest of the provider machinery. So rather than pull that
 * whole provider back in, this offers exactly the single service jcifs-ng asks for.</p>
 *
 * <p>Without it an SMB3 connection fails at session setup - after the negotiation has already
 * succeeded, which is what makes it worth saying: the handshake looks fine and then the session
 * does not come up.</p>
 */
public final class AesCmacProvider extends Provider {

    private static final long serialVersionUID = 1L;

    public AesCmacProvider () {
        super("jcifs-cmac", 1.0, "AES-CMAC from the BouncyCastle bundled with this app");
        put("Mac.AESCMAC", AesCmacSpi.class.getName());
    }
}
