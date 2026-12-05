package edu.cpsc488.brainfeed.reading;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds a paper on arXiv that introduces a science, math or computing topic (an introduction, a
 * tutorial, a primer or lecture notes) and keeps its abstract, through arXiv's official query API.
 * arXiv's metadata, abstracts included, is CC0, so it can be shown freely; we still name arXiv and
 * link the paper's abstract page, and say thanks the way arXiv's API page asks.
 *
 * <p>arXiv is for research, so this only looks for sub-topics of the subjects in
 * {@link #SUBJECTS}; other topics are skipped without a request. Abstracts full of LaTeX
 * ("$\mathbb{R}^n$") wouldn't read as plain text, so those papers are skipped too.
 *
 * <p>Security: the host is fixed ({@link Source#ARXIV}) and the topic name goes in as a quoted,
 * URL-encoded phrase with quotes and other query syntax taken out. The reply is Atom XML, parsed
 * with DOCTYPEs refused and no external entities (OWASP XXE prevention), capped by SourceHttp,
 * and its text is cleaned like every other source's. The link is built from the paper's id,
 * which must look like an arXiv id ({@link Source#ARXIV_ID}).
 *
 * <p>arXiv's API terms ask for no more than one request every three seconds on one connection;
 * App paces this client {@link #MIN_GAP} apart on its own transport.
 */
public class ArxivClient implements ReadingSource {

    static final String API_URL = "https://" + Source.ARXIV.apiHost() + "/api/query";
    // "no more than one request every three seconds", with a second to spare
    static final Duration MIN_GAP = Duration.ofSeconds(4);
    static final int RESULTS = 5;
    // arXiv covers these subjects well (math, physics, astro-ph, cs, q-bio, econ, eess). Matches
    // subject names in R__schema.sql.
    static final Set<String> SUBJECTS = Set.of("Math", "Physics", "Chemistry", "Biology", "Space", "Programming",
            "Engineering", "Economics", "Earth Science", "Information Technology", "AI and Data Science");
    // Papers written to teach, rather than to report a new result.
    private static final String TEACHING_PAPERS = "(ti:introduction OR ti:tutorial OR ti:primer OR ti:\"lecture notes\")";
    private static final String ATOM = "http://www.w3.org/2005/Atom";
    private static final Pattern NOT_QUERY_SAFE = Pattern.compile("[^\\p{L}\\p{N} +#-]+");
    private static final Pattern ABS_ID = Pattern.compile("^https?://arxiv\\.org/abs/(.+?)(v\\d+)?$");
    // TeX markup or leftovers of it: can't be shown as plain text
    private static final Pattern TEX = Pattern.compile("[$\\\\{}^_]");

    private final SourceHttp.Transport transport;

    /** App passes arXiv's own paced transport; tests pass a fake one. */
    ArxivClient(SourceHttp.Transport transport) {
        this.transport = transport;
    }

    @Override
    public Source source() {
        return Source.ARXIV;
    }

    /** The best teaching paper's abstract for a sub-topic of an arXiv subject, or empty. */
    @Override
    public Optional<Found> find(ReadingRepository.DueTopic topic) throws IOException, InterruptedException {
        if (!covers(topic)) {
            return Optional.empty();
        }
        String phrase = phrase(topic.name());
        if (phrase.isEmpty()) {
            return Optional.empty();
        }
        SourceHttp.Reply reply = transport.get(queryUri(phrase));
        if (reply.status() == 429 || reply.status() == 503) {
            throw new SourceHttp.RateLimitedException("arXiv", SourceHttp.retryAfter(reply.retryAfter()));
        }
        if (reply.status() != 200) {
            throw new IOException("arXiv returned HTTP " + reply.status());
        }
        return pick(reply.body());
    }

    /** Only sub-topics of {@link #SUBJECTS}: "Calculus" under Math, not Math itself or History. */
    static boolean covers(ReadingRepository.DueTopic topic) {
        return topic.subjectName() != null && SUBJECTS.contains(topic.subjectName());
    }

    /** The topic name with anything that means something in arXiv's query syntax taken out, lower-cased. */
    static String phrase(String topicName) {
        if (topicName == null) {
            return "";
        }
        return NOT_QUERY_SAFE.matcher(topicName).replaceAll(" ").replaceAll("\\s+", " ").strip().toLowerCase(Locale.ROOT);
    }

    /** Teaching papers with the phrase in their title, most relevant first. */
    static URI queryUri(String phrase) {
        String query = "ti:\"" + phrase + "\" AND " + TEACHING_PAPERS;
        return URI.create(API_URL + "?search_query=" + URLEncoder.encode(query, StandardCharsets.UTF_8)
                + "&start=0&max_results=" + RESULTS + "&sortBy=relevance&sortOrder=descending");
    }

    /**
     * The first entry with a valid arXiv id, a plain-text title and an abstract long enough to
     * read. An arXiv error comes back as an entry whose id isn't a paper's, so it's skipped too.
     *
     * @throws IOException if the reply isn't Atom XML we can read
     */
    static Optional<Found> pick(String xml) throws IOException {
        Document doc = parse(xml);
        if (!ATOM.equals(doc.getDocumentElement().getNamespaceURI())
                || !"feed".equals(doc.getDocumentElement().getLocalName())) {
            throw new IOException("arXiv sent back something that isn't an Atom feed");
        }
        NodeList entries = doc.getElementsByTagNameNS(ATOM, "entry");
        for (int i = 0; i < entries.getLength(); i++) {
            Element entry = (Element) entries.item(i);
            String id = paperId(text(entry, "id"));
            String title = ReadingText.oneParagraph(text(entry, "title"));
            String summary = ReadingText.oneParagraph(text(entry, "summary"));
            if (id == null || title.isEmpty() || TEX.matcher(title).find() || TEX.matcher(summary).find()
                    || summary.toLowerCase(Locale.ROOT).contains("withdrawn")) {
                continue;
            }
            String cleanTitle = ReadingText.title(title);
            String extract = ReadingText.extract(summary);
            if (!cleanTitle.isEmpty() && !extract.isEmpty()) {
                return Optional.of(Found.paper(id, cleanTitle, extract));
            }
        }
        return Optional.empty();
    }

    /** "http://arxiv.org/abs/1312.3824v1" -> "1312.3824", or null if it isn't a paper's id. */
    static String paperId(String atomId) {
        Matcher m = ABS_ID.matcher(atomId.strip());
        if (!m.matches()) {
            return null;
        }
        String id = m.group(1);
        return Source.ARXIV_ID.matcher(id).matches() ? id : null;
    }

    private static String text(Element entry, String name) {
        NodeList nodes = entry.getElementsByTagNameNS(ATOM, name);
        return nodes.getLength() == 0 ? "" : nodes.item(0).getTextContent();
    }

    /**
     * Parses the reply with the protections OWASP's XXE cheat sheet lists for Java: no DOCTYPE at
     * all (so no entities, external or "billion laughs"), no external DTDs or schemas, no XInclude.
     */
    static Document parse(String xml) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            // without one, parse errors are also printed to stderr with bits of the reply
            builder.setErrorHandler(new DefaultHandler());
            return builder.parse(new InputSource(new StringReader(xml == null ? "" : xml)));
        } catch (SAXException e) {
            // the parser's message would quote the reply into our logs
            throw new IOException("arXiv sent back something that isn't XML we accept");
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("The XML parser can't be made safe", e);
        }
    }
}
