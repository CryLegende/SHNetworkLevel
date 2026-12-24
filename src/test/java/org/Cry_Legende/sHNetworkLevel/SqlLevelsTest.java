package org.Cry_Legende.sHNetworkLevel;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Les requêtes de la table, sur une base en mémoire. */
class SqlLevelsTest {

    private static String row(PlayerData data) {
        return data.level + "/" + data.exp;
    }

    @Test
    void uneLigneNeSEcritQueSiElleNaPasBouge() throws Exception {
        JdbcDataSource base = new JdbcDataSource();
        base.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MariaDB;DB_CLOSE_DELAY=-1");
        SqlLevels table = new SqlLevels(base);
        try (Connection open = table.open()) {
            assertTrue(open.isValid(1));
        }
        assertNull(table.read("Bob"));
        table.create("Bob", new PlayerData(5, 10));
        table.create("Bob", new PlayerData(0, 0)); // un autre serveur l'avait créée : rien ne change
        assertEquals("5/10", row(table.read("Bob")));

        assertTrue(table.replace("Bob", new PlayerData(5, 10), new PlayerData(6, 0)));
        assertFalse(table.replace("Bob", new PlayerData(5, 10), new PlayerData(5, 20)));
        assertFalse(table.replace("Eve", new PlayerData(0, 0), new PlayerData(1, 0)));
        assertEquals("6/0", row(table.read("Bob")));
    }
}
