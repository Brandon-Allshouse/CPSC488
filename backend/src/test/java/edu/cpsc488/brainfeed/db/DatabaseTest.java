package edu.cpsc488.brainfeed.db;

import edu.cpsc488.brainfeed.ApiException;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Transactions commit or roll back as they should, and a database outage is told apart from a bug.
class DatabaseTest {

    // Stand-ins for a real connection pool: they just write down which calls were made, in order.
    // There's no mocking library, and these tests shouldn't need a database.
    private final List<String> calls = new ArrayList<>();
    private boolean rollbackFails;

    // A data source whose one connection just records the calls made on it (and can fail on
    // rollback), so the tests can check the commit/rollback order without a real database.
    private DataSource fakeDataSource() {
        Connection conn = (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    String call = method.getName();
                    if (call.equals("setAutoCommit")) {
                        call += "(" + args[0] + ")";
                    }
                    calls.add(call);
                    if (call.equals("rollback") && rollbackFails) {
                        throw new SQLException("connection is broken");
                    }
                    return null;
                });
        return (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getConnection")) {
                        return conn;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    void commitsWhenTheWorkFinishes() {
        String result = Database.inTransaction(fakeDataSource(), conn -> "done");

        assertEquals("done", result);
        assertEquals(List.of("setAutoCommit(false)", "commit", "setAutoCommit(true)", "close"), calls);
    }

    @Test
    void rollsBackWhenAListIsFull() {
        // e.g. the 51st playlist: nothing from this request should be kept
        ApiException full = ApiException.conflict("You can have at most 50 playlists.");
        ApiException thrown = assertThrows(ApiException.class, () -> Database.inTransaction(fakeDataSource(), conn -> {
            throw full;
        }));

        assertSame(full, thrown);
        assertEquals(List.of("setAutoCommit(false)", "rollback", "setAutoCommit(true)", "close"), calls);
    }

    @Test
    void rollsBackAndWrapsDatabaseErrors() {
        SQLException duplicate = new SQLException("duplicate key", "23505");
        RuntimeException thrown = assertThrows(RuntimeException.class, () -> Database.inTransaction(fakeDataSource(), conn -> {
            throw duplicate;
        }));

        // PlaylistRepository looks at the cause to spot a duplicate name
        assertInstanceOf(SQLException.class, thrown.getCause());
        assertEquals("23505", ((SQLException) thrown.getCause()).getSQLState());
        assertEquals(List.of("setAutoCommit(false)", "rollback", "setAutoCommit(true)", "close"), calls);
    }

    @Test
    void aFailedRollbackDoesntHideTheOriginalError() {
        // a dropped connection fails the rollback too; the user must still get the 409, not a 500
        rollbackFails = true;
        ApiException full = ApiException.conflict("You can have at most 50 playlists.");
        ApiException thrown = assertThrows(ApiException.class, () -> Database.inTransaction(fakeDataSource(), conn -> {
            throw full;
        }));

        assertSame(full, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertEquals("connection is broken", thrown.getSuppressed()[0].getMessage());
        assertEquals(List.of("setAutoCommit(false)", "rollback", "setAutoCommit(true)", "close"), calls);
    }

    @Test
    void knowsWhenTheDatabaseIsUnreachable() {
        // the pool timing out, wrapped the way repositories wrap SQLExceptions
        assertTrue(Database.isUnreachable(new RuntimeException(new SQLTransientConnectionException("timed out"))));
        // Postgres: connection refused or broken (class 08), and the server shutting down
        assertTrue(Database.isUnreachable(new SQLException("refused", "08001")));
        assertTrue(Database.isUnreachable(new RuntimeException(new SQLException("gone", "08006"))));
        assertTrue(Database.isUnreachable(new SQLException("shutting down", "57P01")));
    }

    @Test
    void ordinaryErrorsAreNotOutages() {
        assertFalse(Database.isUnreachable(null));
        assertFalse(Database.isUnreachable(new IllegalStateException("bug")));
        // a bad query or a constraint violation is our problem, not the database being down
        assertFalse(Database.isUnreachable(new RuntimeException(new SQLException("syntax error", "42601"))));
        assertFalse(Database.isUnreachable(new SQLException("duplicate key", "23505")));
        assertFalse(Database.isUnreachable(new SQLException("no state")));
    }

    @Test
    void aCauseChainThatLoopsDoesntHang() {
        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);
        assertFalse(Database.isUnreachable(a));
    }
}
