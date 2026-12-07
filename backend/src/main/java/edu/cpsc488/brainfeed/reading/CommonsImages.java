package edu.cpsc488.brainfeed.reading;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the lead picture of a wiki page for its Quick read card, through the same official
 * MediaWiki API as the text, on the same wiki's host (so no new host to allow).
 *
 * <p>Two steps. The search the client already sends also asks for each page's lead image name
 * (prop=pageimages, which by default only names freely licensed files). Then one more request,
 * only for the page that was picked, asks for that file's thumbnail, size and license details
 * (prop=imageinfo with extmetadata). The picture is kept only if:
 * <ul>
 *   <li>the file is on Wikimedia Commons ("shared"), which only accepts free files, so the
 *       credit can link its Commons page;</li>
 *   <li>its LicenseShortName is CC BY, CC BY-SA, CC0 or public domain, and it isn't marked
 *       NonFree;</li>
 *   <li>its thumbnail address is exactly the one Commons uses for that file name (the folder is
 *       the MD5 of the name), on upload.wikimedia.org or thumb.wikimedia.org. We then write the
 *       address ourselves on upload.wikimedia.org, so nothing but the checked width comes from
 *       the reply.</li>
 * </ul>
 * The Artist field is HTML written by uploaders: only the first line's text is kept, cleaned like
 * every other text from a source and cut to {@link WikiImage#MAX_ARTIST}.
 *
 * <p>A picture is nice to have: when the lookup fails the read is kept without one. Only "slow
 * down" is passed on, so the refresher still pauses the wikis.
 */
final class CommonsImages {

    private static final Logger log = LoggerFactory.getLogger(CommonsImages.class);

    // What we ask for. Commons serves thumbnails in fixed steps, so a 640 request comes back as
    // its 960px step, which is sharp on phone screens and still small.
    static final int THUMB_WIDTH = 640;
    // the hosts Commons hands out thumbnail links on; we always link upload.wikimedia.org
    static final Set<String> THUMB_HOSTS = Set.of("upload.wikimedia.org", "thumb.wikimedia.org");
    static final int MIN_THUMB_STEP = 100;
    static final int MAX_THUMB_STEP = 2000;
    // an original is only linked as-is when it's a small picture the browser can show directly
    private static final Pattern RASTER = Pattern.compile("(?i).*\\.(?:jpe?g|png|gif|webp)$");
    private static final Pattern THUMB_FILE = Pattern.compile("^([0-9]{2,4})px-(.+)$");
    // a thumbnail's own name: the file's, the file's plus the format it was turned into (SVG and
    // TIFF become PNG or JPEG), or "thumbnail.jpg" for very long names
    private static final Pattern THUMB_EXTENSION = Pattern.compile("^(?:\\.(?:png|jpe?g|webp))?$");
    private static final Pattern SHORT_THUMB = Pattern.compile("^thumbnail\\.(?:png|jpe?g|webp)$");
    private static final Pattern BLOCK_TAG = Pattern.compile(
            "(?i)<\\s*/?\\s*(?:p|div|br|ul|ol|li|table|tr|td|th|dl|dt|dd|hr|h[1-6])\\b[^>]*>");
    private static final Pattern TAG = Pattern.compile("<[^>]*>?");
    private static final Pattern ENTITY = Pattern.compile("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|amp|lt|gt|quot|apos|nbsp);");

    /** Static helpers only. */
    private CommonsImages() {
    }

    /**
     * The read with its page's picture added, or as it was when there's none (or the lookup
     * failed). Sends one request, only when the picked page names a lead image.
     *
     * @throws SourceHttp.RateLimitedException when the wiki asks us to wait
     */
    static Optional<ReadingSource.Found> addImage(SourceHttp.Transport transport, Source source, JsonNode searchReply,
                                                  Optional<ReadingSource.Found> found)
            throws SourceHttp.RateLimitedException, InterruptedException {
        if (found.isEmpty()) {
            return found;
        }
        String name = null;
        for (JsonNode page : MediaWikiApi.pages(searchReply)) {
            if (page.path("pageid").asLong(0) == found.get().pageId()) {
                name = fileName(page.path("pageimage").asText(""));
            }
        }
        if (name == null) {
            return found;
        }
        try {
            JsonNode body = MediaWikiApi.get(transport, imageInfoUri(source, name), source.displayName());
            return Optional.of(found.get().withImage(parse(body, name).orElse(null)));
        } catch (SourceHttp.RateLimitedException e) {
            throw e;
        } catch (IOException e) {
            // our own message, never the reply
            log.warn("Couldn't look up a picture on {}: {}", source.displayName(), e.getMessage());
            return found;
        }
    }

    /** A pageimage name ("Photosynthesis_en.svg") as a checked file name with spaces, or null. */
    static String fileName(String pageImage) {
        if (pageImage == null) {
            return null;
        }
        String name = pageImage.replace('_', ' ');
        return name.length() <= WikiImage.MAX_FILE && WikiImage.FILE_NAME.matcher(name).matches() ? name : null;
    }

    /** One file's thumbnail, size, repository and license details, on the wiki's fixed host. */
    static URI imageInfoUri(Source source, String fileName) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("action", "query");
        params.put("format", "json");
        params.put("formatversion", "2");
        params.put("prop", "imageinfo");
        params.put("titles", "File:" + fileName);
        params.put("iiprop", "url|size|mime|extmetadata");
        params.put("iiurlwidth", String.valueOf(THUMB_WIDTH));
        params.put("iiextmetadatafilter", "LicenseShortName|Artist|NonFree");
        params.put("iiextmetadatalanguage", "en");
        params.put("maxlag", MediaWikiApi.MAX_LAG_SECONDS);
        return MediaWikiApi.uri(MediaWikiApi.apiUrl(source), params);
    }

    /** The picture in an imageinfo reply for {@code fileName}, if it passes every check above. */
    static Optional<WikiImage> parse(JsonNode body, String fileName) {
        JsonNode file = null;
        for (JsonNode page : body.path("query").path("pages")) {
            if (("File:" + fileName).equals(page.path("title").asText())) {
                file = page;
            }
        }
        if (file == null || !"shared".equals(file.path("imagerepository").asText())) {
            return Optional.empty();
        }
        JsonNode info = file.path("imageinfo").path(0);
        if (!info.path("mime").asText("").startsWith("image/")) {
            return Optional.empty();
        }
        JsonNode meta = info.path("extmetadata");
        if ("true".equalsIgnoreCase(plainText(meta.path("NonFree").path("value").asText("")))) {
            return Optional.empty();
        }
        String license = plainText(meta.path("LicenseShortName").path("value").asText(""));
        if (!WikiImage.FREE_LICENSE.matcher(license).matches()) {
            return Optional.empty();
        }
        String url = canonicalUrl(info.path("thumburl").asText(""), fileName);
        JsonNode width = info.path("thumbwidth");
        JsonNode height = info.path("thumbheight");
        if (url == null || !width.canConvertToInt() || !height.canConvertToInt()) {
            return Optional.empty();
        }
        return Optional.ofNullable(WikiImage.of(url, width.asInt(), height.asInt(), license,
                artist(meta.path("Artist").path("value").asText("")), fileName));
    }

    /**
     * The thumbnail link written by us on upload.wikimedia.org, or null unless the reply's link
     * is exactly where Commons keeps this file's thumbnail (or, for a small picture, the file
     * itself). The folder names are the first one and two hex digits of the MD5 of the name with
     * underscores, so a link to any other file can't pass.
     */
    static String canonicalUrl(String replyUrl, String fileName) {
        URI uri;
        try {
            uri = new URI(replyUrl);
        } catch (Exception e) {
            return null;
        }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || !THUMB_HOSTS.contains(uri.getHost())
                || uri.getPort() != -1 || uri.getRawUserInfo() != null || uri.getPath() == null) {
            return null;
        }
        String path = uri.getPath();
        String name = fileName.replace(' ', '_');
        String hash = md5(name);
        String folders = hash.charAt(0) + "/" + hash.substring(0, 2);
        String thumbs = "/wikipedia/commons/thumb/" + folders + "/" + name + "/";
        if (path.startsWith(thumbs)) {
            Matcher m = THUMB_FILE.matcher(path.substring(thumbs.length()));
            if (!m.matches()) {
                return null;
            }
            int step = Integer.parseInt(m.group(1));
            String thumbName = m.group(2);
            boolean sameName = thumbName.startsWith(name)
                    && THUMB_EXTENSION.matcher(thumbName.substring(name.length())).matches();
            if (step < MIN_THUMB_STEP || step > MAX_THUMB_STEP || !(sameName || SHORT_THUMB.matcher(thumbName).matches())) {
                return null;
            }
            return "https://upload.wikimedia.org/wikipedia/commons/thumb/" + folders + "/" + WikiImage.encode(name)
                    + "/" + step + "px-" + WikiImage.encode(thumbName);
        }
        if (path.equals("/wikipedia/commons/" + folders + "/" + name) && RASTER.matcher(name).matches()) {
            return "https://upload.wikimedia.org/wikipedia/commons/" + folders + "/" + WikiImage.encode(name);
        }
        return null;
    }

    /**
     * Who made the picture, from Commons' Artist HTML: the first line's text only ("At09kg,
     * Wattcle, Nefronus" rather than the list of who did what below it), entities decoded,
     * cleaned and cut at a word to {@link WikiImage#MAX_ARTIST}. Null when there's no text.
     */
    static String artist(String html) {
        if (html == null || html.isBlank()) {
            return null;
        }
        String text = decodeEntities(TAG.matcher(BLOCK_TAG.matcher(html).replaceAll("\n")).replaceAll(""));
        for (String line : text.split("\n")) {
            String clean = ReadingText.title(line);
            if (!clean.isEmpty()) {
                return shorten(clean, WikiImage.MAX_ARTIST);
            }
        }
        return null;
    }

    /** Tags removed, entities decoded, on one line. */
    static String plainText(String html) {
        return ReadingText.title(decodeEntities(TAG.matcher(html == null ? "" : html).replaceAll(" ")));
    }

    /** The few entities Commons uses, decoded once (so "&amp;lt;" stays "&lt;" as text). */
    static String decodeEntities(String text) {
        Matcher m = ENTITY.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String entity = m.group(1);
            String replacement = switch (entity) {
                case "amp" -> "&";
                case "lt" -> "<";
                case "gt" -> ">";
                case "quot" -> "\"";
                case "apos" -> "'";
                case "nbsp" -> " ";
                default -> {
                    int codePoint = entity.startsWith("#x") || entity.startsWith("#X")
                            ? Integer.parseInt(entity.substring(2), 16)
                            : Integer.parseInt(entity.substring(1));
                    yield Character.isValidCodePoint(codePoint) ? Character.toString(codePoint) : "";
                }
            };
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }

    // Cut at the last space before the limit, with "…", so a name isn't cut in half.
    private static String shorten(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        String cut = text.substring(0, max - 1);
        int space = cut.lastIndexOf(' ');
        if (space > max / 2) {
            cut = cut.substring(0, space);
        } else if (Character.isHighSurrogate(cut.charAt(cut.length() - 1))) {
            cut = cut.substring(0, cut.length() - 1);
        }
        return cut.strip() + "…";
    }

    private static String md5(String name) {
        try {
            // Not for security: it's how Commons picks a file's folder.
            byte[] digest = MessageDigest.getInstance("MD5").digest(name.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 is missing from the JDK", e);
        }
    }
}
