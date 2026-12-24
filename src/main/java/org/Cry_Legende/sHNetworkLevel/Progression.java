package org.Cry_Legende.sHNetworkLevel;

import org.bukkit.configuration.ConfigurationSection;

/**
 * Exp demandée à chaque niveau (section progression de config.yml). Une valeur qui donnerait des niveaux sans compter est refusée
 * avec son nom : les niveaux gagnés à cause d'une faute de frappe resteraient en base.
 */
record Progression(boolean linear, double base, double increment, double multiplier) {

    static Progression read(ConfigurationSection section) {
        String type = section == null ? "" : section.getString("type", "").strip();
        boolean linear = type.equalsIgnoreCase("linear");
        if (!linear && !type.equalsIgnoreCase("exponential")) {
            throw new IllegalArgumentException("progression.type : « " + type + " », écrivez linear ou exponential");
        }
        return new Progression(linear, atLeast(section, "base", 1), atLeast(section, "increment", 0), atLeast(section, "multiplier", 1));
    }

    private static double atLeast(ConfigurationSection section, String key, double min) {
        double value = section.getDouble(key, Double.NaN);
        if (!(value >= min) || Double.isInfinite(value)) {
            throw new IllegalArgumentException("progression." + key + " : « " + section.get(key) + " », écrivez un nombre à partir de " + (long) min);
        }
        return value;
    }

    /** Exp nécessaire pour passer du niveau donné au suivant, arrêtée au plus grand nombre que la base sait garder. */
    int needed(int level) {
        int from = Math.max(0, level);
        long exp = Math.round(linear ? base + from * increment : base * Math.pow(multiplier, from));
        return (int) Math.max(1L, Math.min(Integer.MAX_VALUE, exp));
    }
}
