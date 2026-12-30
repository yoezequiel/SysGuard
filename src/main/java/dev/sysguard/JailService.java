package dev.sysguard;

import dev.sysguard.Database.Punishment;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cárcel. Las pertenencias del preso viven en jail/&lt;uuid&gt;.yml mientras cumple condena:
 * si el archivo existe, nunca se vuelve a capturar (así un reinicio no lo pisa con un inventario vacío).
 */
public final class JailService {
    private final SysGuard plugin;
    private final Map<UUID, Punishment> sentences = new ConcurrentHashMap<>();
    private final Set<UUID> inside = ConcurrentHashMap.newKeySet();
    private int ticks;

    public JailService(SysGuard plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    public boolean isJailed(UUID id) { return sentences.containsKey(id); }

    /** Sentencia conocida antes de entrar (se llama desde el hilo de pre-login). */
    public void cache(UUID id, Punishment sentence) {
        if (sentence == null) sentences.remove(id);
        else sentences.put(id, sentence);
    }

    // ---- Ubicación ----
    private File locationFile() { return new File(plugin.getDataFolder(), "jail-location.yml"); }

    public Location location() {
        return YamlConfiguration.loadConfiguration(locationFile()).getLocation("location");
    }

    /** null elimina la cárcel. */
    public boolean setLocation(Location location) {
        YamlConfiguration data = new YamlConfiguration();
        data.set("location", location);
        try {
            data.save(locationFile());
            return true;
        } catch (IOException e) {
            plugin.getLogger().severe("No se pudo guardar la cárcel / Cannot save jail: " + e.getMessage());
            return false;
        }
    }

    // ---- Entrar y salir ----
    private File file(UUID id) { return new File(plugin.getDataFolder(), "jail/" + id + ".yml"); }

    /** Pertenencias retenidas; null si no hay. */
    List<?> storedInventory(UUID id) {
        File file = file(id);
        return file.exists() ? YamlConfiguration.loadConfiguration(file).getList("inventory") : null;
    }

    public void sentence(UUID id, Punishment sentence) {
        sentences.put(id, sentence);
        inside.remove(id);
        Player p = Bukkit.getPlayer(id);
        if (p != null) enter(p);
    }

    private void enter(Player p) {
        Punishment sentence = sentences.get(p.getUniqueId());
        if (sentence == null || p.isDead()) return; // muerto: se reintenta en el siguiente tick
        if (plugin.staff().onDuty(p)) plugin.staff().disableDuty(p);
        p.closeInventory(); // devuelve al inventario lo que esté en el cursor o la mesa de crafteo
        File file = file(p.getUniqueId());
        boolean first = !file.exists();
        if (first) {
            try {
                plugin.staff().capture(p).save(file);
            } catch (IOException e) {
                // Sin copia en disco no se toca el inventario.
                plugin.getLogger().severe("No se pudo guardar / Cannot save " + file + ": " + e.getMessage());
                return;
            }
        }
        p.getInventory().clear();
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        p.setGameMode(GameMode.ADVENTURE);
        p.setFlying(false);
        p.setAllowFlight(false);
        Location jail = location();
        if (jail != null) {
            p.leaveVehicle();
            p.teleport(jail);
        }
        inside.add(p.getUniqueId());
        Component blank = Component.text(" ");
        for (int i = 0; i < 100; i++) p.sendMessage(blank);
        plugin.punishments().tell(p, "notice.jailed", sentence);
        Compat.sound(plugin, p, "warn");
    }

    /** Fin de la condena (cumplida o retirada). Si está desconectado, ocurre al volver. */
    public void release(UUID id) {
        sentences.remove(id);
        inside.remove(id);
        Player p = Bukkit.getPlayer(id);
        if (p != null) free(p);
    }

    private void free(Player p) {
        File file = file(p.getUniqueId());
        if (!file.exists()) return;
        YamlConfiguration data = YamlConfiguration.loadConfiguration(file);
        if (!plugin.staff().apply(p, data, plugin.getConfig().getBoolean("jail.return-to-previous-location", true))) {
            plugin.getLogger().severe("Inventario de preso ilegible / Unreadable jail snapshot: " + file);
            return;
        }
        plugin.staff().archive(file, p.getUniqueId(), "");
        p.sendMessage(plugin.lang().block("notice.released"));
        Compat.sound(plugin, p, "toggle-on");
    }

    // ---- Conexión ----
    public void handleJoin(Player p) {
        UUID id = p.getUniqueId();
        Punishment sentence = sentences.get(id);
        if (sentence == null) {
            free(p); // condena retirada mientras estaba fuera
            return;
        }
        sentence = file(id).exists() ? skipOfflineTime(id, sentence) : startClock(sentence);
        if (sentence.isActive()) {
            sentences.put(id, sentence);
            enter(p);
        } else {
            served(id, sentence);
        }
    }

    private boolean countsOffline() { return plugin.getConfig().getBoolean("jail.count-offline-time", false); }

    /**
     * Todavía no pisó la cárcel (lo encarcelaron desconectado, o se fue antes de entrar):
     * la condena empieza a contar ahora, con su duración completa.
     */
    private Punishment startClock(Punishment s) {
        if (s.expires() == 0 || countsOffline()) return s;
        long expires = System.currentTimeMillis() + Math.max(0, s.expires() - s.created());
        plugin.db().setExpires(s.id(), expires);
        return new Punishment(s.id(), s.type(), s.target(), s.targetName(), s.ip(), s.staffName(), s.reason(),
                s.created(), expires, s.active(), s.removedBy());
    }

    /**
     * Si el tiempo desconectado no cuenta, se alarga la condena lo que estuvo fuera.
     * La salida se toma de quit-at; si el servidor se cayó sin guardarla, de la última marca seen-at.
     */
    private Punishment skipOfflineTime(UUID id, Punishment s) {
        File file = file(id);
        if (!file.exists()) return s;
        YamlConfiguration data = YamlConfiguration.loadConfiguration(file);
        long quit = data.getLong("quit-at");
        if (quit <= 0) quit = data.getLong("seen-at");
        data.set("quit-at", null);
        data.set("seen-at", System.currentTimeMillis());
        save(data, file);
        if (quit <= 0) return s;
        if (s.expires() == 0 || countsOffline()) return s;
        long away = Math.max(0, System.currentTimeMillis() - quit);
        plugin.db().extend(s.id(), away);
        return new Punishment(s.id(), s.type(), s.target(), s.targetName(), s.ip(), s.staffName(), s.reason(),
                s.created(), s.expires() + away, s.active(), s.removedBy());
    }

    /**
     * La condena se queda en memoria: si vuelve a entrar mientras esta sesión todavía se cierra
     * ("logged in from another location"), la salida vieja llega después del pre-login nuevo y,
     * si se borrara, el preso quedaría libre. Solo release/served la quitan.
     */
    public void handleQuit(Player p) {
        markQuit(p);
        inside.remove(p.getUniqueId());
    }

    private void markQuit(Player p) {
        File file = file(p.getUniqueId());
        if (!isJailed(p.getUniqueId()) || !file.exists()) return;
        YamlConfiguration data = YamlConfiguration.loadConfiguration(file);
        data.set("quit-at", System.currentTimeMillis());
        save(data, file);
    }

    public void shutdown() {
        for (Player p : Bukkit.getOnlinePlayers()) markQuit(p);
    }

    private void save(YamlConfiguration data, File file) {
        try {
            data.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("No se pudo guardar / Cannot save " + file + ": " + e.getMessage());
        }
    }

    private void served(UUID id, Punishment s) {
        plugin.db().deactivateId(s.id(), null);
        plugin.audit("SysGuard", "JAIL SERVED #" + s.id() + " " + s.targetName());
        release(id);
    }

    /** Cada minuto deja la hora en el archivo del preso, por si el servidor se cae sin apagarse. */
    private void heartbeat() {
        long now = System.currentTimeMillis();
        for (UUID id : inside) {
            File file = file(id);
            if (!file.exists() || Bukkit.getPlayer(id) == null) continue;
            YamlConfiguration data = YamlConfiguration.loadConfiguration(file);
            data.set("seen-at", now);
            save(data, file);
        }
    }

    private void tick() {
        if (++ticks % 60 == 0) heartbeat();
        for (Map.Entry<UUID, Punishment> entry : sentences.entrySet()) {
            Player p = Bukkit.getPlayer(entry.getKey());
            if (p == null) continue;
            Punishment s = entry.getValue();
            if (!s.isActive()) {
                served(entry.getKey(), s);
            } else if (!inside.contains(entry.getKey())) {
                enter(p);
            } else {
                p.sendActionBar(plugin.lang().text("jail.actionbar", "duration", plugin.punishments().remaining(s)));
                keepInside(p);
            }
        }
    }

    /** Devuelve al preso si se aleja más del radio configurado. */
    public void keepInside(Player p) {
        Location jail = location();
        if (jail == null || !inside.contains(p.getUniqueId()) || p.isDead()) return;
        double radius = Math.max(1, plugin.getConfig().getDouble("jail.radius", 8));
        if (!p.getWorld().equals(jail.getWorld()) || p.getLocation().distanceSquared(jail) > radius * radius) {
            p.leaveVehicle();
            p.teleport(jail);
        }
    }
}
