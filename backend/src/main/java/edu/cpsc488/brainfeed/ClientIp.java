package edu.cpsc488.brainfeed;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Works out the real IP address of whoever sent a request.
 *
 * <p>The browser never talks to the backend directly: it goes through a reverse proxy (Vite in
 * development, a web server in production), so the connection always comes from the proxy. The
 * proxy writes the address it saw into the {@code X-Forwarded-For} header. Anyone can send that
 * header, though, so it's only believed when the connection comes from a proxy listed in
 * {@code TRUSTED_PROXIES}, and it's read from the right: each trusted proxy appends the address it
 * saw, so the first untrusted address from the right is the real client. Anything further left was
 * written by the client and could be made up (OWASP: don't trust client-supplied IP headers).
 *
 * <p>The rate limits, the security log and the IPs shown on the admin page all come from here.
 */
public final class ClientIp {

    // A real chain is a few hops long; more than this is junk or an attempt to waste our time.
    static final int MAX_HOPS = 20;
    // Proxy hostnames (like "frontend" in Docker) are looked up again after this long, in case the
    // container was recreated with a new address.
    static final long HOSTNAME_CACHE_MS = 30_000;
    // The longest IP text there is: a full IPv6 address with an IPv4 tail (45) plus [brackets].
    static final int MAX_IP_TEXT = 47;

    /** An IP address or CIDR range like 172.16.0.0/12. */
    record Range(byte[] network, int prefixLength) {

        /**
         * Whether the address falls in this range. An IPv4 address is never in an IPv6 range or the
         * other way round; whole bytes of the prefix are compared first, then the leftover bits by mask.
         */
        boolean contains(InetAddress address) {
            byte[] bytes = address.getAddress();
            if (bytes.length != network.length) {
                return false;
            }
            int fullBytes = prefixLength / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (bytes[i] != network[i]) {
                    return false;
                }
            }
            int remainingBits = prefixLength % 8;
            if (remainingBits == 0) {
                return true;
            }
            int mask = (0xFF << (8 - remainingBits)) & 0xFF;
            return (bytes[fullBytes] & mask) == (network[fullBytes] & mask);
        }
    }

    private final List<Range> ranges = new ArrayList<>();
    private final List<String> hostnames = new ArrayList<>();
    private final Function<String, InetAddress[]> resolver;
    private final LongSupplier clock;
    private volatile InetAddress[] resolvedHosts = new InetAddress[0];
    private volatile long nextLookupAt = 0;

    /**
     * @param trustedProxies comma-separated IPs, CIDR ranges or hostnames of our own proxies, from
     *                       the TRUSTED_PROXIES setting. Blank trusts nobody, so the connection's
     *                       address is used as-is (right when nothing sits in front of the backend).
     */
    public ClientIp(String trustedProxies) {
        this(trustedProxies, ClientIp::lookUp, System::currentTimeMillis);
    }

    /** For tests: {@code resolver} stands in for DNS and {@code clock} for the time in milliseconds. */
    ClientIp(String trustedProxies, Function<String, InetAddress[]> resolver, LongSupplier clock) {
        this.resolver = resolver;
        this.clock = clock;
        if (trustedProxies == null) {
            return;
        }
        for (String entry : trustedProxies.split(",")) {
            String value = entry.trim();
            if (value.isEmpty()) {
                continue;
            }
            Range range = parseRange(value);
            if (range != null) {
                ranges.add(range);
            } else if (value.matches("[A-Za-z0-9.-]+")) {
                hostnames.add(value);
            } else {
                throw new IllegalArgumentException("TRUSTED_PROXIES has an entry that isn't an IP, a range or a hostname: " + value);
            }
        }
    }

    /**
     * @param remoteAddress the address the connection actually came from
     * @param forwardedFor  the X-Forwarded-For header, or null
     */
    public String resolve(String remoteAddress, String forwardedFor) {
        InetAddress remote = parseIp(remoteAddress);
        if (remote == null || !isTrusted(remote)) {
            return remoteAddress;
        }
        String client = remote.getHostAddress();
        if (forwardedFor == null || forwardedFor.isBlank()) {
            return client;
        }
        String[] hops = forwardedFor.split(",");
        int stop = Math.max(0, hops.length - MAX_HOPS);
        // Walk from the right: each trusted proxy appended the address it saw, so the first untrusted
        // hop is the client. Only the last MAX_HOPS entries are looked at.
        for (int i = hops.length - 1; i >= stop; i--) {
            InetAddress hop = parseIp(hops[i].trim());
            if (hop == null) {
                // A garbled entry: we can't tell who's behind it, so stop at the last address we trust.
                return client;
            }
            client = hop.getHostAddress();
            if (!isTrusted(hop)) {
                return client;
            }
        }
        return client;
    }

    /**
     * For a request that carries X-Forwarded-For more than once. The copies are one list in order
     * (RFC 9110, section 5.3), and a proxy may add its own as a new line rather than appending to
     * the client's, so reading only the first would read only what the client wrote.
     */
    public String resolveAll(String remoteAddress, List<String> forwardedForHeaders) {
        return resolve(remoteAddress, forwardedForHeaders.isEmpty() ? null : String.join(",", forwardedForHeaders));
    }

    /**
     * What per-IP rate limits should count an address under: the address itself for IPv4, but the
     * whole /64 for IPv6, because one home or server is normally given a /64 and could otherwise
     * use a fresh address for every request. Anything that isn't an IP comes back unchanged.
     */
    public static String limitKey(String ip) {
        InetAddress address = parseIp(ip);
        if (address == null) {
            return ip;
        }
        if (!(address instanceof Inet6Address)) {
            return address.getHostAddress();
        }
        byte[] b = address.getAddress();
        return String.format("%x:%x:%x:%x::/64",
                (b[0] & 0xFF) << 8 | b[1] & 0xFF, (b[2] & 0xFF) << 8 | b[3] & 0xFF,
                (b[4] & 0xFF) << 8 | b[5] & 0xFF, (b[6] & 0xFF) << 8 | b[7] & 0xFF);
    }

    /** Whether the address is one of our proxies: in a configured range, or a configured host's IP. */
    private boolean isTrusted(InetAddress address) {
        for (Range range : ranges) {
            if (range.contains(address)) {
                return true;
            }
        }
        for (InetAddress host : resolvedHosts()) {
            if (Arrays.equals(host.getAddress(), address.getAddress())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The current addresses of the configured proxy hostnames, looked up again at most every
     * {@link #HOSTNAME_CACHE_MS} so DNS isn't hit on every request. Two threads may both look up when
     * the cache runs out; that's harmless, since both store the same answer.
     */
    private InetAddress[] resolvedHosts() {
        if (hostnames.isEmpty()) {
            return resolvedHosts;
        }
        long now = clock.getAsLong();
        if (now >= nextLookupAt) {
            List<InetAddress> found = new ArrayList<>();
            for (String host : hostnames) {
                found.addAll(Arrays.asList(resolver.apply(host)));
            }
            resolvedHosts = found.toArray(InetAddress[]::new);
            nextLookupAt = now + HOSTNAME_CACHE_MS;
        }
        return resolvedHosts;
    }

    /** Only our own configured hostnames are ever looked up, never anything a client sent. */
    private static InetAddress[] lookUp(String host) {
        try {
            return InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            // Not up yet (e.g. the frontend container starts after the backend). Trust nothing for now.
            return new InetAddress[0];
        }
    }

    /**
     * Parses an IP address without ever doing a DNS lookup, so a client can't make us look up
     * names by putting them in a header. Returns null if it isn't an IP address.
     */
    static InetAddress parseIp(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_IP_TEXT) {
            return null;
        }
        // IPv6 sometimes comes in brackets, like [::1]
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        try {
            return InetAddress.ofLiteral(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * The address in standard form for storing in the database, or null if it isn't an IP address,
     * so a strange value can never make an INSERT fail.
     */
    public static String normalize(String value) {
        InetAddress address = parseIp(value);
        return address == null ? null : address.getHostAddress();
    }

    /**
     * Parses "10.0.0.1" or "172.16.0.0/12" (a bare address is a range of one). Returns null for
     * anything else, so the caller can try it as a hostname instead.
     */
    static Range parseRange(String value) {
        int slash = value.indexOf('/');
        InetAddress address = parseIp(slash < 0 ? value : value.substring(0, slash));
        if (address == null) {
            return null;
        }
        int maxBits = address.getAddress().length * 8;
        int prefix = maxBits;
        if (slash >= 0) {
            try {
                prefix = Integer.parseInt(value.substring(slash + 1));
            } catch (NumberFormatException e) {
                return null;
            }
            if (prefix < 0 || prefix > maxBits) {
                return null;
            }
        }
        return new Range(address.getAddress(), prefix);
    }
}
