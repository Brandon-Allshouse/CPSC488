package edu.cpsc488.brainfeed.auth;

import javax.sql.DataSource;
import java.time.Clock;

/** Two-step verification wired for tests, with fixed keys (the pepper matches the tests' PasswordHasher). */
public final class TestMfa {

    public static final byte[] KEY = new byte[32];
    public static final byte[] PEPPER = new byte[32];

    static {
        for (int i = 0; i < KEY.length; i++) {
            KEY[i] = (byte) (i + 1);
        }
    }

    private TestMfa() {
    }

    public static Mfa service(DataSource data) {
        return new Mfa(new MfaRepository(data), KEY, PEPPER);
    }

    static Mfa service(DataSource data, Clock clock) {
        return new Mfa(new MfaRepository(data), KEY, PEPPER, clock);
    }
}
