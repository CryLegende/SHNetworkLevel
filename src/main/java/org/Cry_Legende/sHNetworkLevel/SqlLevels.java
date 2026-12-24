package org.Cry_Legende.sHNetworkLevel;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** La table shnetworklevel de MariaDB : une ligne par pseudo. */
final class SqlLevels implements LevelStore.Table {

    private final DataSource source;
    // La table est vérifiée à la première connexion réussie : une base absente au démarrage n'éteint pas le plugin
    private volatile boolean ready;

    SqlLevels(DataSource source) {
        this.source = source;
    }

    Connection open() throws SQLException {
        Connection connection = source.getConnection();
        if (!ready) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "CREATE TABLE IF NOT EXISTS shnetworklevel (name VARCHAR(16) NOT NULL PRIMARY KEY, level INT NOT NULL, exp INT NOT NULL)")) {
                ps.executeUpdate();
                ready = true;
            } catch (SQLException e) {
                connection.close();
                throw e;
            }
        }
        return connection;
    }

    @Override
    public PlayerData read(String name) throws SQLException {
        try (Connection connection = open();
             PreparedStatement ps = connection.prepareStatement("SELECT level, exp FROM shnetworklevel WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new PlayerData(rs.getInt("level"), rs.getInt("exp")) : null;
            }
        }
    }

    @Override
    public void create(String name, PlayerData data) throws SQLException {
        // IGNORE : une ligne écrite entre-temps par un autre serveur reste telle quelle
        try (Connection connection = open();
             PreparedStatement ps = connection.prepareStatement("INSERT IGNORE INTO shnetworklevel (name, level, exp) VALUES (?, ?, ?)")) {
            ps.setString(1, name);
            ps.setInt(2, data.level);
            ps.setInt(3, data.exp);
            ps.executeUpdate();
        }
    }

    @Override
    public boolean replace(String name, PlayerData before, PlayerData after) throws SQLException {
        try (Connection connection = open();
             PreparedStatement ps = connection.prepareStatement(
                 "UPDATE shnetworklevel SET level = ?, exp = ? WHERE name = ? AND level = ? AND exp = ?")) {
            ps.setInt(1, after.level);
            ps.setInt(2, after.exp);
            ps.setString(3, name);
            ps.setInt(4, before.level);
            ps.setInt(5, before.exp);
            return ps.executeUpdate() > 0;
        }
    }
}
