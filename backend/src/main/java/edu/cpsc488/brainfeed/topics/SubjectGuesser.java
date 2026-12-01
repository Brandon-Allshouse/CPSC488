package edu.cpsc488.brainfeed.topics;

import edu.cpsc488.brainfeed.feed.Topic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Picks where a new topic goes in microseconds, so adding doesn't wait on the LLM. It's a first
 * guess: {@link TopicReviewer} moves the topic later if the model knows better. In order:
 * <ol>
 *   <li>a word from the name that points at a seeded sub-subject ("CISSP" is a security
 *       certification, "Kubernetes" is DevOps)</li>
 *   <li>a word in the subject keyword list ("black holes" has "hole", so Space)</li>
 *   <li>a word shared with a topic or subject we have ("Organic Reactions" shares "reaction"
 *       with Chemical Reactions, so Chemistry)</li>
 *   <li>otherwise {@link #FALLBACK}</li>
 * </ol>
 * A subject found by 2 or 3 goes one level down when one of its seeded sub-subjects shares a word
 * with the name ("Spanish Verbs" goes to Languages, then Spanish). Words are tried from the last
 * one back, since an English name's main word is usually last: "French Revolution" is history,
 * not French. Only places that exist in the catalog are returned.
 */
final class SubjectGuesser {

    /** The catch-all subject seeded in R__schema.sql. */
    static final String FALLBACK = "Explore";

    // Words that say which seeded subject a topic belongs to, compared in singular form. Not
    // meant to be complete, just enough that common topics land in the right place right away.
    static final Map<String, Set<String>> KEYWORDS = Map.ofEntries(
            Map.entry("Space", Set.of("planet", "star", "galaxy", "hole", "nebula", "comet", "asteroid", "moon",
                    "mar", "jupiter", "saturn", "astronomy", "astrophysics", "rocket", "orbit", "nasa", "telescope",
                    "universe", "cosmo", "exoplanet", "supernova", "eclipse")),
            Map.entry("Math", Set.of("math", "algebra", "calculus", "geometry", "equation", "fraction", "matrix",
                    "matrice", "probability", "number", "integral", "derivative", "vector", "proof", "topology")),
            Map.entry("Programming", Set.of("coding", "code", "python", "java", "javascript", "typescript", "rust",
                    "c++", "c#", "react", "html", "css", "git", "api", "software", "algorithm", "programming",
                    "computer")),
            Map.entry("Cybersecurity", Set.of("security", "cybersecurity", "infosec", "malware", "phishing",
                    "ransomware", "antivirus", "password")),
            Map.entry("Information Technology", Set.of("comptia", "sysadmin")),
            Map.entry("AI and Data Science", Set.of("ai", "artificial")),
            Map.entry("Physics", Set.of("physics", "quantum", "gravity", "force", "energy", "motion", "optics",
                    "magnet", "particle", "nuclear", "atomic")),
            Map.entry("Chemistry", Set.of("chemistry", "chemical", "molecule", "element", "acid", "reaction",
                    "polymer", "compound", "bond")),
            Map.entry("Biology", Set.of("biology", "cell", "dna", "gene", "virus", "bacteria", "animal", "plant",
                    "insect", "bird", "mammal", "dinosaur", "shark", "anatomy", "brain", "evolution", "zoology",
                    "botany", "neuroscience")),
            Map.entry("History", Set.of("history", "war", "empire", "ancient", "medieval", "revolution", "dynasty",
                    "civilization", "roman", "greek", "egypt", "viking", "renaissance", "president")),
            Map.entry("Economics", Set.of("economics", "economy", "finance", "money", "stock", "investing", "tax",
                    "budget", "inflation", "crypto", "bitcoin", "trade")),
            Map.entry("Psychology", Set.of("psychology", "behavior", "emotion", "memory", "habit", "motivation",
                    "anxiety", "therapy", "personality")),
            Map.entry("Geography", Set.of("geography", "country", "map", "continent", "capital", "culture", "city")),
            Map.entry("Earth Science", Set.of("geology", "volcano", "earthquake", "rock", "mineral", "weather",
                    "climate", "ocean", "glacier", "tornado", "hurricane")),
            Map.entry("English", Set.of("english", "grammar", "writing", "essay", "literature", "poetry", "novel",
                    "shakespeare", "vocabulary", "reading")),
            Map.entry("Languages", Set.of("spanish", "french", "german", "japanese", "chinese", "mandarin", "korean",
                    "italian", "portuguese", "russian", "arabic", "hindi", "latin", "language", "sign")),
            Map.entry("Art", Set.of("art", "drawing", "painting", "sketching", "sculpture", "photography",
                    "design", "animation", "calligraphy", "pottery", "origami")),
            Map.entry("Music", Set.of("music", "guitar", "piano", "drum", "violin", "singing", "song", "chord",
                    "ukulele", "bass", "composing")),
            Map.entry("Health", Set.of("health", "nutrition", "fitness", "exercise", "diet", "sleep", "yoga",
                    "workout", "meditation", "medicine", "running")),
            Map.entry("Philosophy", Set.of("philosophy", "ethics", "logic", "stoicism", "existentialism", "plato",
                    "aristotle", "socrate")),
            Map.entry("Government", Set.of("government", "politics", "law", "constitution", "election", "civics",
                    "court", "democracy")),
            Map.entry("Engineering", Set.of("engineering", "robot", "robotics", "electronics", "electronic", "circuit", "bridge",
                    "mechanics", "arduino", "cad", "3d")),
            Map.entry("Business", Set.of("business", "marketing", "startup", "sale", "management", "accounting",
                    "leadership", "entrepreneurship")));

    // Words that name something only one seeded sub-subject covers: mostly exam and tool names,
    // which share no words with the field ("CISSP", "CCNA", "Kubernetes"). Singular form, like
    // KEYWORDS. Kept to names people really type; the review handles the rest.
    static final Map<String, Set<String>> SUB_KEYWORDS = Map.ofEntries(
            Map.entry("Security Certifications", Set.of("cissp", "cism", "cisa", "ccsp", "sscp", "cgrc", "crisc",
                    "isc2", "oscp", "ceh", "gsec", "giac", "security+", "cysa+", "pentest+", "casp+")),
            Map.entry("Ethical Hacking", Set.of("hacking", "hacker", "pentest", "pentesting", "ctf")),
            Map.entry("Cryptography", Set.of("cryptography", "encryption", "cipher")),
            Map.entry("Network Security", Set.of("firewall", "vpn")),
            Map.entry("Incident Response", Set.of("forensic", "siem")),
            Map.entry("Governance Risk and Compliance", Set.of("compliance", "gdpr", "hipaa")),
            Map.entry("Computer Networking", Set.of("networking", "ccna", "ccnp", "network+", "tcp", "subnet",
                    "router", "routing", "dns", "ethernet", "wifi")),
            Map.entry("Linux", Set.of("linux", "ubuntu", "unix", "bash")),
            Map.entry("IT Support", Set.of("a+", "helpdesk")),
            Map.entry("Cloud Computing", Set.of("aws", "azure", "gcp", "cloud", "serverless")),
            Map.entry("DevOps", Set.of("devop", "docker", "kubernete", "terraform", "ansible", "jenkin")),
            Map.entry("Databases", Set.of("sql", "mysql", "postgresql", "postgre", "mongodb", "database")),
            Map.entry("Deep Learning", Set.of("neural", "pytorch", "tensorflow")),
            Map.entry("Generative AI", Set.of("llm", "chatgpt", "gpt", "genai")),
            Map.entry("Data Analysis", Set.of("analytics", "tableau", "visualization")),
            Map.entry("Management", Set.of("pmp", "agile", "scrum")));

    // Too common to say anything about where a topic goes.
    private static final Set<String> STOP_WORDS = Set.of("and", "the", "for", "with", "basic", "intro",
            "introduction", "advanced", "how", "what", "learn", "learning", "beginner", "101", "exam",
            "certification", "certificate", "course", "fundamental");

    /** Static helpers only. */
    private SubjectGuesser() {
    }

    /**
     * Where a new topic called {@code name} should start: a subject or a seeded sub-subject, or
     * empty if there's none to use.
     */
    static Optional<Topic> guess(String name, List<Topic> catalog) {
        Map<String, Topic> subjects = new HashMap<>();
        Map<String, Topic> subSubjects = new HashMap<>();
        Map<Integer, Topic> byId = AiTopicRepository.byId(catalog);
        for (Topic topic : catalog) {
            if (topic.parentId() == null) {
                subjects.put(topic.name(), topic);
            } else if (AiTopicRepository.canHoldTopics(topic, byId)) {
                subSubjects.put(topic.name(), topic);
            }
        }
        String[] words = TopicNames.singularKey(name).split(" ");
        // A plain list, not Set.of, which throws on a name with a repeated word like "Bora Bora".
        List<String> nameWords = Arrays.asList(words);
        for (int i = words.length - 1; i >= 0; i--) {
            Optional<Topic> sub = lookUp(words[i], SUB_KEYWORDS, subSubjects);
            if (sub.isPresent()) {
                return sub;
            }
        }
        for (int i = words.length - 1; i >= 0; i--) {
            Optional<Topic> subject = lookUp(words[i], KEYWORDS, subjects);
            if (subject.isPresent()) {
                return Optional.of(narrow(subject.get(), nameWords, catalog));
            }
        }
        // Worked out once, not once per word.
        List<List<String>> topicWords = new ArrayList<>(catalog.size());
        for (Topic topic : catalog) {
            topicWords.add(Arrays.asList(TopicNames.singularKey(topic.name()).split(" ")));
        }
        for (int w = words.length - 1; w >= 0; w--) {
            String word = words[w];
            if (!meaningful(word)) {
                continue;
            }
            for (int i = 0; i < catalog.size(); i++) {
                Topic topic = catalog.get(i);
                if (FALLBACK.equals(topic.name()) || !topicWords.get(i).contains(word)) {
                    continue;
                }
                Topic subject = topic;
                while (subject != null && subject.parentId() != null) {
                    subject = byId.get(subject.parentId());
                }
                // Topics in Explore were never placed, so they don't tell us anything.
                if (subject != null && !FALLBACK.equals(subject.name())) {
                    return Optional.of(narrow(subject, nameWords, catalog));
                }
            }
        }
        return Optional.ofNullable(subjects.get(FALLBACK));
    }

    /** The place whose keywords include this word, if that place is in the catalog. */
    private static Optional<Topic> lookUp(String word, Map<String, Set<String>> keywords, Map<String, Topic> places) {
        for (Map.Entry<String, Set<String>> entry : keywords.entrySet()) {
            if (entry.getValue().contains(word) && places.containsKey(entry.getKey())) {
                return Optional.of(places.get(entry.getKey()));
            }
        }
        return Optional.empty();
    }

    /**
     * The subject's seeded sub-subject that shares a word with the name, or the subject. The word
     * has to be in only one of its sub-subjects: "security" is in three of Cybersecurity's, so
     * "Security Basics" stays at Cybersecurity instead of landing in whichever comes first.
     */
    private static Topic narrow(Topic subject, List<String> nameWords, List<Topic> catalog) {
        Map<String, List<Topic>> subsByWord = new HashMap<>();
        for (Topic topic : catalog) {
            if (topic.ai() || !Integer.valueOf(subject.id()).equals(topic.parentId())) {
                continue;
            }
            for (String word : TopicNames.singularKey(topic.name()).split(" ")) {
                List<Topic> subs = subsByWord.computeIfAbsent(word, w -> new ArrayList<>());
                if (!subs.contains(topic)) {
                    subs.add(topic);
                }
            }
        }
        for (int i = nameWords.size() - 1; i >= 0; i--) {
            List<Topic> subs = subsByWord.get(nameWords.get(i));
            if (meaningful(nameWords.get(i)) && subs != null && subs.size() == 1) {
                return subs.get(0);
            }
        }
        return subject;
    }

    /** At least 3 characters and not a stop word, so "and" or "intro" can't place a topic. */
    private static boolean meaningful(String word) {
        return word.length() >= 3 && !STOP_WORDS.contains(word);
    }
}
