package edu.cpsc488.brainfeed.reading;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * The HTTP side shared by every Quick read source: one GET at a time, paced, with timeouts, a size
 * cap and a host allow-list.
 *
 * <p>Security (SSRF, OWASP A10): {@link #httpTransport} refuses any URL that isn't https on one of
 * {@link Source#API_HOSTS} on the default port, so even a bug in a client can't make us fetch
 * somewhere else. Redirects aren't followed. Replies are capped at {@link #MAX_REPLY_BYTES}
 * (counted after unzipping) and every source treats them as untrusted input (ReadingText).
 */
final class SourceHttp {

    // An intro or a few abstracts are tens of KB; anything near this is wrong.
    static final int MAX_REPLY_BYTES = 1_000_000;
    // HttpRequest.timeout only covers waiting for the headers, so the body has its own deadline.
    static final Duration BODY_TIMEOUT = Duration.ofSeconds(20);
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    static final Duration HEADERS_TIMEOUT = Duration.ofSeconds(10);
    // How long to wait after a 429 when Retry-After isn't a number of seconds, and the range any
    // wait is kept in (see retryAfter).
    static final Duration DEFAULT_RETRY_AFTER = Duration.ofMinutes(10);
    static final Duration MIN_RETRY_AFTER = Duration.ofMinutes(1);
    static final Duration MAX_RETRY_AFTER = Duration.ofHours(1);
    // Wikimedia's User-Agent format is name/version (contact) library; "Bot" says it's a program.
    // arXiv gets the same one, so it can tell who's asking too.
    static final String USER_AGENT_NAME = "BrainFeedBot/1.0";
    private static final Pattern SAFE_CONTACT = Pattern.compile("^[\\x20-\\x7E]{1,200}$");
    // closes replies that stall halfway, so the reading thread can't hang on one forever
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "reading-http-watchdog");
        thread.setDaemon(true);
        return thread;
    });

    /** Static helpers only. */
    private SourceHttp() {
    }

    /** Sends one GET and returns the status, the Retry-After header (or null) and the body. */
    interface Transport {
        Reply get(URI uri) throws IOException, InterruptedException;
    }

    /** One HTTP reply: the status code, the Retry-After header (null if none) and the body text. */
    record Reply(int status, String retryAfter, String body) {
    }

    /** The site said to slow down (HTTP 429 or 503, or an API error that means the same). */
    public static class RateLimitedException extends IOException {
        private static final long serialVersionUID = 1L;
        private final Duration retryAfter;

        /** Built from the reply's Retry-After header (see {@link #retryAfter(String)}). */
        RateLimitedException(String site, Duration retryAfter) {
            super(site + " asked us to slow down");
            this.retryAfter = retryAfter;
        }

        /** How long the site asked us to wait, kept between a minute and an hour. */
        public Duration retryAfter() {
            return retryAfter;
        }
    }

    /** Thread::sleep in production, so tests can check the pacing without waiting. */
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /** {@link #paced(Transport, Duration, Sleeper, LongSupplier)} with the real clock. */
    static Transport paced(Transport inner, Duration gap) {
        return paced(inner, gap, Thread::sleep, System::nanoTime);
    }

    /**
     * Wraps a transport so requests are at least {@code gap} apart, counted from when the last one
     * started. Synchronized, so it holds even when several sources share it (the three wikis do).
     */
    static Transport paced(Transport inner, Duration gap, Sleeper sleeper, LongSupplier nanoTime) {
        long gapNanos = gap.toNanos();
        long[] last = {Long.MIN_VALUE};
        return uri -> {
            synchronized (last) {
                long now = nanoTime.getAsLong();
                if (last[0] != Long.MIN_VALUE && now - last[0] < gapNanos) {
                    sleeper.sleep((gapNanos - (now - last[0]) + 999_999) / 1_000_000);
                }
                last[0] = nanoTime.getAsLong();
            }
            return inner.get(uri);
        };
    }

    /**
     * How long to wait after a 429. Retry-After is either seconds or a date; we only read seconds
     * and otherwise wait {@link #DEFAULT_RETRY_AFTER}. Kept between {@link #MIN_RETRY_AFTER} and
     * {@link #MAX_RETRY_AFTER}, so a strange value can neither make us hammer the site nor stop us
     * for days.
     */
    static Duration retryAfter(String header) {
        long seconds = DEFAULT_RETRY_AFTER.toSeconds();
        if (header != null) {
            try {
                seconds = Long.parseLong(header.strip());
            } catch (NumberFormatException e) {
                // a date, or junk: use the default
            }
        }
        return Duration.ofSeconds(Math.clamp(seconds, MIN_RETRY_AFTER.toSeconds(), MAX_RETRY_AFTER.toSeconds()));
    }

    /**
     * The User-Agent Wikimedia asks for: the app's name, plus contact details if they're set. A
     * contact with characters that don't belong in a header is left out rather than sent.
     */
    static String userAgent(String contact) {
        String agent = USER_AGENT_NAME + " (educational learning app";
        if (contact != null && SAFE_CONTACT.matcher(contact.strip()).matches()) {
            agent += "; " + contact.strip();
        }
        return agent + ") java.net.http";
    }

    /** True only for https URLs on an allow-listed host and the default port, with no user info. */
    static boolean allowed(URI uri) {
        return "https".equals(uri.getScheme()) && uri.getHost() != null && Source.API_HOSTS.contains(uri.getHost())
                && uri.getPort() == -1 && uri.getRawUserInfo() == null;
    }

    /**
     * The reply as text, unzipped if needed. The cap counts the unzipped size, so a small zipped
     * reply that unzips to gigabytes (a "zip bomb") is refused instead of filling the memory.
     * {@code raw} is always closed, even when it isn't valid gzip and unzipping can't even start,
     * so the connection behind it is given back.
     */
    static String readBody(InputStream raw, boolean gzip) throws IOException {
        try (raw; InputStream in = gzip ? new GZIPInputStream(raw) : raw) {
            byte[] bytes = in.readNBytes(MAX_REPLY_BYTES + 1);
            if (bytes.length > MAX_REPLY_BYTES) {
                throw new IOException("The reply was too large");
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /** {@link #httpTransport(String, String)} without an API key, for the keyless sources. */
    static Transport httpTransport(String userAgent) {
        return httpTransport(userAgent, null);
    }

    /**
     * The real HTTP transport: allow-listed hosts only, no redirects, gzip asked for, and a
     * watchdog for stalled bodies. With an {@code apiKey} (OpenAlex's, see OpenAlexClient) it's
     * sent as "Authorization: Bearer", never in the URL, so it can't end up in a log line.
     */
    static Transport httpTransport(String userAgent, String apiKey) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return uri -> {
            if (!allowed(uri)) {
                // Never logs the URL: it would be the thing we refused to fetch.
                throw new IOException("Refused a request to a host that isn't a Quick read source");
            }
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                    .timeout(HEADERS_TIMEOUT)
                    .header("Accept", "application/json, application/atom+xml")
                    // Wikimedia asks for it; Java's client doesn't unzip by itself (see readBody)
                    .header("Accept-Encoding", "gzip")
                    .header("User-Agent", userAgent);
            if (apiKey != null) {
                builder.header("Authorization", "Bearer " + apiKey);
            }
            HttpRequest request = builder.GET().build();
            HttpResponse<InputStream> response;
            try {
                response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (IOException e) {
                throw new IOException(uri.getHost() + " request failed: " + e.getClass().getSimpleName());
            }
            boolean gzip = response.headers().firstValue("Content-Encoding").orElse("").equalsIgnoreCase("gzip");
            InputStream body = response.body();
            // Closing the stream makes a read that's stuck waiting throw, which ends up as an
            // IOException like any other failed request.
            ScheduledFuture<?> deadline = WATCHDOG.schedule(() -> {
                try {
                    body.close();
                } catch (IOException e) {
                    // already closed
                }
            }, BODY_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            try {
                return new Reply(response.statusCode(),
                        response.headers().firstValue("Retry-After").orElse(null),
                        readBody(body, gzip));
            } finally {
                deadline.cancel(false);
            }
        };
    }
}
