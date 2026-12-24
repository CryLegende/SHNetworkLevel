package org.Cry_Legende.sHNetworkLevel;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Un messages.yml que le plugin n'a pas pu compléter (fichier protégé) : le joueur lit le texte du jar, jamais le nom de la clé. */
class MessagesTest {

    @Test
    void unTexteAbsentDuFichierVientDuJar() {
        YamlConfiguration jar = YamlConfiguration.loadConfiguration(new InputStreamReader(
            Objects.requireNonNull(getClass().getResourceAsStream("/messages.yml")), StandardCharsets.UTF_8));
        YamlConfiguration serveur = new YamlConfiguration();
        serveur.set("reload-done", "Fait");
        serveur.set("level-up-next", "");
        serveur.setDefaults(jar);
        assertEquals("Fait", SHNetworkLevel.text(serveur, "reload-done"));
        assertEquals("", SHNetworkLevel.text(serveur, "level-up-next"));
        assertEquals(jar.getString("level-up"), SHNetworkLevel.text(serveur, "level-up"));
        assertEquals(jar.getString("bonus.texte"), SHNetworkLevel.text(serveur, "bonus.texte"));
        assertEquals("inconnue", SHNetworkLevel.text(serveur, "inconnue"));
    }
}
