package org.Cry_Legende.sHNetworkLevel;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Seuils de niveau, et fautes de frappe qui feraient gagner des niveaux à tout le monde. */
class ProgressionTest {

    private static final String JAR = """
        progression:
          type: "exponential"
          base: 100
          increment: 50
          multiplier: 1.50
        """;

    private static Progression read(String yaml) {
        YamlConfiguration config = new YamlConfiguration();
        try {
            config.loadFromString(yaml);
        } catch (InvalidConfigurationException e) {
            throw new AssertionError(e);
        }
        return Progression.read(config.getConfigurationSection("progression"));
    }

    private static void refused(String option, String yaml) {
        String message = assertThrows(IllegalArgumentException.class, () -> read(yaml)).getMessage();
        assertTrue(message.startsWith("progression." + option), message);
    }

    @Test
    void seuils() {
        Progression exponential = read(JAR);
        assertEquals(100, exponential.needed(0));
        assertEquals(150, exponential.needed(1));
        assertEquals(5767, exponential.needed(10));
        assertEquals(100, exponential.needed(-3));
        // Au-delà de deux milliards d'exp, le seuil ne redevient ni négatif ni minuscule
        assertEquals(Integer.MAX_VALUE, exponential.needed(42));
        assertEquals(Integer.MAX_VALUE, exponential.needed(5000));
        assertEquals(600, read(JAR.replace("exponential", "Linear")).needed(10));
    }

    @Test
    void uneFauteEstRefuseeAvecSonNom() {
        refused("type", JAR.replace("exponential", "exponentiel"));
        refused("type", "autre: 1");
        refused("base", JAR.replace("base: 100", "base: 0"));
        refused("increment", JAR.replace("increment: 50", "increment: -5"));
        refused("multiplier", JAR.replace("1.50", "0.5"));
        refused("multiplier", JAR.replace("1.50", "beaucoup"));
        refused("multiplier", JAR.replace("1.50", ".nan"));
    }
}
