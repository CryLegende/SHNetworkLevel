package org.Cry_Legende.sHNetworkLevel;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Changements dans l'ordre, un seul à la fois, jamais écrits à partir d'une lecture ratée. */
class LevelStoreTest {

    /** Table en mémoire, dont les prochaines lectures ou écritures d'un joueur peuvent échouer. */
    private static final class FakeTable implements LevelStore.Table {
        final Map<String, PlayerData> rows = new ConcurrentHashMap<>();
        final Map<String, Integer> readFailures = new ConcurrentHashMap<>();
        final Map<String, Integer> writeFailures = new ConcurrentHashMap<>();
        // Écritures faites dont la réponse se perd
        final Map<String, Integer> lostAnswers = new ConcurrentHashMap<>();
        final List<String> writes = Collections.synchronizedList(new ArrayList<>());

        private static void fail(Map<String, Integer> failures, String name) throws SQLException {
            int left = failures.getOrDefault(name, 0);
            if (left > 0) {
                failures.put(name, left - 1);
                throw new SQLException("base absente");
            }
        }

        @Override
        public PlayerData read(String name) throws SQLException {
            fail(readFailures, name);
            PlayerData row = rows.get(name);
            return row == null ? null : new PlayerData(row.level, row.exp);
        }

        @Override
        public void create(String name, PlayerData data) {
            rows.putIfAbsent(name, new PlayerData(data.level, data.exp));
        }

        @Override
        public boolean replace(String name, PlayerData before, PlayerData after) throws SQLException {
            fail(writeFailures, name);
            boolean[] done = {false};
            rows.computeIfPresent(name, (id, row) -> {
                done[0] = row.same(before);
                return done[0] ? new PlayerData(after.level, after.exp) : row;
            });
            if (done[0]) {
                writes.add(name + " " + after.level + "/" + after.exp);
            }
            fail(lostAnswers, name);
            return done[0];
        }
    }

    private static final int RETRIES = 3;
    private final FakeTable table = new FakeTable();
    private final LevelStore store = new LevelStore(table, () -> new PlayerData(0, 0), RETRIES, 30, Logger.getLogger("test"));
    private final List<String> events = Collections.synchronizedList(new ArrayList<>());

    @AfterEach
    void close() {
        store.close(5);
    }

    // 100 d'exp par niveau
    private static Predicate<PlayerData> give(int amount) {
        return data -> LevelRules.applyExp(data, "give", amount, level -> 100);
    }

    private static Predicate<PlayerData> setLevel(int level) {
        return data -> LevelRules.applyLevel(data, "set", level);
    }

    private LevelStore.Outcome note(String id, CountDownLatch latch) {
        return new LevelStore.Outcome() {
            @Override
            public void done(PlayerData before, PlayerData after) {
                for (int level = before.level + 1; level <= after.level; level++) {
                    events.add("niveau " + level);
                }
                events.add(id);
                latch.countDown();
            }

            @Override
            public void invalid() {
                events.add(id + " invalide");
                latch.countDown();
            }

            @Override
            public void abandoned(Exception cause) {
                events.add(id + " abandonné");
                latch.countDown();
            }
        };
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(10, TimeUnit.SECONDS));
    }

    private void assertRow(String name, int level, int exp) {
        assertEquals(level + "/" + exp, table.rows.get(name).level + "/" + table.rows.get(name).exp);
    }

    @Test
    void simultaneousGainsAllCountAndEachLevelIsWonOnce() throws Exception {
        table.rows.put("Bob", new PlayerData(2, 50));
        CountDownLatch latch = new CountDownLatch(800);
        List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            Thread thread = new Thread(() -> {
                for (int i = 0; i < 100; i++) {
                    store.change("Bob", give(1), note("g", latch));
                }
            });
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        await(latch);
        // 50 + 800 = 850 : huit niveaux et 50 d'exp
        assertRow("Bob", 10, 50);
        for (int level = 3; level <= 10; level++) {
            assertEquals(1, Collections.frequency(events, "niveau " + level), "niveau " + level);
        }
    }

    @Test
    void failedReadIsRetriedAndNeverWritten() throws Exception {
        table.rows.put("Bob", new PlayerData(12, 40));
        table.readFailures.put("Bob", RETRIES);
        CountDownLatch latch = new CountDownLatch(1);
        store.change("Bob", give(10), note("g", latch));
        await(latch);
        assertEquals(List.of("Bob 12/50"), table.writes);
        assertEquals(List.of("g"), events);
    }

    @Test
    void abandonedAfterTheLastRetryLeavesTheRowUntouched() throws Exception {
        table.rows.put("Bob", new PlayerData(12, 40));
        table.readFailures.put("Bob", RETRIES + 1);
        CountDownLatch latch = new CountDownLatch(2);
        store.change("Bob", give(10), note("perdu", latch));
        store.change("Bob", give(5), note("suivant", latch));
        await(latch);
        assertEquals(List.of("perdu abandonné", "suivant"), events);
        assertRow("Bob", 12, 45);
        assertEquals(1, table.writes.size());
    }

    @Test
    void failedWriteIsRetriedWithoutCountingTwice() throws Exception {
        table.rows.put("Bob", new PlayerData(0, 90));
        table.writeFailures.put("Bob", 2);
        CountDownLatch latch = new CountDownLatch(1);
        store.change("Bob", give(20), note("g", latch));
        await(latch);
        assertRow("Bob", 1, 10);
        assertEquals(List.of("niveau 1", "g"), events);
        assertEquals(1, store.cached("Bob").level);
    }

    @Test
    void orderIsKeptBehindARetryAndOtherPlayersDoNotWait() throws Exception {
        table.rows.put("Bob", new PlayerData(5, 95));
        table.readFailures.put("Bob", 2);
        CountDownLatch latch = new CountDownLatch(3);
        store.change("Bob", give(10), note("bob give", latch));
        store.change("Bob", setLevel(1), note("bob set", latch));
        store.change("Eve", give(10), note("eve", latch));
        await(latch);
        assertEquals("eve", events.get(0));
        assertEquals(List.of("eve", "niveau 6", "bob give", "bob set"), events);
        assertRow("Bob", 1, 5);
    }

    @Test
    void failedLoadLeavesNothingInCache() throws Exception {
        table.rows.put("Bob", new PlayerData(12, 40));
        table.readFailures.put("Bob", 1);
        assertThrows(Exception.class, () -> store.load("Bob").get(5, TimeUnit.SECONDS));
        assertNull(store.cached("Bob"));
        assertEquals(12, store.load("Bob").get(5, TimeUnit.SECONDS).level);
    }

    /** Un autre serveur, avec sa propre mémoire, branché sur la même table. */
    private LevelStore otherServer() {
        return new LevelStore(table, () -> new PlayerData(0, 0), RETRIES, 30, Logger.getLogger("test"));
    }

    @Test
    void aGainOnAnotherServerIsNeverOverwritten() throws Exception {
        table.rows.put("Bob", new PlayerData(5, 10));
        LevelStore lobby = otherServer();
        try {
            assertEquals(10, lobby.load("Bob").get(5, TimeUnit.SECONDS).exp);
            CountDownLatch here = new CountDownLatch(1);
            store.change("Bob", give(50), note("opale", here));
            await(here);
            CountDownLatch there = new CountDownLatch(1);
            lobby.change("Bob", give(10), note("lobby", there));
            await(there);
            assertRow("Bob", 5, 70);
        } finally {
            lobby.close(5);
        }
    }

    @Test
    void twoServersAtOnceLoseNothingAndEachLevelIsWonOnce() throws Exception {
        table.rows.put("Bob", new PlayerData(2, 50));
        LevelStore lobby = otherServer();
        try {
            CountDownLatch latch = new CountDownLatch(800);
            List<Thread> threads = new ArrayList<>();
            for (LevelStore server : List.of(store, lobby)) {
                Thread thread = new Thread(() -> {
                    for (int i = 0; i < 400; i++) {
                        server.change("Bob", give(1), note("g", latch));
                    }
                });
                threads.add(thread);
                thread.start();
            }
            for (Thread thread : threads) {
                thread.join();
            }
            await(latch);
            assertRow("Bob", 10, 50);
            for (int level = 3; level <= 10; level++) {
                assertEquals(1, Collections.frequency(events, "niveau " + level), "niveau " + level);
            }
        } finally {
            lobby.close(5);
        }
    }

    @Test
    void aWriteWhoseAnswerWasLostIsNotPlayedAgain() throws Exception {
        table.rows.put("Bob", new PlayerData(0, 90));
        table.lostAnswers.put("Bob", 1);
        CountDownLatch latch = new CountDownLatch(1);
        store.change("Bob", give(20), note("g", latch));
        await(latch);
        assertRow("Bob", 1, 10);
        assertEquals(List.of("niveau 1", "g"), events);
        assertEquals(1, table.writes.size());
    }

    @Test
    void refreshSeesWhatAnotherServerWrote() throws Exception {
        table.rows.put("Bob", new PlayerData(5, 10));
        assertEquals(5, store.load("Bob").get(5, TimeUnit.SECONDS).level);
        table.rows.put("Bob", new PlayerData(6, 0));
        assertEquals(5, store.load("Bob").get(5, TimeUnit.SECONDS).level);
        assertEquals(6, store.refresh("Bob").get(5, TimeUnit.SECONDS).level);
        assertEquals(6, store.cached("Bob").level);
        assertTrue(store.exists("Bob"));
        assertFalse(store.exists("Eve"));
        assertFalse(table.rows.containsKey("Eve"));
    }

    @Test
    void unknownActionWritesNothing() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        store.change("Bob", data -> LevelRules.applyLevel(data, "autre", 3), note("x", latch));
        await(latch);
        assertEquals(List.of("x invalide"), events);
        assertTrue(table.writes.isEmpty());
    }

    @Test
    void closeWritesWhatIsAskedAndNamesWhatIsStillWaiting() {
        LevelStore slow = new LevelStore(table, () -> new PlayerData(0, 0), RETRIES, 60_000, Logger.getLogger("test"));
        table.readFailures.put("Bob", 1);
        CountDownLatch latch = new CountDownLatch(2);
        slow.change("Bob", give(10), note("bob", latch));
        slow.change("Eve", give(10), note("eve", latch));
        assertEquals(Set.of("Bob"), slow.close(1));
        assertRow("Eve", 0, 10);
        assertFalse(table.rows.containsKey("Bob"));
    }

    /** Le chemin des commandes : une tâche vérifie le joueur, puis demande le changement. L'arrêt arrive entre les deux. */
    @Test
    void closeWritesTheChangeOfACommandStillBeingChecked() throws Exception {
        CountDownLatch checking = new CountDownLatch(1);
        CountDownLatch stopping = new CountDownLatch(1);
        CountDownLatch latch = new CountDownLatch(1);
        store.execute(() -> {
            checking.countDown();
            try {
                assertTrue(stopping.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            store.change("Eve", give(10), note("eve", latch));
        });
        await(checking);
        Thread stop = new Thread(() -> store.close(10));
        stop.start();
        while (stop.getState() != Thread.State.TIMED_WAITING) {
            Thread.sleep(5); // close() attend le fil : il n'accepte plus de tâche
        }
        stopping.countDown();
        stop.join();
        assertRow("Eve", 0, 10);
        assertEquals(List.of("eve"), events);
    }
}
