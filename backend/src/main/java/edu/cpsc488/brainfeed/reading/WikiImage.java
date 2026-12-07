package edu.cpsc488.brainfeed.reading;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * A Quick read's picture: a freely licensed file on Wikimedia Commons, which the browser loads
 * straight from upload.wikimedia.org (the backend never downloads it). {@link CommonsImages}
 * finds and checks it; this is what's stored in topic_readings and sent to the page.
 *
 * <p>The credit the licenses ask for travels with it: {@code artist} (plain text, cut short),
 * {@code license} ("CC BY-SA 4.0") and {@code filePage}, the file's page on Commons, which has
 * the full license and author details. filePage is always built from the checked file name, never
 * taken from a reply.
 *
 * @param url      https on upload.wikimedia.org only, in the shape {@link #URL} allows
 * @param width    the size to show it at, for the page to keep its space before it loads
 * @param height   ditto
 * @param license  the Commons short license name, one of {@link #FREE_LICENSE}
 * @param artist   who made it, as plain text, or null when Commons doesn't say
 * @param file     the file's name on Commons, without "File:" ("Photosynthesis en.svg")
 * @param filePage https://commons.wikimedia.org/wiki/File:... built from {@code file}
 */
public record WikiImage(String url, int width, int height, String license, String artist, String file,
                        String filePage) {

    // One path segment as we write it: unreserved characters and %XX only, ending in a file
    // extension (so "." and ".." can't be a segment).
    private static final String SEGMENT = "[A-Za-z0-9._~%-]*\\.[A-Za-z]{3,4}";
    /**
     * A thumbnail (/thumb/a/ab/Name.jpg/960px-Name.jpg) or a small original (/a/ab/Name.jpg) on
     * Commons' upload server. The same pattern is a CHECK in R__schema.sql.
     */
    static final Pattern URL = Pattern.compile("^https://upload\\.wikimedia\\.org/wikipedia/commons/"
            + "(?:thumb/[0-9a-f]/[0-9a-f]{2}/" + SEGMENT + "/[0-9]{2,4}px-" + SEGMENT + "|[0-9a-f]/[0-9a-f]{2}/" + SEGMENT + ")$");
    static final int MAX_URL = 2000;
    static final int MAX_SIDE = 4000;
    static final int MAX_LICENSE = 60;
    static final int MAX_ARTIST = 150;
    static final int MAX_FILE = 240;
    /**
     * The licenses we show pictures under, as Commons writes them in LicenseShortName: CC BY and
     * CC BY-SA of any version (with a country port, "CC BY-SA 3.0 de"), CC0 and public domain.
     * Anything else (GFDL only, "fair use", no license) means no picture.
     */
    static final Pattern FREE_LICENSE = Pattern.compile(
            "^(?:CC BY(?:-SA)? \\d\\.\\d(?: [A-Za-z]{2,10})?|CC0(?: 1\\.0)?|Public domain)$", Pattern.CASE_INSENSITIVE);
    /**
     * A Commons file name with spaces (not underscores): none of the characters MediaWiki titles
     * forbid, no "/" or ":" (so it can't change the link's path), and a picture's extension.
     */
    static final Pattern FILE_NAME = Pattern.compile(
            "^[^\\s#<>\\[\\]|{}/:_\\p{Cntrl}\\p{Cf}](?:[^#<>\\[\\]|{}/:_\\p{Cntrl}\\p{Cf}]{0,230}"
                    + "[^\\s#<>\\[\\]|{}/:_\\p{Cntrl}\\p{Cf}])?\\.(?i:jpe?g|png|gif|svg|webp|tiff?)$");
    static final String FILE_PAGE_PREFIX = "https://commons.wikimedia.org/wiki/File:";
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\p{Cf}]");

    /**
     * A picture from a stored row or a reply, checked again; null if any part isn't what we
     * store. The repository calls this on the way out too, so a row that somehow got past the
     * database CHECKs still can't put another URL on the page.
     */
    static WikiImage of(String url, int width, int height, String license, String artist, String file) {
        if (url == null || url.length() > MAX_URL || !URL.matcher(url).matches()
                || width < 1 || width > MAX_SIDE || height < 1 || height > MAX_SIDE
                || license == null || license.length() > MAX_LICENSE || !FREE_LICENSE.matcher(license).matches()
                || (artist != null && (artist.isEmpty() || artist.length() > MAX_ARTIST || CONTROL.matcher(artist).find()))
                || file == null || file.length() > MAX_FILE || !FILE_NAME.matcher(file).matches()) {
            return null;
        }
        return new WikiImage(url, width, height, license, artist, file, filePage(file));
    }

    /** The file's page on Commons: "Photosynthesis en.svg" -> .../wiki/File:Photosynthesis_en.svg. */
    public static String filePage(String file) {
        return FILE_PAGE_PREFIX + encode(file.replace(' ', '_'));
    }

    /**
     * Percent-encodes everything but letters, digits and "-._~" (as UTF-8), so a name can never
     * add a path, query or fragment to a URL we build. Wikimedia's own thumbnail links are encoded
     * the same way.
     */
    static String encode(String segment) {
        StringBuilder out = new StringBuilder();
        for (byte b : segment.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '.' || c == '_' || c == '~') {
                out.append((char) c);
            } else {
                out.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(c & 0xF, 16)));
            }
        }
        return out.toString();
    }
}
