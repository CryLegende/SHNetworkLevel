package org.Cry_Legende.sHNetworkLevel;

import me.clip.placeholderapi.PlaceholderAPI;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.Cry_Legende.socle.Couleurs;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Bonus d'exp de network des cosmétiques équipés (section bonus de config.yml). Chaque source est un placeholder : elle
 * est active quand il rend autre chose qu'une des valeurs vides. Sans PlaceholderAPI, ou sans le plugin qui fournit le
 * placeholder (il revient alors tel quel), la source reste inactive.
 */
final class CosmeticBonus {

    record Source(String id, String name, String placeholder, int percent) {
    }

    static final CosmeticBonus NONE = new CosmeticBonus(false, Map.of(), Set.of());

    private final boolean enabled;
    private final Map<String, Source> sources;
    private final Set<String> emptyValues;
    private final Set<String> failed = ConcurrentHashMap.newKeySet();

    private CosmeticBonus(boolean enabled, Map<String, Source> sources, Set<String> emptyValues) {
        this.enabled = enabled;
        this.sources = sources;
        this.emptyValues = emptyValues;
    }

    static CosmeticBonus read(ConfigurationSection section) {
        if (section == null) {
            return NONE;
        }
        Set<String> empty = new TreeSet<>();
        for (String value : section.getStringList("valeurs-vides")) {
            empty.add(value.strip().toLowerCase(Locale.ROOT));
        }
        Map<String, Source> sources = new LinkedHashMap<>();
        ConfigurationSection list = section.getConfigurationSection("sources");
        if (list != null) {
            for (String id : list.getKeys(false)) {
                ConfigurationSection source = list.getConfigurationSection(id);
                if (source == null) {
                    continue;
                }
                String placeholder = source.getString("placeholder", "").strip();
                int percent = Math.max(0, source.getInt("pourcentage", 0));
                if (!placeholder.isEmpty() && percent > 0) {
                    String key = id.toLowerCase(Locale.ROOT);
                    sources.put(key, new Source(key, source.getString("nom", id), placeholder, percent));
                }
            }
        }
        return new CosmeticBonus(section.getBoolean("actif", true), sources, empty);
    }

    boolean enabled() {
        return enabled && !sources.isEmpty();
    }

    List<Source> sources() {
        return new ArrayList<>(sources.values());
    }

    Source source(String id) {
        return sources.get(id.toLowerCase(Locale.ROOT));
    }

    /** Pourcentage total des sources actives du joueur, 0 si le bonus est coupé. */
    int percent(Player player) {
        if (!enabled() || player == null) {
            return 0;
        }
        int total = 0;
        for (Source source : sources.values()) {
            if (active(player, source)) {
                total += source.percent();
            }
        }
        return total;
    }

    boolean active(Player player, Source source) {
        if (!enabled || player == null || !Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            return false;
        }
        String result;
        try {
            result = PlaceholderAPI.setPlaceholders(player, source.placeholder());
        } catch (RuntimeException | LinkageError e) {
            // le cosmétique en panne d'un autre plugin ne compte pas, mais le gain du joueur lui est quand même donné
            if (failed.add(source.id())) {
                Logger.getLogger("SHNetworkLevel").log(Level.WARNING, "bonus.sources." + source.id() + " : " + source.placeholder()
                    + " est en panne, cette source ne compte pas (signalé une seule fois)", e);
            }
            return false;
        }
        return counts(source.placeholder(), result);
    }

    /** Vrai si le résultat du placeholder veut dire « équipé ». */
    boolean counts(String placeholder, String result) {
        if (result == null || result.equals(placeholder)) {
            return false;
        }
        String plain = PlainTextComponentSerializer.plainText().serialize(Couleurs.composant(result)).strip();
        return !plain.isEmpty() && !emptyValues.contains(plain.toLowerCase(Locale.ROOT));
    }
}
