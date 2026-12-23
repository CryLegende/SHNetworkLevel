package org.Cry_Legende.sHNetworkLevel;

import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Niveaux des joueurs, en base et en cache. Un seul fil lit et écrit la base, dans l'ordre des demandes : deux gains du même
 * joueur au même instant s'ajoutent, et chaque niveau n'est gagné qu'une fois.
 * <p>
 * Un changement part toujours d'une valeur vraiment lue. Quand la base ne répond pas, il attend et se rejoue plus tard, avec
 * ceux du même joueur derrière lui ; les autres joueurs ne l'attendent pas. Les valeurs du cache ne sont jamais modifiées,
 * elles sont remplacées une fois la base écrite.
 */
final class LevelStore {

    /** La table des niveaux. */
    interface Table {
        /** Valeurs du joueur, null s'il n'a pas de ligne. */
        PlayerData read(String name) throws SQLException;

        /** Crée la ligne d'un nouveau joueur, sans toucher à celle qui existerait déjà. */
        void create(String name, PlayerData data) throws SQLException;

        void write(String name, PlayerData data) throws SQLException;
    }

    /** Suite d'un changement, appelée sur le fil des niveaux. */
    interface Outcome {
        void done(PlayerData before, PlayerData after);

        /** Action inconnue : rien n'a changé. */
        void invalid();

        /** La base n'a répondu à aucun essai : rien n'a changé. */
        void abandoned(Exception cause);
    }

    private static final class Change {
        final Predicate<PlayerData> rule;
        final Outcome outcome;
        int failures;

        Change(Predicate<PlayerData> rule, Outcome outcome) {
            this.rule = rule;
            this.outcome = outcome;
        }
    }

    private final Table table;
    private final Supplier<PlayerData> defaults;
    private final int retries;
    private final long retryMillis;
    private final Logger log;
    private final Map<String, PlayerData> cache = new ConcurrentHashMap<>();
    // Changements en cours par joueur : le premier attend parfois un nouvel essai, les suivants attendent derrière lui
    private final Map<String, Deque<Change>> pending = new ConcurrentHashMap<>();
    private final ScheduledExecutorService thread = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread t = new Thread(task, "SHNetworkLevel-niveaux");
        t.setDaemon(true);
        return t;
    });

    /**
     * @param defaults    valeurs d'un joueur sans ligne en base
     * @param retries     nouveaux essais d'un changement quand la base ne répond pas
     * @param retryMillis attente avant chaque nouvel essai
     */
    LevelStore(Table table, Supplier<PlayerData> defaults, int retries, long retryMillis, Logger log) {
        this.table = table;
        this.defaults = defaults;
        this.retries = retries;
        this.retryMillis = retryMillis;
        this.log = log;
    }

    /** Valeurs en cache, null si le joueur n'est pas chargé. */
    PlayerData cached(String name) {
        return cache.get(name);
    }

    void forget(String name) {
        cache.remove(name);
    }

    /** Valeurs du joueur, lues en base s'il n'est pas en cache. Une lecture ratée termine en erreur et ne laisse rien en cache. */
    CompletableFuture<PlayerData> load(String name) {
        PlayerData cached = cache.get(name);
        if (cached != null) {
            return CompletableFuture.completedFuture(cached);
        }
        CompletableFuture<PlayerData> result = new CompletableFuture<>();
        try {
            thread.execute(() -> {
                try {
                    result.complete(read(name));
                } catch (SQLException | RuntimeException e) {
                    result.completeExceptionally(e);
                }
            });
        } catch (RejectedExecutionException e) {
            result.completeExceptionally(e); // plugin en cours d'arrêt
        }
        return result;
    }

    /** Joue une tâche sur le fil des niveaux, après tout ce qui a déjà été demandé. */
    void execute(Runnable task) {
        thread.execute(() -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                log.log(Level.SEVERE, "Changement de niveau en erreur", e);
            }
        });
    }

    /**
     * Change les valeurs d'un joueur, après les changements déjà demandés.
     *
     * @param rule modifie les valeurs qu'on lui donne ; faux si l'action n'existe pas
     */
    void change(String name, Predicate<PlayerData> rule, Outcome outcome) {
        thread.execute(() -> {
            Deque<Change> queue = pending.get(name);
            boolean waiting = queue != null;
            if (!waiting) {
                queue = new ArrayDeque<>();
                pending.put(name, queue);
            }
            queue.add(new Change(rule, outcome));
            if (!waiting) {
                run(name, queue);
            }
        });
    }

    /** Joue les changements d'un joueur dans l'ordre ; s'arrête à celui que la base refuse, jusqu'à son prochain essai. */
    private void run(String name, Deque<Change> queue) {
        for (Change change; (change = queue.peek()) != null; queue.poll()) {
            try {
                if (!apply(name, change)) {
                    thread.schedule(() -> run(name, queue), retryMillis, TimeUnit.MILLISECONDS);
                    return;
                }
            } catch (RejectedExecutionException e) {
                return; // arrêt : plus de nouvel essai, close() nomme ce joueur
            } catch (RuntimeException e) {
                log.log(Level.SEVERE, "Changement de niveau de " + name + " en erreur", e);
            }
        }
        pending.remove(name);
    }

    /** @return faux si la base n'a pas répondu et qu'il reste un essai */
    private boolean apply(String name, Change change) {
        PlayerData before;
        PlayerData after;
        try {
            before = read(name);
            after = new PlayerData(before.level, before.exp);
            if (!change.rule.test(after)) {
                change.outcome.invalid();
                return true;
            }
            table.write(name, after);
        } catch (SQLException e) {
            if (change.failures++ < retries) {
                return false;
            }
            change.outcome.abandoned(e);
            return true;
        }
        cache.put(name, after);
        change.outcome.done(before, after);
        return true;
    }

    private PlayerData read(String name) throws SQLException {
        PlayerData cached = cache.get(name);
        if (cached != null) {
            return cached;
        }
        PlayerData data = table.read(name);
        if (data == null) {
            data = defaults.get();
            table.create(name, data);
        }
        cache.put(name, data);
        return data;
    }

    /**
     * Arrêt : ce qui est déjà demandé est écrit, pendant {@code seconds} secondes au plus.
     *
     * @return les joueurs dont un changement attendait encore la base
     */
    Set<String> close(long seconds) {
        thread.shutdown();
        try {
            if (!thread.awaitTermination(seconds, TimeUnit.SECONDS)) {
                thread.shutdownNow();
            }
        } catch (InterruptedException e) {
            thread.shutdownNow();
            Thread.currentThread().interrupt();
        }
        return Set.copyOf(pending.keySet());
    }
}
