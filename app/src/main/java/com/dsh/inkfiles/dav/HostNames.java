package com.dsh.inkfiles.dav;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

/** Whether a certificate was issued for the server that presented it (RFC 6125). */
public final class HostNames {

    private HostNames() {
    }

    /**
     * @param alternativeNames {@code X509Certificate.getSubjectAlternativeNames()}, may be null
     * @param host             the host name or IPv4 address from the URL
     */
    public static boolean matches(Collection<List<?>> alternativeNames, String host) {
        if (alternativeNames == null || host == null) {
            return false;
        }
        String wanted = host.toLowerCase(Locale.US);
        boolean address = wanted.matches("[0-9.]+");
        for (List<?> entry : alternativeNames) {
            int type = (Integer) entry.get(0);
            if (type != (address ? 7 : 2)) { // 7 = IP address, 2 = DNS name
                continue;
            }
            String name = String.valueOf(entry.get(1)).toLowerCase(Locale.US);
            if (name.equals(wanted)) {
                return true;
            }
            // A wildcard stands for exactly one label, and only as the whole first one.
            int dot = wanted.indexOf('.');
            if (!address && name.startsWith("*.") && name.indexOf('.', 2) > 0 && dot > 0
                    && name.substring(1).equals(wanted.substring(dot))) {
                return true;
            }
        }
        return false;
    }
}
