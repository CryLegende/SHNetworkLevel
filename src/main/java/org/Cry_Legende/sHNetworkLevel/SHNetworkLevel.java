package org.Cry_Legende.sHNetworkLevel;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import java.util.logging.Level;

import org.Cry_Legende.socle.Couleurs;
import org.Cry_Legende.socle.FichierConfig;
import org.Cry_Legende.socle.NomsJeu;
import org.Cry_Legende.socle.Socle;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandException;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.configuration.file.FileConfiguration;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;

public class SHNetworkLevel extends JavaPlugin {

    private HikariDataSource dataSource;
    // Niveaux des joueurs, en base et en cache : tout passe par son seul fil
    private LevelStore levels;
    // Noms dont le chargement est en cours (PlaceholderAPI sur le thread principal)
    private final Set<String> loading = ConcurrentHashMap.newKeySet();
    private SHNetworkLevelPlaceholderExpansion expansion;
    // Textes de messages.yml, remplacés d'un bloc à chaque chargement
    private volatile YamlConfiguration messages = new YamlConfiguration();
    // Exp demandée à chaque niveau (section progression), relue au reload
    private volatile Progression progression;
    // Bonus des cosmétiques équipés (section bonus), relu au reload
    private volatile CosmeticBonus bonus = CosmeticBonus.NONE;
    // Fraction d'exp de bonus pas encore donnée, par joueur connecté
    private final ConcurrentHashMap<String, Double> bonusCarry = new ConcurrentHashMap<>();
    // Barre d'action montrée après un gain d'exp sans changement de niveau
    private final ExpActionBar expBar = new ExpActionBar(this);

    private static final String MESSAGES_FILE = "messages.yml";
    /** Plus haut niveau qu'une commande peut écrire : chaque niveau gagné envoie son message, son son et ses récompenses. */
    private static final int MAX_LEVEL = 1000;
    /** Sections de contenu de config.yml : les exemples du jar n'y sont jamais ajoutés. */
    private static final String[] CONFIG_CONTENT = {"rewards", "bonus.sources"};
    // config.yml tel que lu au démarrage ou au dernier reload réussi (options nouvelles du jar ajoutées au fichier)
    private volatile FileConfiguration config;

    @Override
    public void onEnable() {
        Socle.demarrer(this);
        // config.yml créé s'il manque et complété des options nouvelles du jar ; illisible : valeurs du jar
        try {
            this.config = FichierConfig.charger(this, "config.yml", CONFIG_CONTENT);
        } catch (IOException | InvalidConfigurationException e) {
            getLogger().severe("config.yml illisible, valeurs du jar utilisées : " + detail(e));
            this.config = jarFile("config.yml");
        }
        try {
            messages = FichierConfig.charger(this, MESSAGES_FILE);
        } catch (IOException | InvalidConfigurationException e) {
            getLogger().severe("messages.yml illisible, textes du jar utilisés : " + detail(e));
            messages = jarFile(MESSAGES_FILE);
        }
        FileConfiguration config = getConfig();
        try {
            progression = Progression.read(config.getConfigurationSection("progression"));
        } catch (IllegalArgumentException e) {
            getLogger().severe("config.yml, " + e.getMessage() + ". Progression du jar utilisée.");
            progression = Progression.read(jarFile("config.yml").getConfigurationSection("progression"));
        }
        bonus = CosmeticBonus.read(config.getConfigurationSection("bonus"));

        String host = config.getString("database.host", "localhost");
        int port = config.getInt("database.port", 3306);
        String database = config.getString("database.database", "minecraft");
        String username = config.getString("database.username", "root");
        String password = config.getString("database.password", "");

        String jdbcUrl = "jdbc:mariadb://" + host + ":" + port + "/" + database;

        HikariConfig hikariConfig = new HikariConfig();
        hikariConfig.setJdbcUrl(jdbcUrl);
        hikariConfig.setUsername(username);
        hikariConfig.setPassword(password);
        hikariConfig.setDriverClassName("org.mariadb.jdbc.Driver");
        // Nom du pool dans la console. Un seul fil se sert de la base : la deuxième connexion dépanne
        hikariConfig.setPoolName("SHNetworkLevel");
        hikariConfig.setMinimumIdle(1);
        hikariConfig.setMaximumPoolSize(2);
        // Base absente : l'erreur arrive vite, le changement est rejoué plus tard (database.retry-attempts)
        hikariConfig.setConnectionTimeout(5000);
        // Base absente au démarrage : dite juste après, le plugin l'attend
        hikariConfig.setInitializationFailTimeout(-1);

        dataSource = new HikariDataSource(hikariConfig);

        SqlLevels table = new SqlLevels(dataSource);
        try {
            table.open().close();
        } catch (SQLException e) {
            getLogger().severe("Base de données injoignable (section database de config.yml), nouvel essai à chaque demande : " + e.getMessage());
        }
        levels = new LevelStore(table, this::defaults, Math.max(0, config.getInt("database.retry-attempts")),
            Math.max(1, config.getInt("database.retry-delay")) * 1000L, getLogger());

        this.getCommand("shnetworklevel").setExecutor(this);

        // Enregistrement du Listener pour charger/décharger les données en cache
        getServer().getPluginManager().registerEvents(new PlayerListener(), this);

        // Hook sur PlaceholderAPI s'il est présent
        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            expansion = new SHNetworkLevelPlaceholderExpansion(this);
            expansion.register();
        }
    }

    @Override
    public void onDisable() {
        expBar.clear();
        // persist() garde l'expansion chez PlaceholderAPI : sans désinscription elle continuerait à interroger un pool fermé
        if (expansion != null) {
            expansion.unregister();
            expansion = null;
        }
        // Changements déjà demandés écrits avant de fermer la base
        if (levels != null) {
            Set<String> lost = levels.close(5);
            if (!lost.isEmpty()) {
                getLogger().severe("Arrêt pendant que la base ne répondait pas, changements de niveau perdus pour : " + String.join(", ", lost));
            }
        }
        // Fermeture propre du pool de connexions
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }

    private static final List<String> SUBCOMMANDS = List.of("exp", "level", "info", "reload");
    private static final String PERMISSION_PREFIX = "shnetworklevel.admin.";

    private static boolean can(CommandSender sender, String subCommand) {
        return sender.hasPermission(PERMISSION_PREFIX + subCommand);
    }

    private void send(CommandSender sender, String text) {
        sender.sendMessage(Couleurs.composant(text));
    }

    // Traitement de la commande /shnetworklevel : exp, level, info et reload, chacune avec sa permission
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
        if (!SUBCOMMANDS.contains(sub)) {
            sendUsage(sender);
            return true;
        }
        if (!can(sender, sub)) {
            send(sender, msg("no-permission"));
            return true;
        }

        if (sub.equals("reload")) {
            if (reloadFiles(sender)) {
                send(sender, msg("reload-done"));
            }
            return true;
        }

        if (sub.equals("info")) {
            if (args.length != 2) {
                send(sender, msg("usage.info"));
            } else {
                info(sender, target(args[1]));
            }
            return true;
        }

        if (args.length != 4) {
            send(sender, msg("usage." + sub));
            return true;
        }
        final String action = args[1].toLowerCase(Locale.ROOT);
        final Target target = target(args[2]);
        int amount;
        try {
            amount = Integer.parseInt(args[3]);
        } catch (NumberFormatException e) {
            send(sender, msg("invalid-number"));
            return true;
        }
        if (amount < 0) {
            send(sender, msg(sub.equals("level") ? "invalid-number-positive" : "invalid-number"));
            return true;
        }
        if (sub.equals("level") && amount > MAX_LEVEL) {
            send(sender, msg("level-too-high").replace("%max%", String.valueOf(MAX_LEVEL)));
            return true;
        }
        // Récompense donnée par la console à un joueur connecté ici : bonus de ses cosmétiques équipés
        int percent = 0;
        if (sub.equals("exp") && action.equals("give") && amount > 0 && target.online() && !(sender instanceof Player)) {
            percent = bonus.percent(Bukkit.getPlayerExact(target.name()));
            if (percent > 0) {
                amount = withBonus(target.name(), amount, percent);
            }
        }
        changeAsync(sender, sub, action, target, amount, percent);
        return true;
    }

    /** Le gain avec son bonus ; la fraction d'exp qui reste attend le prochain gain du joueur. */
    private int withBonus(String playerName, int amount, int percent) {
        int[] given = {amount};
        bonusCarry.compute(playerName, (name, carry) -> {
            LevelRules.Boost boost = LevelRules.boost(amount, percent, carry == null ? 0.0 : carry);
            given[0] = boost.amount();
            return boost.carry();
        });
        return given[0];
    }

    private void info(CommandSender sender, Target target) {
        final String playerName = target.name();
        levels.execute(() -> {
            if (!known(target)) {
                playerNotFound(sender, playerName);
                return;
            }
            // Relu en base : le joueur gagne aussi de l'exp sur les autres serveurs
            levels.refresh(playerName).whenComplete((data, error) -> {
                if (error != null) {
                    databaseError(sender, "Lecture du niveau de " + playerName + " impossible", error);
                    return;
                }
                final int expNeeded = getExpForNextLevel(data.level);
                final String text = msg("info").replace("%player%", playerName)
                    .replace("%level%", String.valueOf(data.level))
                    .replace("%exp%", String.valueOf(data.exp))
                    .replace("%expneeded%", String.valueOf(expNeeded))
                    .replace("%progressbar%", buildProgressBar(data.exp, expNeeded));
                runMain(() -> {
                    send(sender, text);
                    forgetIfAway(playerName);
                });
            });
        });
    }

    /** Une seule ligne d'usage, limitée aux sous-commandes que l'expéditeur peut utiliser. */
    private void sendUsage(CommandSender sender) {
        List<String> allowed = new ArrayList<>();
        for (String sub : SUBCOMMANDS) {
            if (can(sender, sub)) {
                allowed.add(sub);
            }
        }
        if (allowed.isEmpty()) {
            send(sender, msg("no-permission"));
            return;
        }
        send(sender, msg("usage.list")
            .replace("%subcommands%", String.join("/", allowed)));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> completions = new ArrayList<>();
        if (args.length == 1) {
            for (String sub : SUBCOMMANDS) {
                if (can(sender, sub)) {
                    completions.add(sub);
                }
            }
        } else {
            String sub = args[0].toLowerCase(Locale.ROOT);
            if (SUBCOMMANDS.contains(sub) && can(sender, sub)) {
                boolean change = sub.equals("exp") || sub.equals("level");
                if (change && args.length == 2) {
                    completions.addAll(List.of("give", "take", "set"));
                } else if ((change && args.length == 3) || (sub.equals("info") && args.length == 2)) {
                    Bukkit.getOnlinePlayers().forEach(player -> completions.add(player.getName()));
                }
            }
        }
        String typed = args[args.length - 1].toLowerCase(Locale.ROOT);
        completions.removeIf(name -> !name.toLowerCase(Locale.ROOT).startsWith(typed));
        return completions;
    }

    /** Texte de messages.yml, celui du jar si le fichier du serveur ne l'a pas. */
    String msg(String path) {
        return text(messages, path);
    }

    /** getString(clé) lit le fichier du serveur puis celui du jar ; getString(clé, défaut) ignorerait celui du jar. */
    static String text(ConfigurationSection messages, String path) {
        String text = messages.getString(path);
        return text != null ? text : path;
    }

    /** config.yml tel que lu au démarrage ou au dernier /shnetworklevel reload réussi. */
    @Override
    public FileConfiguration getConfig() {
        FileConfiguration loaded = config;
        return loaded != null ? loaded : super.getConfig();
    }

    /** Copie du jar seule. */
    private YamlConfiguration jarFile(String name) {
        try (Reader in = new InputStreamReader(getResource(name), StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(in);
        } catch (IOException | RuntimeException e) {
            return new YamlConfiguration();
        }
    }

    /**
     * Relit config.yml et messages.yml. Si l'un des deux est invalide, rien n'est appliqué : l'ancienne configuration
     * reste en place et l'expéditeur reçoit le fichier et l'erreur. Ne touche ni au cache des joueurs ni à la base ;
     * database.* demande un redémarrage.
     *
     * @return vrai si tout a été rechargé
     */
    private boolean reloadFiles(CommandSender sender) {
        YamlConfiguration newMessages = parse(sender, MESSAGES_FILE);
        YamlConfiguration newConfig = newMessages == null ? null : parse(sender, "config.yml", CONFIG_CONTENT);
        if (newConfig == null) {
            return false;
        }
        Progression newProgression;
        try {
            newProgression = Progression.read(newConfig.getConfigurationSection("progression"));
        } catch (IllegalArgumentException e) {
            reloadFailed(sender, "config.yml", e.getMessage());
            return false;
        }
        config = newConfig;
        messages = newMessages;
        progression = newProgression;
        bonus = CosmeticBonus.read(newConfig.getConfigurationSection("bonus"));
        return true;
    }

    /** Le fichier, complété des options nouvelles du jar ; null (et message à l'expéditeur) s'il est invalide. */
    private YamlConfiguration parse(CommandSender sender, String name, String... content) {
        try {
            return FichierConfig.charger(this, name, content);
        } catch (IOException | InvalidConfigurationException e) {
            reloadFailed(sender, name, detail(e));
            return null;
        }
    }

    /** Le fichier est déjà nommé dans nos messages : la cause dit la ligne et le problème sans le répéter. */
    private static String detail(Exception e) {
        return String.valueOf((e.getCause() instanceof InvalidConfigurationException clear ? clear : e).getMessage());
    }

    private void reloadFailed(CommandSender sender, String name, String error) {
        getLogger().severe("Rechargement annulé, " + name + " est invalide : " + error);
        send(sender, msg("reload-failed").replace("%file%", name).replace("%error%", error));
    }

    /** Joueur visé par une commande : son pseudo exact s'il est connecté ici, sinon celui qui a été tapé. */
    private record Target(String name, boolean online) {
    }

    private static Target target(String input) {
        Player online = Bukkit.getPlayerExact(input);
        return online != null ? new Target(online.getName(), true) : new Target(input, false);
    }

    /**
     * Vrai si ce joueur existe : connecté ici, déjà venu sur un des serveurs (sa ligne en base) ou sur celui-ci. Un pseudo mal
     * tapé ne crée donc pas de ligne. Lit la base : sur le fil des niveaux.
     */
    private boolean known(Target target) {
        if (target.online()) {
            return true;
        }
        try {
            return levels.exists(target.name()) || Bukkit.getOfflinePlayer(target.name()).hasPlayedBefore();
        } catch (SQLException e) {
            return true; // la base ne répond pas : le changement attend son tour et sera rejoué
        }
    }

    private void playerNotFound(CommandSender sender, String name) {
        runMain(() -> send(sender, msg("player-not-found").replace("%player%", name)));
    }

    /**
     * Commandes exp et level (give, take, set) : calcul et écriture en base sur le fil des niveaux, dans l'ordre des
     * commandes, puis messages et récompenses sur le fil principal.
     */
    private void changeAsync(CommandSender sender, String kind, String action, Target target, int amount, int bonusPercent) {
        final String playerName = target.name();
        levels.execute(() -> {
            if (!known(target)) {
                playerNotFound(sender, playerName);
                return;
            }
            final Predicate<PlayerData> change = data -> kind.equals("exp")
                ? LevelRules.applyExp(data, action, amount, this::getExpForNextLevel)
                : LevelRules.applyLevel(data, action, amount);

            levels.change(playerName, change, new LevelStore.Outcome() {
                @Override
                public void done(PlayerData before, PlayerData after) {
                    announceChange(sender, kind, action, playerName, amount, bonusPercent, before, after);
                }

                @Override
                public void invalid() {
                    runMain(() -> send(sender, msg("usage." + kind)));
                }

                @Override
                public void abandoned(Exception cause) {
                    databaseError(sender, "Changement de niveau de " + playerName + " abandonné, la base ne répond pas ("
                        + kind + " " + action + " " + amount + ")", cause);
                }
            });
        });
    }

    /** Sur le fil principal ; rien pendant l'arrêt du plugin, qui ne planifie plus de tâche. */
    private void runMain(Runnable task) {
        if (isEnabled()) {
            Bukkit.getScheduler().runTask(this, task);
        }
    }

    /** Compte rendu d'un changement écrit en base : message à l'expéditeur, niveaux gagnés, barre d'exp. */
    private void announceChange(CommandSender sender, String kind, String action, String playerName, int amount, int bonusPercent,
                                PlayerData before, PlayerData after) {
        runMain(() -> {
            // La console (votes, quêtes, site) en lance des centaines par jour : pas de compte rendu, seulement les erreurs
            final boolean console = sender instanceof ConsoleCommandSender || sender instanceof RemoteConsoleCommandSender;
            if (!console) {
                send(sender, msg(kind + "-" + (action.equals("give") ? "given" : action.equals("take") ? "taken" : "set"))
                    .replace("%player%", playerName)
                    .replace("%amount%", String.valueOf(amount))
                    .replace("%bonus%", bonusText(bonusPercent)));
            }

            final Player online = Bukkit.getPlayerExact(playerName);
            // Si le level a augmenté (give, ou set d'exp/de niveau plus élevé) : notifier et récompenser le joueur
            if (after.level > before.level) {
                if (online != null) {
                    // Le message de niveau suffit : pas de barre d'exp pour ce gain ni pour ceux qui l'ont précédé
                    expBar.cancel(online);
                }
                for (int lvl = before.level + 1; lvl <= after.level; lvl++) {
                    final String text = msg("level-up").replace("%player%", playerName).replace("%level%", String.valueOf(lvl));
                    if (!console && sender != online) {
                        send(sender, text);
                    }
                    if (online != null) {
                        send(online, text);
                        playLevelUpSound(online);
                        executeRewardCommands(online, lvl);
                    }
                }
                // Après les niveaux gagnés : le niveau atteint et l'exp qui manque pour le suivant
                if (online != null) {
                    String next = msg("level-up-next");
                    if (!next.isEmpty()) {
                        send(online, next
                            .replace("%level%", ExpActionBar.number(after.level))
                            .replace("%next%", ExpActionBar.number(after.level + 1L))
                            .replace("%remaining%", ExpActionBar.number(Math.max(0, getExpForNextLevel(after.level) - after.exp))));
                    }
                }
            } else if (online != null && kind.equals("exp") && action.equals("give") && amount > 0) {
                // Gain d'exp sans niveau : où il en est du niveau suivant
                expBar.gain(online, after.level, after.exp, before.exp);
            }
            forgetIfAway(playerName);
        });
    }

    /** « (+15%) » quand le bonus est positif (bonus.texte), sinon bonus.texte-aucun. */
    String bonusText(int percent) {
        return percent > 0
            ? msg("bonus.texte").replace("%bonus%", String.valueOf(percent))
            : msg("bonus.texte-aucun");
    }

    /**
     * Placeholders du bonus, sans lecture de la base : bonus, bonus_texte, bonus_&lt;source&gt; (pourcentage si équipée,
     * sinon 0) et bonus_&lt;source&gt;_etat (ligne de menu). Rend null pour un autre identifiant.
     */
    String bonusPlaceholder(Player player, String identifier) {
        String id = identifier.toLowerCase(Locale.ROOT);
        if (id.equals("bonus")) {
            return String.valueOf(bonus.percent(player));
        }
        if (id.equals("bonus_texte")) {
            return bonusText(bonus.percent(player));
        }
        if (!id.startsWith("bonus_")) {
            return null;
        }
        boolean state = id.endsWith("_etat");
        String sourceId = id.substring("bonus_".length(), state ? id.length() - "_etat".length() : id.length());
        CosmeticBonus.Source source = bonus.source(sourceId);
        if (source == null) {
            return null;
        }
        boolean active = bonus.active(player, source);
        if (!state) {
            return String.valueOf(active ? source.percent() : 0);
        }
        String line = active
            ? msg("bonus.source-active")
            : msg("bonus.source-inactive");
        return line.replace("%nom%", source.name()).replace("%pourcentage%", String.valueOf(source.percent()));
    }

    /** Une ligne en console, et un mot à l'expéditeur si c'est un joueur. */
    private void databaseError(CommandSender sender, String what, Throwable e) {
        getLogger().severe(what + " : " + (e.getMessage() == null ? e : e.getMessage()));
        if (sender instanceof Player) {
            runMain(() -> send(sender, msg("database-error")));
        }
    }

    /** Exp nécessaire pour passer du niveau actuel au niveau suivant. */
    int getExpForNextLevel(int level) {
        return progression.needed(level);
    }

    /**
     * Construit une barre de progression sous forme de chaîne de caractères.
     */
    public String buildProgressBar(int current, int total) {
        return buildProgressBar(current, current, total, "");
    }

    /** La même barre, avec les cases gagnées entre {@code from} et {@code current} dans {@code gainColor}. */
    public String buildProgressBar(int from, int current, int total, String gainColor) {
        FileConfiguration config = getConfig();
        int barAmount = config.getInt("Progress-bar.Amount", 15);
        String barChar = config.getString("Progress-bar.Character", "■");
        String completeColor = config.getString("Progress-bar.Complete", "&3");
        String remainingColor = config.getString("Progress-bar.Remaining", "&7");

        if (total <= 0) total = 1; // Eviter division par zéro si expneeded est 0 (ex: level max)
        current = Math.max(0, Math.min(current, total)); // S'assurer que current est entre 0 et total

        double ratio = (double) current / total;
        int filledSegments = (int) Math.floor(ratio * barAmount);
        int oldSegments = filledSegments;
        if (current > from && !gainColor.isEmpty()) {
            oldSegments = LevelRules.segmentsBefore(from, current, total, barAmount);
            filledSegments = Math.max(filledSegments, oldSegments + 1);
        }

        StringBuilder bar = new StringBuilder();
        for (int i = 0; i < barAmount; i++) {
            if (i < oldSegments) {
                bar.append(completeColor).append(barChar);
            } else if (i < filledSegments) {
                bar.append(gainColor).append(barChar);
            } else {
                bar.append(remainingColor).append(barChar);
            }
        }
        return Couleurs.codes(bar.toString());
    }

    /** Lance les récompenses d'un niveau ; une commande qui échoue n'empêche pas les suivantes. */
    private void executeRewardCommands(Player player, int newLevel) {
        for (String cmd : rewardCommands(player.getName(), newLevel)) {
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
            } catch (CommandException e) {
                getLogger().log(Level.SEVERE, "Récompense du niveau " + newLevel + " de " + player.getName() + " en erreur : " + cmd, e);
            }
        }
    }

    /**
     * Commandes de récompense d'un niveau, avec le pseudo et le niveau remplacés : celles de {@code rewards.<niveau>.commands}
     * quand ce niveau a les siennes, sinon {@code rewards.levelup-commands}.
     */
    List<String> rewardCommands(String playerName, int newLevel) {
        FileConfiguration config = getConfig();
        String path = config.isConfigurationSection("rewards." + newLevel) ? "rewards." + newLevel + ".commands" : "rewards.levelup-commands";
        List<String> commands = new ArrayList<>();
        // isSet : une liste retirée du fichier du serveur ne redonne pas l'exemple du jar
        for (String command : config.isSet(path) ? config.getStringList(path) : List.<String>of()) {
            commands.add(command.replace("%player%", playerName).replace("%level%", String.valueOf(newLevel)));
        }
        return commands;
    }

    /** Valeurs d'un joueur sans ligne en base. */
    PlayerData defaults() {
        return new PlayerData(getConfig().getInt("default-values.level", 0), getConfig().getInt("default-values.exp", 0));
    }

    /**
     * Pour PlaceholderAPI : jamais de requête SQL sur un fil de tick (fils de monde compris). Un joueur pas encore en cache y
     * est chargé en tâche de fond, avec les valeurs par défaut en attendant ; les autres fils attendent sa lecture.
     */
    private PlayerData cachedData(String playerName) {
        PlayerData cached = levels.cached(playerName);
        if (cached != null) {
            return cached;
        }
        if (Bukkit.isPrimaryThread()) {
            if (loading.add(playerName)) {
                forgetLaterIfAway(playerName);
                levels.load(playerName).whenComplete((data, error) -> loading.remove(playerName));
            }
            return defaults();
        }
        forgetLaterIfAway(playerName);
        try {
            return levels.load(playerName).get(2, TimeUnit.SECONDS);
        } catch (InterruptedException | ExecutionException | TimeoutException e) {
            return defaults(); // affichage seulement : rien n'est gardé ni écrit
        }
    }

    /** Un joueur qui n'est pas ici n'a pas d'évènement de départ : sa valeur en cache ne suivrait plus celle de la base. */
    private void forgetIfAway(String playerName) {
        if (Bukkit.getPlayerExact(playerName) == null) {
            levels.forget(playerName);
        }
    }

    /** Dans une minute : le temps d'arriver pour un joueur qui se connecte, ou de lire un menu sur un joueur absent. */
    private void forgetLaterIfAway(String playerName) {
        if (isEnabled()) {
            Bukkit.getScheduler().runTaskLater(this, () -> forgetIfAway(playerName), 1200L);
        }
    }

    /** Charge les valeurs d'un joueur à sa connexion et les oublie à son départ : la base a toujours la dernière. */
    private class PlayerListener implements Listener {
        @EventHandler(priority = EventPriority.MONITOR)
        public void onPreLogin(AsyncPlayerPreLoginEvent event) {
            if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
                return;
            }
            forgetLaterIfAway(event.getName());
            // Fil asynchrone : les données sont en cache avant le premier placeholder. Attente bornée pour qu'une base
            // indisponible ne retarde pas la connexion (le chargement continue alors en arrière-plan).
            try {
                levels.refresh(event.getName()).get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // Repris par onJoin
            }
        }

        @EventHandler
        public void onJoin(PlayerJoinEvent event) {
            final String playerName = event.getPlayer().getName();
            // Relues une fois arrivé : le serveur qu'il quitte a pu lui donner de l'exp pendant le passage
            levels.refresh(playerName).whenComplete((data, error) -> {
                if (error != null) {
                    getLogger().warning("Lecture du niveau de " + playerName + " impossible : " + error.getMessage());
                }
                // Parti pendant le chargement : l'événement de départ est déjà passé, l'entrée resterait en cache
                if (!event.getPlayer().isOnline()) {
                    levels.forget(playerName);
                }
            });
        }

        @EventHandler
        public void onQuit(PlayerQuitEvent event) {
            String playerName = event.getPlayer().getName();
            bonusCarry.remove(playerName);
            expBar.forget(event.getPlayer().getUniqueId());
            levels.forget(playerName);
        }
    }

    /**
     * Joue le son de level-up pour le joueur (récompense de la charte des sons). Vide ou « none » : aucun son.
     */
    private void playLevelUpSound(Player player) {
        String soundName = getConfig().getString("sounds.levelup.sound");
        if (soundName == null || soundName.isBlank() || soundName.strip().equalsIgnoreCase("none")) return;
        Sound sound = NomsJeu.son(soundName, getLogger(), "config.yml, sounds.levelup.sound");
        if (sound != null) {
            player.playSound(player.getLocation(), sound, (float) getConfig().getDouble("sounds.levelup.volume", 0.5),
                (float) getConfig().getDouble("sounds.levelup.pitch", 1.0));
        }
    }

    /**
     * Expansion PlaceholderAPI pour exposer les placeholders :
     * %shnetworklevel_level%, %shnetworklevel_exp%, %shnetworklevel_expneeded%, %shnetworklevel_progressbar%, et ceux du
     * bonus des cosmétiques (voir bonusPlaceholder).
     */
    public class SHNetworkLevelPlaceholderExpansion extends PlaceholderExpansion {
        private SHNetworkLevel plugin;

        public SHNetworkLevelPlaceholderExpansion(SHNetworkLevel plugin) {
            this.plugin = plugin;
        }

        @Override
        public boolean persist() { // Il est bon de l'avoir pour que PAPI sache que les placeholders peuvent changer
            return true;
        }

        @Override
        public boolean canRegister() {
            return true;
        }

        @Override
        public String getIdentifier() {
            return "shnetworklevel";
        }

        @Override
        public String getAuthor() {
            return "Cry_Legende";
        }

        @Override
        public String getVersion() {
            return plugin.getPluginMeta().getVersion();
        }

        @Override
        public String onRequest(OfflinePlayer player, String identifier) {
            if (player == null || player.getName() == null) { // Vérification plus robuste
                return "";
            }
            if (identifier.toLowerCase(Locale.ROOT).startsWith("bonus")) {
                // Cosmétiques lus sur le joueur connecté ici ; hors ligne, aucun bonus
                return plugin.bonusPlaceholder(player.getPlayer(), identifier);
            }
            // Pas d'appel DB sur le thread principal : voir cachedData
            PlayerData data = plugin.cachedData(player.getName());

            if (identifier.equalsIgnoreCase("level")) {
                return String.valueOf(data.level);
            } else if (identifier.equalsIgnoreCase("exp")) {
                return String.valueOf(data.exp);
            } else if (identifier.equalsIgnoreCase("expneeded")) {
                return String.valueOf(plugin.getExpForNextLevel(data.level));
            } else if (identifier.equalsIgnoreCase("progressbar")) {
                return plugin.buildProgressBar(data.exp, plugin.getExpForNextLevel(data.level));
            }
            return null; // Important de retourner null si le placeholder n'est pas reconnu
        }
    }
}
