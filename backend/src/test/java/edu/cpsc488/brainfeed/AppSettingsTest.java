package edu.cpsc488.brainfeed;

import edu.cpsc488.brainfeed.llm.OllamaClient;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Checks how App reads its settings: real environment first, then .env, then the default.
class AppSettingsTest {

    private static App.Config settings(Map<String, String> environment, Map<String, String> dotEnv) {
        return new App.Config(dotEnv, environment::get);
    }

    private static App.Config fromDotEnv(Map<String, String> dotEnv) {
        return settings(Map.of(), dotEnv);
    }

    @Test
    void aRealEnvironmentVariableBeatsDotEnv() {
        App.Config config = settings(Map.of("DB_USER", "fromdocker"), Map.of("DB_USER", "fromfile"));
        assertEquals("fromdocker", config.get("DB_USER", "brainfeed"));
    }

    @Test
    void dotEnvIsUsedWhenTheEnvironmentDoesntHaveIt() {
        assertEquals("fromfile", fromDotEnv(Map.of("DB_USER", "fromfile")).get("DB_USER", "brainfeed"));
    }

    @Test
    void aBlankEnvironmentVariableDoesntHideDotEnv() {
        // docker compose passes "KEY=" through as an empty variable
        App.Config config = settings(Map.of("DB_USER", " "), Map.of("DB_USER", "fromfile"));
        assertEquals("fromfile", config.get("DB_USER", "brainfeed"));
    }

    @Test
    void blankOrMissingEverywhereMeansTheDefault() {
        // .env.example ships with blank lines like YOUTUBE_API_KEY=
        App.Config config = fromDotEnv(Map.of("YOUTUBE_API_KEY", ""));
        assertNull(config.get("YOUTUBE_API_KEY", null));
        assertEquals("brainfeed", config.get("DB_USER", "brainfeed"));
    }

    @Test
    void aMissingSecretStopsStartupAndSaysWhatToDo() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> fromDotEnv(Map.of("DB_PASSWORD", "")).require("DB_PASSWORD"));
        assertTrue(e.getMessage().contains("DB_PASSWORD is not set"), e.getMessage());
        assertTrue(e.getMessage().contains(".env.example"), e.getMessage());
    }

    @Test
    void aSetSecretIsReturned() {
        assertEquals("secret", fromDotEnv(Map.of("DB_PASSWORD", "secret")).require("DB_PASSWORD"));
    }

    @Test
    void portDefaultsTo7070() {
        assertEquals(7070, fromDotEnv(Map.of()).port("PORT", 7070));
    }

    @Test
    void portIsReadWithSpacesAround() {
        assertEquals(8080, fromDotEnv(Map.of("PORT", " 8080 ")).port("PORT", 7070));
    }

    @Test
    void aBadPortStopsStartupWithTheValue() {
        for (String bad : new String[] {"0", "65536", "-1", "seventy", "70.70"}) {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> fromDotEnv(Map.of("PORT", bad)).port("PORT", 7070));
            assertTrue(e.getMessage().contains("\"" + bad + "\""), e.getMessage());
        }
    }

    @Test
    void theLowestAndHighestPortsAreAllowed() {
        assertEquals(1, fromDotEnv(Map.of("PORT", "1")).port("PORT", 7070));
        assertEquals(65535, fromDotEnv(Map.of("PORT", "65535")).port("PORT", 7070));
    }

    @Test
    void noOllamaUrlTurnsSummariesOff() {
        assertNull(App.llm(fromDotEnv(Map.of())));
    }

    @Test
    void anOllamaUrlGivesAClientForTheChosenModel() {
        Object llm = App.llm(fromDotEnv(Map.of("OLLAMA_URL", "http://ollama:11434", "OLLAMA_MODEL", "qwen3:4b")));
        OllamaClient client = assertInstanceOf(OllamaClient.class, llm);
        assertEquals("qwen3:4b", client.model());
    }

    @Test
    void theDefaultModelIsGemma() {
        OllamaClient client = assertInstanceOf(OllamaClient.class,
                App.llm(fromDotEnv(Map.of("OLLAMA_URL", "http://ollama:11434"))));
        assertEquals("gemma4:e4b", client.model());
    }

    @Test
    void anOllamaUrlThatIsntHttpStopsStartup() {
        // file: or a bare host would either fail later on every summary or read local files
        for (String bad : new String[] {"ollama:11434", "file:///etc/passwd", "ftp://ollama"}) {
            assertThrows(IllegalStateException.class,
                    () -> App.llm(fromDotEnv(Map.of("OLLAMA_URL", bad))), bad);
        }
    }

    @Test
    void modelNamesLikeOllamasAreAccepted() {
        for (String good : new String[] {"gemma4:e4b", "qwen3:4b", "library/gemma4:e4b", "llama3.2", "phi-4_mini:latest"}) {
            OllamaClient client = assertInstanceOf(OllamaClient.class,
                    App.llm(fromDotEnv(Map.of("OLLAMA_URL", "http://ollama:11434", "OLLAMA_MODEL", good))), good);
            assertEquals(good, client.model());
        }
    }

    @Test
    void aMistypedModelNameStopsStartup() {
        // it goes into request bodies and the database, so anything odd is stopped, even with
        // summaries off
        for (String bad : new String[] {"gemma4 e4b", "gemma4:e4b\"", "gemma4:", "a:b:c", "x".repeat(81), "../x;rm"}) {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> App.llm(fromDotEnv(Map.of("OLLAMA_MODEL", bad))), bad);
            assertTrue(e.getMessage().contains("OLLAMA_MODEL"), e.getMessage());
        }
    }

    @Test
    void poolSizeDefaultsTo10() {
        assertEquals(10, fromDotEnv(Map.of()).intInRange("DB_POOL_SIZE", 10, 1, 100));
        // .env.example ships it blank
        assertEquals(10, fromDotEnv(Map.of("DB_POOL_SIZE", "")).intInRange("DB_POOL_SIZE", 10, 1, 100));
    }

    @Test
    void aNumberSettingIsReadWithSpacesAround() {
        assertEquals(20, fromDotEnv(Map.of("DB_POOL_SIZE", " 20 ")).intInRange("DB_POOL_SIZE", 10, 1, 100));
        assertEquals(1, fromDotEnv(Map.of("DB_POOL_SIZE", "1")).intInRange("DB_POOL_SIZE", 10, 1, 100));
        assertEquals(100, fromDotEnv(Map.of("DB_POOL_SIZE", "100")).intInRange("DB_POOL_SIZE", 10, 1, 100));
    }

    @Test
    void lettersOrJunkInANumberSettingStopStartupWithTheValue() {
        for (String bad : new String[] {"abc", "ten", "1.5", "-1", "0", "101", "99999999999999999999", "NaN", "1e2", "0x10"}) {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> fromDotEnv(Map.of("DB_POOL_SIZE", bad)).intInRange("DB_POOL_SIZE", 10, 1, 100), bad);
            assertTrue(e.getMessage().contains("DB_POOL_SIZE"), e.getMessage());
            assertTrue(e.getMessage().contains("from 1 to 100"), e.getMessage());
            assertTrue(e.getMessage().contains("\"" + bad + "\""), e.getMessage());
        }
    }

    @Test
    void aSecurityLogSizeThatIsntANumberStopsStartup() {
        // nothing is written until the first event, so building it touches no files
        assertNotNull(App.securityLogFile(fromDotEnv(Map.of("SECURITY_LOG_MAX_MB", "1"))));
        assertNotNull(App.securityLogFile(fromDotEnv(Map.of())));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> App.securityLogFile(fromDotEnv(Map.of("SECURITY_LOG_MAX_MB", "five"))));
        assertTrue(e.getMessage().contains("SECURITY_LOG_MAX_MB"), e.getMessage());
        assertThrows(IllegalStateException.class,
                () -> App.securityLogFile(fromDotEnv(Map.of("SECURITY_LOG_MAX_MB", "1001"))));
    }

    @Test
    void allowedOriginsAreSplitAndTrimmed() {
        assertEquals(Set.of("http://localhost:5173", "https://brainfeed.sru.edu"),
                App.allowedOrigins(fromDotEnv(Map.of("ALLOWED_ORIGINS", " http://localhost:5173 ,https://brainfeed.sru.edu,, "))));
        assertEquals(Set.of("http://localhost:5173"), App.allowedOrigins(fromDotEnv(Map.of())));
    }

    @Test
    void backgroundThreadsAreNamedDaemons() {
        // daemon, so a worker that's still running never keeps the JVM alive after shutdown
        Thread thread = App.daemonThread("feed-refresher").newThread(() -> { });
        assertTrue(thread.isDaemon());
        assertEquals("feed-refresher", thread.getName());
    }
}
