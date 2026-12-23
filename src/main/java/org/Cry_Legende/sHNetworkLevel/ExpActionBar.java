package org.Cry_Legende.sHNetworkLevel;

import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.ChatColor;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Barre d'action montrée au joueur connecté après un gain d'exp de network qui ne le fait pas changer de niveau :
 * son niveau, la barre de progression et son exp sur le seuil du niveau suivant. Plusieurs gains rapprochés donnent une
 * seule barre, avec l'état final, et un joueur n'en reçoit pas plus d'une par intervalle.
 *
 * <p>Les gains arrivent depuis plusieurs fils (écouteurs de région) : l'état de chaque joueur n'est modifié que dans
 * {@code ConcurrentHashMap.compute}.</p>
 */
final class ExpActionBar {

    /** Dernier état connu d'un joueur et ce qui est déjà programmé pour lui. */
    private static final class State {
        int level;
        int exp;
        // Exp d'avant les gains que la barre en attente montre
        int from;
        // Une barre est programmée : les gains suivants ne font que mettre à jour l'état à montrer
        boolean pending;
        // L'état est à montrer ; faux après un passage de niveau, qui a son propre message
        boolean show;
        long lastShown;
    }

    private final SHNetworkLevel plugin;
    private final ConcurrentHashMap<UUID, State> states = new ConcurrentHashMap<>();

    ExpActionBar(SHNetworkLevel plugin) {
        this.plugin = plugin;
    }

    /** Gain d'exp sans changement de niveau : programme la barre avec l'état du joueur après le gain. */
    void gain(Player player, int level, int exp, int before) {
        FileConfiguration config = plugin.getConfig();
        if (!config.getBoolean("barre-action.actif", true)) {
            return;
        }
        long interval = Math.max(0L, config.getLong("barre-action.intervalle-secondes", 3L)) * 1000L;
        long group = Math.max(1L, config.getLong("barre-action.regroupement-ticks", 10L));
        long now = System.currentTimeMillis();
        long[] delay = {-1L};
        states.compute(player.getUniqueId(), (id, known) -> {
            State state = known != null ? known : new State();
            // Gains regroupés : la couleur du gain part d'avant le premier ; après un niveau, de zéro
            if (!state.show) {
                state.from = before;
            } else if (state.level != level) {
                state.from = 0;
            }
            state.level = level;
            state.exp = exp;
            state.show = true;
            if (!state.pending) {
                state.pending = true;
                long wait = Math.max(0L, state.lastShown + interval - now);
                // Un tick de marge : le délai en ticks part du tick en cours, pas de cette milliseconde
                delay[0] = Math.max(group, wait == 0L ? 1L : (wait + 49L) / 50L + 1L);
            }
            return state;
        });
        if (delay[0] >= 0) {
            player.getScheduler().runDelayed(plugin, task -> show(player), null, delay[0]);
        }
    }

    /** Passage de niveau : la barre en attente ne montrerait plus le bon état, elle n'est pas affichée. */
    void cancel(Player player) {
        states.computeIfPresent(player.getUniqueId(), (id, state) -> {
            state.show = false;
            return state;
        });
    }

    void forget(UUID id) {
        states.remove(id);
    }

    void clear() {
        states.clear();
    }

    private void show(Player player) {
        int[][] holder = {null};
        states.computeIfPresent(player.getUniqueId(), (id, state) -> {
            state.pending = false;
            if (state.show) {
                state.show = false;
                state.lastShown = System.currentTimeMillis();
                holder[0] = new int[] {state.level, state.exp, state.from};
            }
            return state;
        });
        int[] shown = holder[0];
        if (shown == null || !player.isOnline()) {
            return;
        }
        String template = plugin.msg("barre-action", "&bNiveau %level% %progressbar% &b%exp%&7/&b%expneeded% exp");
        if (template.isEmpty()) {
            return;
        }
        int needed = plugin.getExpForNextLevel(shown[0]);
        String text = template
            .replace("%level%", number(shown[0]))
            .replace("%exp%", number(shown[1]))
            .replace("%expneeded%", number(needed))
            .replace("%progressbar%", plugin.buildProgressBar(shown[2], shown[1], needed,
                plugin.getConfig().getString("barre-action.couleur-gain", "&d")));
        player.sendActionBar(LegacyComponentSerializer.legacySection().deserialize(ChatColor.translateAlternateColorCodes('&', text)));
    }

    /** Nombre avec une espace entre les milliers, comme partout sur le serveur : 1 234. */
    static String number(long value) {
        DecimalFormatSymbols symbols = new DecimalFormatSymbols(Locale.ROOT);
        symbols.setGroupingSeparator(' ');
        return new DecimalFormat("#,##0", symbols).format(value);
    }
}
