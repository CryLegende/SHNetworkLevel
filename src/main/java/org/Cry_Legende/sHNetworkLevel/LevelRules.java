package org.Cry_Legende.sHNetworkLevel;

import java.util.function.IntUnaryOperator;

/**
 * Calcul des commandes /shnetworklevel exp et level sur des données déjà lues.
 */
final class LevelRules {

    private LevelRules() {
    }

    /**
     * Applique give, take ou set sur l'exp. Un give et un set font monter de niveau tant que l'exp atteint le seuil.
     *
     * @param needed exp nécessaire pour passer du niveau donné au suivant
     * @return faux si l'action est inconnue (rien n'est modifié)
     */
    static boolean applyExp(PlayerData data, String action, int amount, IntUnaryOperator needed) {
        // En long : un très gros gain ne repasse pas sous zéro
        long exp;
        if (action.equals("give")) {
            exp = Math.max(0L, (long) data.exp + amount);
        } else if (action.equals("take")) {
            exp = Math.max(0L, (long) data.exp - amount);
        } else if (action.equals("set")) {
            exp = Math.max(0, amount);
        } else {
            return false;
        }
        if (!action.equals("take")) {
            for (int step; exp >= (step = needed.applyAsInt(data.level)); data.level++) {
                exp -= step;
            }
        }
        data.exp = (int) Math.min(Integer.MAX_VALUE, exp);
        return true;
    }

    /**
     * Applique give, take ou set sur le niveau, sans toucher à l'exp.
     *
     * @return faux si l'action est inconnue (rien n'est modifié)
     */
    static boolean applyLevel(PlayerData data, String action, int amount) {
        if (action.equals("give")) {
            data.level = (int) Math.min(Integer.MAX_VALUE, (long) data.level + amount);
        } else if (action.equals("take")) {
            data.level = Math.max(0, data.level - amount);
        } else if (action.equals("set")) {
            data.level = Math.max(0, amount);
        } else {
            return false;
        }
        return true;
    }

    /** Exp réellement donnée après un bonus, et la fraction d'exp gardée pour le prochain gain. */
    record Boost(int amount, double carry) {
    }

    /**
     * Applique un bonus en pourcentage à un gain d'exp. Les fractions ne se perdent pas : elles s'ajoutent au gain suivant
     * (+1 avec 15 % donne 1, puis 1 à nouveau, et la septième fois 2).
     *
     * @param carry fraction d'exp gardée par le gain précédent, entre 0 et 1
     */
    static Boost boost(int amount, int percent, double carry) {
        if (amount <= 0 || percent <= 0) {
            return new Boost(amount, carry);
        }
        double total = amount * (100.0 + percent) / 100.0 + Math.max(0.0, Math.min(carry, 0.999999));
        // Marge contre l'arrondi des doubles : 20 × 1,15 doit donner 23, pas 22,999…
        long given = (long) Math.floor(total + 1e-9);
        double rest = Math.max(0.0, total - given);
        return new Boost((int) Math.min(Integer.MAX_VALUE, given), rest < 1e-9 ? 0.0 : rest);
    }

    /**
     * Cases de la barre déjà pleines avant un gain, quand le gain doit se voir : un gain trop petit pour remplir une
     * case de plus colore la dernière case pleine (la première quand aucune ne l'est).
     */
    static int segmentsBefore(int from, int current, int total, int segments) {
        int before = segments(from, total, segments);
        int now = segments(current, total, segments);
        return before < now ? before : Math.max(0, now - 1);
    }

    static int segments(int exp, int total, int segments) {
        int safe = Math.max(1, total);
        return (int) Math.floor((double) Math.max(0, Math.min(exp, safe)) / safe * segments);
    }
}
