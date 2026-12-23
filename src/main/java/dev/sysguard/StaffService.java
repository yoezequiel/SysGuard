package dev.sysguard;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Modo staff, vanish y freeze. */
public final class StaffService {
    private final SysGuard plugin;
    private final NamespacedKey toolKey;
    private final Set<UUID> onDuty = ConcurrentHashMap.newKeySet();
    private final Set<UUID> vanished = ConcurrentHashMap.newKeySet();
    private final Set<UUID> frozen = ConcurrentHashMap.newKeySet();
    private final Set<UUID> god = ConcurrentHashMap.newKeySet();
    private BukkitTask reminder;

    public StaffService(SysGuard plugin) {
        this.plugin = plugin;
        this.toolKey = new NamespacedKey(plugin, "tool");
    }

    public void start() {
        if (reminder != null) reminder.cancel();
        reminder = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (UUID id : vanished) {
                Player p = Bukkit.getPlayer(id);
                if (p != null) p.sendActionBar(plugin.lang().text("vanish.actionbar"));
            }
            for (UUID id : frozen) {
                Player p = Bukkit.getPlayer(id);
                if (p != null) warnFrozen(p);
            }
        }, 40L, 40L);
    }

    public void shutdown() {
        if (reminder != null) reminder.cancel();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (onDuty(p)) disableDutyKeepingVanish(p);
        }
    }

    public boolean onDuty(Player p) { return onDuty.contains(p.getUniqueId()); }
    public boolean isVanished(UUID id) { return vanished.contains(id); }
    public boolean isFrozen(UUID id) { return frozen.contains(id); }
    public boolean isGod(UUID id) { return god.contains(id); }

    public boolean toggleGod(UUID id) {
        if (god.remove(id)) return false;
        god.add(id);
        return true;
    }

    // ---- Modo staff ----
    private File snapshotFile(Player p) {
        return new File(plugin.getDataFolder(), "staffmode/" + p.getUniqueId() + ".yml");
    }

    public void toggleDuty(Player p) {
        if (onDuty(p)) disableDuty(p);
        else enableDuty(p);
    }

    private void enableDuty(Player p) {
        p.closeInventory();
        YamlConfiguration data = new YamlConfiguration();
        data.set("inventory", Arrays.asList(p.getInventory().getContents()));
        data.set("gamemode", p.getGameMode().name());
        data.set("allow-flight", p.getAllowFlight());
        data.set("flying", p.isFlying());
        data.set("level", p.getLevel());
        data.set("exp", (double) p.getExp());
        data.set("health", p.getHealth());
        data.set("food", p.getFoodLevel());
        data.set("location", p.getLocation());
        data.set("was-vanished", isVanished(p.getUniqueId()));
        data.set("effects", new ArrayList<>(p.getActivePotionEffects()));
        try {
            // Síncrono a propósito: el inventario debe estar en disco antes de vaciarlo.
            data.save(snapshotFile(p));
        } catch (IOException e) {
            plugin.getLogger().severe("No se pudo guardar el inventario / Cannot save inventory: " + e.getMessage());
            plugin.lang().send(p, "staffmode.save-error");
            return;
        }
        onDuty.add(p.getUniqueId());
        p.getInventory().clear();
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        try {
            p.setGameMode(GameMode.valueOf(plugin.getConfig().getString("staffmode.gamemode", "SURVIVAL")
                    .toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            p.setGameMode(GameMode.SURVIVAL);
        }
        p.setAllowFlight(true);
        if (plugin.getConfig().getBoolean("staffmode.night-vision", true)) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.NIGHT_VISION, Integer.MAX_VALUE, 0, false, false));
        }
        if (plugin.getConfig().getBoolean("staffmode.vanish", true)) setVanished(p, true);
        giveTools(p);
        plugin.lang().send(p, "staffmode.enabled");
        Compat.sound(plugin, p, "toggle-on");
        plugin.audit(p.getName(), "STAFFMODE ON");
    }

    public void disableDuty(Player p) {
        onDuty.remove(p.getUniqueId());
        if (restore(p)) {
            plugin.lang().send(p, "staffmode.disabled");
            Compat.sound(plugin, p, "toggle-off");
            plugin.audit(p.getName(), "STAFFMODE OFF");
        }
    }

    /** Devuelve el estado guardado; también recupera tras una caída del servidor. */
    public boolean restore(Player p) {
        File file = snapshotFile(p);
        if (!file.exists()) return false;
        YamlConfiguration data = YamlConfiguration.loadConfiguration(file);
        List<?> items = data.getList("inventory");
        if (items == null) {
            // Archivo dañado: se conserva para recuperarlo a mano.
            plugin.getLogger().severe("Snapshot ilegible / Unreadable snapshot: " + file);
            return false;
        }
        p.closeInventory();
        p.getInventory().clear();
        ItemStack[] contents = new ItemStack[p.getInventory().getContents().length];
        for (int i = 0; i < Math.min(contents.length, items.size()); i++) {
            if (items.get(i) instanceof ItemStack item) contents[i] = item;
        }
        p.getInventory().setContents(contents);
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        for (Object e : data.getList("effects", List.of())) {
            if (e instanceof PotionEffect effect) p.addPotionEffect(effect);
        }
        Location location = data.getLocation("location");
        if (plugin.getConfig().getBoolean("staffmode.restore-location", false) && location != null) {
            p.teleport(location);
        }
        p.setGameMode(GameMode.valueOf(data.getString("gamemode", "SURVIVAL")));
        p.setAllowFlight(data.getBoolean("allow-flight"));
        p.setFlying(data.getBoolean("allow-flight") && data.getBoolean("flying"));
        p.setLevel(data.getInt("level"));
        p.setExp((float) data.getDouble("exp"));
        p.setHealth(Math.max(1, Math.min(data.getDouble("health", 20), p.getMaxHealth())));
        p.setFoodLevel(data.getInt("food", 20));
        p.setFallDistance(0);
        setVanished(p, data.getBoolean("was-vanished"));
        if (!file.delete()) plugin.getLogger().warning("No se pudo borrar / Cannot delete " + file);
        return true;
    }

    private void giveTools(Player p) {
        ConfigurationSection tools = plugin.getConfig().getConfigurationSection("staffmode.tools");
        if (tools == null) return;
        for (String id : tools.getKeys(false)) {
            int slot = tools.getInt(id + ".slot", -1);
            if (slot < 0 || slot > 8 || !tools.getBoolean(id + ".enabled", true)) continue;
            ItemStack item = Compat.item(Compat.material(tools.getString(id + ".material"), Material.STICK),
                    plugin.lang().text("tool." + id + ".name"), plugin.lang().lines("tool." + id + ".lore"));
            ItemMeta meta = item.getItemMeta();
            meta.getPersistentDataContainer().set(toolKey, PersistentDataType.STRING, id);
            item.setItemMeta(meta);
            p.getInventory().setItem(slot, item);
        }
    }

    public String toolId(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(toolKey, PersistentDataType.STRING);
    }

    // ---- Vanish ----
    public void setVanished(Player p, boolean value) {
        boolean changed = value ? vanished.add(p.getUniqueId()) : vanished.remove(p.getUniqueId());
        plugin.db().setFlag(p.getUniqueId(), "vanish", value);
        if (value) p.setMetadata("vanished", new FixedMetadataValue(plugin, true));
        else p.removeMetadata("vanished", plugin);
        p.setCollidable(!value);
        for (Player viewer : Bukkit.getOnlinePlayers()) updateVisibility(viewer, p);
        if (changed && plugin.isEnabled()) {
            plugin.lang().send(p, value ? "vanish.enabled" : "vanish.disabled");
            plugin.notifyStaff("sysguard.vanish.see", value ? "vanish.notify-on" : "vanish.notify-off",
                    "player", p.getName());
        }
    }

    public void updateVisibility(Player viewer, Player target) {
        if (viewer.equals(target) || !plugin.isEnabled()) return;
        if (isVanished(target.getUniqueId()) && !viewer.hasPermission("sysguard.vanish.see")) {
            viewer.hidePlayer(plugin, target);
        } else {
            viewer.showPlayer(plugin, target);
        }
    }

    // ---- Freeze ----
    public void setFrozen(CommandSender staff, Player target, boolean value) {
        if (value) frozen.add(target.getUniqueId());
        else frozen.remove(target.getUniqueId());
        plugin.db().setFlag(target.getUniqueId(), "frozen", value);
        if (value) {
            target.closeInventory();
            warnFrozen(target);
        } else {
            plugin.lang().send(target, "freeze.released");
        }
        plugin.notifyStaff("sysguard.staff", value ? "freeze.notify-on" : "freeze.notify-off",
                "player", target.getName(), "staff", SysGuard.nameOf(staff));
        plugin.audit(SysGuard.nameOf(staff), (value ? "FREEZE " : "UNFREEZE ") + target.getName());
    }

    private void warnFrozen(Player p) {
        p.showTitle(Title.title(plugin.lang().text("freeze.title"), plugin.lang().text("freeze.subtitle")));
        for (Component line : plugin.lang().lines("freeze.message")) p.sendMessage(line);
    }

    // ---- Conexión / desconexión ----
    public void handleJoin(Player p) {
        // Recupera el inventario si el servidor se cayó con el modo staff activo.
        if (!onDuty(p) && restore(p)) plugin.lang().send(p, "staffmode.recovered");
        for (Player other : Bukkit.getOnlinePlayers()) {
            updateVisibility(p, other);
            updateVisibility(other, p);
        }
        plugin.then(plugin.db().flags(p.getUniqueId()), flags -> {
            if (!p.isOnline()) return;
            if (flags.contains("vanish") && p.hasPermission("sysguard.vanish")) setVanished(p, true);
            if (flags.contains("frozen")) {
                frozen.add(p.getUniqueId());
                warnFrozen(p);
            }
        });
    }

    public void handleQuit(Player p) {
        if (onDuty(p)) disableDutyKeepingVanish(p);
        god.remove(p.getUniqueId());
        if (frozen.remove(p.getUniqueId())) {
            plugin.notifyStaff("sysguard.staff", "freeze.logout", "player", p.getName());
            String command = plugin.getConfig().getString("freeze.logout-command", "");
            if (command != null && !command.isBlank()) {
                Bukkit.getScheduler().runTask(plugin, () -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                        command.replace("{player}", p.getName())));
            }
        }
        vanished.remove(p.getUniqueId());
    }

    /** Sale del modo staff sin perder el vanish para la próxima conexión. */
    private void disableDutyKeepingVanish(Player p) {
        boolean wasVanished = isVanished(p.getUniqueId());
        onDuty.remove(p.getUniqueId());
        restore(p);
        plugin.db().setFlag(p.getUniqueId(), "vanish", wasVanished);
    }
}
