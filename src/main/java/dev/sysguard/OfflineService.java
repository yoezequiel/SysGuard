package dev.sysguard;

import dev.sysguard.Database.Pending;
import dev.sysguard.Database.Punishment;
import dev.sysguard.Punishments.Target;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Jugadores desconectados. Paper no permite editar sus datos sin NMS, así que:
 * al salir se guarda una foto (offline/&lt;uuid&gt;.yml) para consultarla, y lo que modifica al jugador
 * queda pendiente en la base de datos hasta que vuelva a entrar.
 */
public final class OfflineService {
    private static final String WARN = "warn-";

    private final SysGuard plugin;

    public OfflineService(SysGuard plugin) { this.plugin = plugin; }

    // ---- Foto al salir ----
    private File file(UUID id) { return new File(plugin.getDataFolder(), "offline/" + id + ".yml"); }

    /** Llamar después de salir del modo staff y antes de que la cárcel olvide al preso. */
    public void snapshot(Player p) {
        UUID id = p.getUniqueId();
        YamlConfiguration data = new YamlConfiguration();
        // Un preso lleva el inventario vacío: el suyo es el que guarda la cárcel.
        List<?> held = plugin.jail().isJailed(id) ? plugin.jail().storedInventory(id) : null;
        data.set("inventory", held != null ? held : Arrays.asList(p.getInventory().getContents()));
        data.set("enderchest", Arrays.asList(p.getEnderChest().getContents()));
        Location at = p.getLocation();
        data.set("world", at.getWorld().getName());
        data.set("x", at.getX());
        data.set("y", at.getY());
        data.set("z", at.getZ());
        data.set("yaw", (double) at.getYaw());
        data.set("pitch", (double) at.getPitch());
        data.set("saved-at", System.currentTimeMillis());
        try {
            data.save(file(id));
        } catch (IOException e) {
            plugin.getLogger().warning("No se pudo guardar / Cannot save " + file(id) + ": " + e.getMessage());
        }
    }

    /** null si el jugador no ha salido desde que existe esta función. */
    private YamlConfiguration load(UUID id) {
        File file = file(id);
        return file.exists() ? YamlConfiguration.loadConfiguration(file) : null;
    }

    /** Al apagar el servidor no hay evento de salida. */
    public void shutdown() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            plugin.db().savePlayer(p.getUniqueId(), p.getName(), Punishments.ip(p), Punishments.weight(p),
                    p.hasPermission("sysguard.staff"));
            snapshot(p);
        }
    }

    // ---- Consultas ----
    /** Muestra el inventario o ender chest guardado. Es un menú: no se puede tocar nada. */
    public void inspect(Player viewer, Target target, boolean ender) {
        if (!viewer.isOnline() || !plugin.punishments().canTarget(viewer, target)) return;
        YamlConfiguration data = load(target.uuid());
        List<?> items = data == null ? null : data.getList(ender ? "enderchest" : "inventory");
        if (items == null) {
            plugin.lang().send(viewer, "offline.no-data", "player", target.name());
            return;
        }
        Menu menu = new Menu(ender ? 3 : 6, plugin.lang().text(ender ? "offline.ender-title" : "offline.inv-title",
                "player", target.name()));
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i) instanceof ItemStack item) menu.set(i, item.clone());
        }
        viewer.openInventory(menu.getInventory());
        plugin.lang().send(viewer, "offline.saved-at", "date", plugin.lang().date(data.getLong("saved-at")));
        plugin.audit(viewer.getName(), (ender ? "ENDERSEE " : "INVSEE ") + target.name() + " (offline)");
    }

    /** Va al punto donde se desconectó. */
    public void teleport(Player staff, Target target) {
        if (!staff.isOnline()) return;
        YamlConfiguration data = load(target.uuid());
        var world = data == null ? null : Bukkit.getWorld(data.getString("world", ""));
        if (world == null) {
            plugin.lang().send(staff, "offline.no-data", "player", target.name());
            return;
        }
        staff.teleport(new Location(world, data.getDouble("x"), data.getDouble("y"), data.getDouble("z"),
                (float) data.getDouble("yaw"), (float) data.getDouble("pitch")));
        plugin.lang().send(staff, "offline.teleported", "player", target.name());
        plugin.audit(staff.getName(), "STP " + target.name() + " (offline)");
    }

    /** El freeze ya se conserva en la base de datos y se aplica al entrar. */
    public void toggleFreeze(CommandSender sender, Target target) {
        if (!plugin.punishments().canTarget(sender, target)) return;
        plugin.then(plugin.db().flags(target.uuid()), flags -> {
            boolean on = !flags.contains("frozen");
            plugin.db().setFlag(target.uuid(), "frozen", on);
            plugin.lang().send(sender, on ? "offline.frozen" : "offline.unfrozen", "player", target.name());
            plugin.audit(SysGuard.nameOf(sender), (on ? "FREEZE " : "UNFREEZE ") + target.name() + " (offline)");
        });
    }

    // ---- Acciones pendientes ----
    public void queue(CommandSender sender, Target target, String action, String value) {
        if (!plugin.punishments().canTarget(sender, target)) return;
        String staff = SysGuard.nameOf(sender);
        plugin.then(plugin.db().addPending(target.uuid(), action, value, staff, Punishments.senderWeight(sender)),
                x -> {
                    plugin.lang().send(sender, "pending.queued", "player", target.name(), "action", label(action));
                    plugin.audit(staff, "PENDING " + action + " " + target.name()
                            + (value.isEmpty() ? "" : " " + value));
                });
    }

    /** La advertencia a un desconectado se le muestra cuando vuelva. */
    public void warnLater(Punishment warn) {
        plugin.db().addPending(warn.target(), WARN + warn.id(), String.valueOf(warn.id()), warn.staffName(),
                Integer.MAX_VALUE);
    }

    public String label(String action) { return plugin.lang().raw("action." + action); }

    /** Lo pendiente que un miembro del staff puede ver y cancelar (los avisos no cuentan). */
    public static List<Pending> actions(List<Pending> pending) {
        return pending.stream().filter(a -> !a.action().startsWith(WARN)).toList();
    }

    public void cancel(CommandSender sender, Target target) {
        if (!plugin.punishments().canTarget(sender, target)) return;
        plugin.then(plugin.db().pending(target.uuid()), pending -> {
            int weight = Punishments.senderWeight(sender);
            int count = 0;
            for (Pending a : actions(pending)) {
                // Lo que dejó un rango superior no se puede cancelar.
                if (!plugin.punishments().canAffect(weight, a.weight())) continue;
                plugin.db().deletePending(target.uuid(), a.action());
                count++;
            }
            plugin.lang().send(sender, "pending.cancelled", "player", target.name(), "count", count);
            if (count > 0) plugin.audit(SysGuard.nameOf(sender), "PENDING CANCEL " + target.name());
        });
    }

    public void handleJoin(Player p) {
        plugin.then(plugin.db().pending(p.getUniqueId()), pending -> {
            if (!p.isOnline()) return;
            for (Pending a : pending) {
                if (a.action().startsWith(WARN)) deliverWarn(p, a);
                else run(p, a);
            }
        });
    }

    private void deliverWarn(Player p, Pending a) {
        plugin.db().deletePending(p.getUniqueId(), a.action());
        plugin.then(plugin.db().punishmentById(Long.parseLong(a.value())), warn -> {
            if (warn == null || !warn.isActive() || !p.isOnline()) return;
            plugin.punishments().tell(p, "notice.warned", warn);
            Compat.sound(plugin, p, "warn");
        });
    }

    private void run(Player p, Pending a) {
        // Preso, en modo staff o muerto: el inventario o la posición no son los suyos. Queda para otra vez.
        if (plugin.jail().isJailed(p.getUniqueId()) || plugin.staff().onDuty(p) || p.isDead()) return;
        plugin.db().deletePending(p.getUniqueId(), a.action());
        // Pudo subir de rango mientras estaba fuera.
        if (!plugin.punishments().canAffect(a.weight(), Punishments.weight(p)) || !apply(p, a)) {
            plugin.audit("SysGuard", "PENDING DISCARDED " + a.action() + " " + p.getName());
            return;
        }
        plugin.notifyStaff("sysguard.staff", "pending.applied", "player", p.getName(),
                "action", label(a.action()), "staff", a.staffName());
        plugin.audit(a.staffName(), "PENDING APPLIED " + a.action() + " " + p.getName());
    }

    private boolean apply(Player p, Pending a) {
        switch (a.action()) {
            case "clearinv" -> p.getInventory().clear();
            case "heal" -> {
                p.setHealth(p.getMaxHealth());
                p.setFoodLevel(20);
                p.setFireTicks(0);
            }
            case "feed" -> {
                p.setFoodLevel(20);
                p.setSaturation(20);
            }
            case "gamemode" -> p.setGameMode(GameMode.valueOf(a.value()));
            case "bring" -> {
                String[] part = a.value().split(";");
                var world = Bukkit.getWorld(part[0]);
                if (world == null) return false;
                p.teleport(new Location(world, Double.parseDouble(part[1]), Double.parseDouble(part[2]),
                        Double.parseDouble(part[3])));
            }
            case "restore" -> {
                File backup = new File(plugin.staff().backupDir(), a.value());
                return backup.exists() && plugin.staff().restoreBackup(p, backup);
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** Destino de "traer" en el formato que lee apply(). */
    public static String encode(Location at) {
        return at.getWorld().getName() + ";" + at.getX() + ";" + at.getY() + ";" + at.getZ();
    }
}
