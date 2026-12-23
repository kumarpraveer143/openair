package com.timidlly.openair.core;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Keeps website work on the public internet, away from the phone itself and the home network. */
public final class HostGuard {
    /** Resolves names. Replaced in tests. */
    public interface Names { InetAddress[] lookup(String host) throws IOException; }

    public static final Names DNS = new Names() {
        @Override public InetAddress[] lookup(String host) throws IOException { return InetAddress.getAllByName(host); }
    };

    private final Names names;
    public HostGuard(Names names) { this.names = names; }

    /** Returns the address in a tidy form, or fails with the reason. */
    public URI check(String url) throws IOException {
        URI u;
        try {
            u = new URI(url.trim());
        } catch (URISyntaxException e) {
            throw new IOException("That is not a web address.");
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) throw new IOException("Only web addresses that start with https:// or http:// work here.");
        if (u.getHost() == null || u.getRawUserInfo() != null) throw new IOException("That is not a plain web address.");
        String host = u.getHost().toLowerCase(Locale.ROOT);
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".lan") || host.endsWith(".home.arpa")) {
            throw new IOException("Addresses on this phone or the home network are not allowed.");
        }
        for (InetAddress a : names.lookup(host)) {
            if (isPrivate(a)) throw new IOException("Addresses on this phone or the home network are not allowed.");
        }
        return u;
    }

    static boolean isPrivate(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress()) return true;
        byte[] b = a.getAddress();
        if (b.length == 16) {
            if ((b[0] & 0xfe) == 0xfc) return true;
            boolean mapped = true;
            for (int i = 0; i < 10; i++) mapped &= b[i] == 0;
            if (mapped && (b[10] == 0 && b[11] == 0 || (b[10] & 255) == 255 && (b[11] & 255) == 255)) return privateV4(b[12] & 255, b[13] & 255);
            // 64:ff9b::/96 carries an IPv4 address in its last bytes.
            if (b[0] == 0 && b[1] == 0x64 && (b[2] & 255) == 0xff && (b[3] & 255) == 0x9b) return privateV4(b[12] & 255, b[13] & 255);
            return false;
        }
        return privateV4(b[0] & 255, b[1] & 255);
    }

    private static boolean privateV4(int a, int b) {
        return a == 0 || a == 10 || a == 127 || a == 169 && b == 254 || a == 172 && b >= 16 && b <= 31 || a == 192 && b == 168
                || a == 100 && b >= 64 && b <= 127 || a == 192 && b == 0 || a == 198 && (b == 18 || b == 19) || a >= 224;
    }

    static boolean isPrivateLiteral(String host) {
        if (!host.matches("[0-9.]+|\\[?[0-9a-fA-F:]+\\]?")) return false;
        try {
            return isPrivate(InetAddress.getByName(host));
        } catch (IOException e) {
            return false;
        }
    }

    private static final Set<String> TWO_PART = new HashSet<String>(Arrays.asList(
            "co.in", "gov.in", "org.in", "net.in", "ac.in", "nic.in", "co.uk", "org.uk", "gov.uk", "ac.uk", "com.au", "com.br", "co.jp", "co.nz", "co.za", "com.sg",
            "com.mx", "com.tr", "com.cn", "com.hk", "co.kr", "com.pk", "com.bd", "com.np", "github.io", "vercel.app", "netlify.app", "pages.dev", "web.app", "workers.dev"));

    /** example.co.in for www.example.co.in. Good enough to tell a site's own hosts from other companies'. */
    public static String site(String host) {
        String[] p = host.toLowerCase(Locale.ROOT).split("\\.");
        if (p.length <= 2) return host.toLowerCase(Locale.ROOT);
        String two = p[p.length - 2] + "." + p[p.length - 1];
        return TWO_PART.contains(two) ? p[p.length - 3] + "." + two : two;
    }
}
