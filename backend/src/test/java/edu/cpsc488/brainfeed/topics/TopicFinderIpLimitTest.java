package edu.cpsc488.brainfeed.topics;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

// The per-IP hourly limit, called directly so the test can pick the client's address.
class TopicFinderIpLimitTest {

    TopicFinder finder;
    long[] users;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        finder = new TopicFinder(new AiTopicRepository(TestDatabase.get()));
        // enough accounts that the per-account limit (60 an hour) never gets in the way
        users = new long[3];
        for (int i = 0; i < users.length; i++) {
            users[i] = TestDatabase.addUser("testuser" + i);
        }
    }

    @Test
    void ipv6AddressesInOneSlash64ShareTheLimit() {
        // a new address from the same /64 for every request, which one home can easily do
        for (int i = 0; i < TopicFinder.REQUESTS_PER_HOUR_PER_IP; i++) {
            String ip = "2001:db8:1:2::" + Integer.toHexString(i + 1);
            long user = users[i % users.length];
            assertDoesNotThrow(() -> finder.find(user, ip, "Math", false));
        }
        ApiException refused = assertThrows(ApiException.class, () -> finder.find(users[0], "2001:db8:1:2::ffff", "Math", false));
        assertEquals(429, refused.status());
        // a different /64 has its own count
        assertDoesNotThrow(() -> finder.find(users[0], "2001:db8:1:3::1", "Math", false));
    }
}
