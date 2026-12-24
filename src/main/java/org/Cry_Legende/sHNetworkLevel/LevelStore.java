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
 * Un changement part toujours de la ligne lue en base à l'instant, jamais du cache, et ne l'écrit que si personne ne l'a changée
 * entre-temps : un gain donné au même moment sur un autre serveur n'est ni perdu ni compté deux fois. Quand la base ne répond
 * pas, il attend et se rejoue plus tard, avec ceux du même joueur derrière lui ; les autres joueurs ne l'attendent pas. Le cache
 * ne sert qu'à l'affichage : ses valeurs ne sont jamais modifiées, elles sont remplacées une fois la base écrite.
 */
final class LevelStore {

    /** La table des niveaux. */
    interface Table {
        /** Valeurs du joueur, null s'il n'a pas de ligne. */
        PlayerData read(String name) throws SQLException;

        /** Crée la ligne d'un nouveau joueur, sans toucher à celle qui existerait déjà. */
        void create(String name, PlayerData data) throws SQLException;

        /** Écrit {@code after} si la ligne vaut encore {@code before} ; faux si elle a changé depuis sa lecture. */
        boolean replace(String name, PlayerData before, PlayerData after) throws SQLException;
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
        // Dernière écriture demandée à la base : si sa réponse s'est perdue, elle est peut-être passée quand même
        PlayerData before;
        PlayerData after;

        Change(Predicate<PlayerData> rule, Outcome outcome) {
            this.rule = rule;
            this.outcome = outcome;
        }
    }

    /** Lectures de suite d'une ligne qu'un autre serveur change à chaque fois, avant de traiter la base comme en panne. */
    private static final int COLLISIONS = 20;

    private final Table table;
    private final Supplier<PlayerData> defaults;
    private final int retries;
    private final long retryMillis;
    private final Logger log;
    private final Map<String, PlayerData> cache = new ConcurrentHashMap<>();
    // Changements en cours par joueur : le premier attend parfois un nouvel essai, les suivants attendent derrière lui
    private final Map<String, Deque<Change>> pending = new ConcurrentHashMap<>();
    private volatile Thread worker;
    private final ScheduledExecutorService thread = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread t = new Thread(task, "SHNetworkLevel-niveaux");
        t.setDaemon(true);
        worker = t;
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

    /** Vrai si le joueur a une ligne en base : il est déjà venu sur un des serveurs. */
    boolean exists(String name) throws SQLException {
        return table.read(name) != null;
    }

    /** Valeurs du joueur, lues en base s'il n'est pas en cache. */
    CompletableFuture<PlayerData> load(String name) {
        PlayerData cached = cache.get(name);
        return cached != null ? CompletableFuture.completedFuture(cached) : refresh(name);
    }

    /**
     * Valeurs du joueur relues en base, même s'il est en cache : un autre serveur a pu les changer. Une lecture ratée termine en
     * erreur et laisse le cache tel quel.
     */
    CompletableFuture<PlayerData> refresh(String name) {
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
        if (Thread.currentThread() != worker) {
            thread.execute(() -> change(name, rule, outcome));
            return;
        }
        // Demandé depuis une tâche de ce fil : tout de suite, un arrêt commencé entre-temps n'accepte plus de nouvelle tâche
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
        try {
            for (int i = 0; i < COLLISIONS; i++) {
                PlayerData row = read(name);
                // La ligne vaut ce que l'essai d'avant écrivait : il était passé, le rejouer donnerait le gain deux fois
                if (change.after == null || !row.same(change.after)) {
                    PlayerData after = new PlayerData(row.level, row.exp);
                    if (!change.rule.test(after)) {
                        change.outcome.invalid();
                        return true;
                    }
                    change.before = row;
                    change.after = after;
                    if (!after.same(row) && !table.replace(name, row, after)) {
                        change.after = null; // changée par un autre serveur depuis la lecture : on repart de sa valeur
                        continue;
                    }
                }
                cache.put(name, change.after);
                change.outcome.done(change.before, change.after);
                return true;
            }
            throw new SQLException("la ligne de " + name + " change sans arrêt");
        } catch (SQLException e) {
            if (change.failures++ < retries) {
                return false;
            }
            change.outcome.abandoned(e);
            return true;
        }
    }

    /** La ligne telle qu'elle est en base à l'instant, créée si elle manque ; le cache la suit. */
    private PlayerData read(String name) throws SQLException {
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
