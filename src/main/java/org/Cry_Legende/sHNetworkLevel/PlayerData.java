package org.Cry_Legende.sHNetworkLevel;

/**
 * Niveau et exp d'un joueur.
 */
final class PlayerData {

    int level;
    int exp;

    PlayerData(int level, int exp) {
        this.level = level;
        this.exp = exp;
    }

    boolean same(PlayerData other) {
        return level == other.level && exp == other.exp;
    }
}
