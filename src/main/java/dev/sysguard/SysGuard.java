package dev.sysguard;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Level;

public final class SysGuard extends JavaPlugin {
    private Lang lang;
    private Database db;
    private Punishments punishments;
    private StaffService staff;
    private ChatListener chat;
    private Menus menus;
    private JailService jail;
    private OfflineService offline;
    private HttpClient http;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        lang = new Lang(this);
        lang.load();
        try {
            db = new Database(new File(getDataFolder(), "data.db"), getLogger());
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "No se pudo abrir la base de datos / Cannot open database", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        punishments = new Punishments(this);
        staff = new StaffService(this);
        chat = new ChatListener(this);
        menus = new Menus(this);
        jail = new JailService(this);
        offline = new OfflineService(this);

        var pm = getServer().getPluginManager();
        pm.registerEvents(new StaffListener(this), this);
        pm.registerEvents(chat, this);
        pm.registerEvents(new Menu.Events(this), this);
        pm.registerEvents(offline.new EditorEvents(), this);
        new Commands(this).register();

        staff.start();
        // Por si el plugin se carga con jugadores ya conectados.
        for (Player p : Bukkit.getOnlinePlayers()) {
            // Conectado sin que se le aplicara: ya no es seguro hacerlo.
            offline.discardEdits(p);
            punishments.cacheMute(p.getUniqueId());
            staff.handleJoin(p);
            then(db.activeJail(p.getUniqueId()), sentence -> {
                jail.cache(p.getUniqueId(), sentence);
                jail.handleJoin(p);
                offline.handleJoin(p);
            });
        }
        getLogger().info("SysGuard " + getDescription().getVersion() + " activo / enabled (Minecraft "
                + Bukkit.getBukkitVersion() + ")");
    }

    @Override
    public void onDisable() {
        if (offline != null) offline.closeEditors();
        // Cierra inventarios: sin el plugin, los menús dejarían de estar protegidos.
        for (Player p : Bukkit.getOnlinePlayers()) p.closeInventory();
        if (jail != null) jail.shutdown();
        if (staff != null) staff.shutdown();
        if (offline != null) offline.shutdown();
        if (db != null) db.close();
    }

    public void reloadAll() {
        reloadConfig();
        lang.load();
        staff.start();
    }

    public Lang lang() { return lang; }
    public Database db() { return db; }
    public Punishments punishments() { return punishments; }
    public StaffService staff() { return staff; }
    public ChatListener chat() { return chat; }
    public Menus menus() { return menus; }
    public JailService jail() { return jail; }
    public OfflineService offline() { return offline; }

    /** Ejecuta el consumidor en el hilo principal cuando termina la consulta. */
    public <T> void then(CompletableFuture<T> future, Consumer<T> consumer) {
        future.whenComplete((value, error) -> {
            if (error != null) {
                getLogger().log(Level.SEVERE, "Error de base de datos / Database error", error);
                return;
            }
            sync(() -> consumer.accept(value));
        });
    }

    public void sync(Runnable task) {
        if (!isEnabled()) return;
        if (Bukkit.isPrimaryThread()) task.run();
        else Bukkit.getScheduler().runTask(this, task);
    }

    /** Avisa a todo el staff conectado y a la consola. */
    public void notifyStaff(String permission, String key, Object... args) {
        var message = lang.prefixed(key, args);
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasPermission(permission) && !jail.isJailed(p.getUniqueId())) {
                p.sendMessage(message);
                Compat.sound(this, p, "alert");
            }
        }
        Bukkit.getConsoleSender().sendMessage(message);
    }

    /** Registro de acciones: archivo logs/actions.log y webhook de Discord opcional. */
    public void audit(String actor, String action) {
        String line = "[" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")) + "] "
                + actor + " " + action;
        if (getConfig().getBoolean("audit.file", true)) {
            db.run(() -> {
                try {
                    var dir = getDataFolder().toPath().resolve("logs");
                    Files.createDirectories(dir);
                    Files.writeString(dir.resolve("actions.log"), line + System.lineSeparator(),
                            StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } catch (Exception e) {
                    getLogger().warning("No se pudo escribir el log / Cannot write log: " + e.getMessage());
                }
            });
        }
        webhook(line);
    }

    private void webhook(String content) {
        String url = getConfig().getString("audit.discord-webhook", "");
        if (url == null || url.isBlank()) return;
        try {
            if (http == null) http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            var request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"content\":\"" + Util.json(content) + "\",\"allowed_mentions\":{\"parse\":[]}}"))
                    .build();
            http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).exceptionally(e -> {
                getLogger().warning("Webhook: " + e.getMessage());
                return null;
            });
        } catch (IllegalArgumentException e) {
            getLogger().warning("audit.discord-webhook no es una URL válida / is not a valid URL");
        }
    }

    public static String nameOf(CommandSender sender) {
        return sender instanceof Player p ? p.getName() : "Console";
    }
}
