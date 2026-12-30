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
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import net.kyori.adventure.text.Component;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Jugadores desconectados. Paper no permite editar sus datos sin NMS, así que:
 * al salir se guarda una foto (offline/&lt;uuid&gt;.yml) para consultarla, y lo que modifica al jugador
 * queda pendiente en la base de datos hasta que vuelva a entrar.
 * Con sysguard.invsee.modify la foto se puede editar: los cambios se guardan en offline/edits/&lt;uuid&gt;.yml
 * y se aplican al entrar, antes que la cárcel o cualquier acción pendiente.
 */
public final class OfflineService {
    private static final String WARN = "warn-";

    /** Huecos del inventario de un jugador: 36 normales, 4 de armadura y la segunda mano. */
    private static final int PLAYER_SLOTS = 41;
    private static final int ENDER_SLOTS = 27;

    private final SysGuard plugin;
    /** Un editor abierto por inventario: dos personas editando a la vez se pisarían. */
    private final Map<String, Editor> editors = new HashMap<>();

    public OfflineService(SysGuard plugin) { this.plugin = plugin; }

    /** Inventario editable de un desconectado. */
    public static final class Editor implements InventoryHolder {
        private final UUID target;
        private final String name;
        private final boolean ender;
        private final int usable;
        private final List<ItemStack> original;
        private Inventory inventory;

        private Editor(UUID target, String name, boolean ender, List<ItemStack> original) {
            this.target = target;
            this.name = name;
            this.ender = ender;
            this.usable = ender ? ENDER_SLOTS : PLAYER_SLOTS;
            this.original = original;
        }

        @Override
        public Inventory getInventory() { return inventory; }

        private String key() { return key(target, ender); }

        private static String key(UUID target, boolean ender) { return target + (ender ? ":ender" : ":inv"); }
    }

    // ---- Foto al salir ----
    private File file(UUID id) { return new File(plugin.getDataFolder(), "offline/" + id + ".yml"); }

    private File editFile(UUID id) { return new File(plugin.getDataFolder(), "offline/edits/" + id + ".yml"); }

    /** Llamar después de salir del modo staff y antes de que la cárcel olvide al preso. */
    public void snapshot(Player p) {
        UUID id = p.getUniqueId();
        // Estuvo conectado sin que se aplicara: su inventario ya cambió y aplicarla después duplicaría objetos.
        discardEdits(p);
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
    /**
     * Muestra el inventario o ender chest guardado. Con sysguard.invsee.modify se puede editar, salvo que la foto
     * no sea fiable (el servidor se cayó con el jugador dentro), esté preso o alguien más lo esté editando.
     */
    public void inspect(Player viewer, Target target, boolean ender) {
        if (!viewer.isOnline() || !plugin.punishments().canTarget(viewer, target)) return;
        YamlConfiguration data = load(target.uuid());
        List<?> items = data == null ? null : data.getList(ender ? "enderchest" : "inventory");
        if (items == null) {
            plugin.lang().send(viewer, "offline.no-data", "player", target.name());
            return;
        }
        long savedAt = data.getLong("saved-at");
        if (!viewer.hasPermission("sysguard.invsee.modify")) {
            view(viewer, target, ender, items, savedAt, "offline.saved-at");
            return;
        }
        plugin.then(plugin.db().playerById(target.uuid()), known ->
                plugin.then(plugin.db().activeJail(target.uuid()), jail -> {
                    if (!viewer.isOnline()) return;
                    String blocked = null;
                    if (Bukkit.getPlayer(target.uuid()) != null) blocked = "offline.edit-online";
                    else if (jail != null) blocked = "offline.edit-jailed";
                    else if (known == null || savedAt < known.lastSeen()) blocked = "offline.edit-stale";
                    else if (editors.containsKey(Editor.key(target.uuid(), ender))) blocked = "offline.edit-busy";
                    if (blocked != null) {
                        view(viewer, target, ender, items, savedAt, "offline.saved-at");
                        plugin.lang().send(viewer, blocked, "player", target.name());
                    } else {
                        edit(viewer, target, ender, items, savedAt);
                    }
                }));
    }

    private void view(Player viewer, Target target, boolean ender, List<?> items, long savedAt, String note) {
        Menu menu = new Menu(ender ? 3 : 6, plugin.lang().text(ender ? "offline.ender-title" : "offline.inv-title",
                "player", target.name()));
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i) instanceof ItemStack item) menu.set(i, item.clone());
        }
        viewer.openInventory(menu.getInventory());
        plugin.lang().send(viewer, note, "date", plugin.lang().date(savedAt));
        plugin.audit(viewer.getName(), (ender ? "ENDERSEE " : "INVSEE ") + target.name() + " (offline)");
    }

    private void edit(Player viewer, Target target, boolean ender, List<?> items, long savedAt) {
        Editor editor = new Editor(target.uuid(), target.name(), ender, slots(items, ender ? ENDER_SLOTS : PLAYER_SLOTS));
        Inventory inv = Bukkit.createInventory(editor, ender ? 27 : 54,
                plugin.lang().text(ender ? "offline.ender-edit-title" : "offline.inv-edit-title", "player", target.name()));
        editor.inventory = inv;
        for (int i = 0; i < editor.usable; i++) {
            ItemStack item = editor.original.get(i);
            if (item != null) inv.setItem(i, item.clone());
        }
        ItemStack filler = Compat.item(Compat.material("GRAY_STAINED_GLASS_PANE", org.bukkit.Material.STONE),
                Component.text(" "), List.of());
        for (int i = editor.usable; i < inv.getSize(); i++) inv.setItem(i, filler);
        editors.put(editor.key(), editor);
        viewer.openInventory(inv);
        plugin.lang().send(viewer, "offline.edit-open", "date", plugin.lang().date(savedAt));
        plugin.audit(viewer.getName(), (ender ? "ENDERSEE " : "INVSEE ") + target.name() + " (offline, edición)");
    }

    /** La lista guardada con huecos vacíos como null y el tamaño exacto. */
    private static List<ItemStack> slots(List<?> items, int size) {
        List<ItemStack> out = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            out.add(i < items.size() && items.get(i) instanceof ItemStack item && !item.getType().isAir()
                    ? item.clone() : null);
        }
        return out;
    }

    private void save(Editor editor, Player viewer) {
        if (editors.get(editor.key()) != editor) return;
        editors.remove(editor.key());
        List<ItemStack> now = new ArrayList<>(editor.usable);
        for (int i = 0; i < editor.usable; i++) {
            ItemStack item = editor.inventory.getItem(i);
            now.add(item == null || item.getType().isAir() ? null : item.clone());
        }
        boolean changed = false;
        for (int i = 0; i < editor.usable; i++) {
            if (!Objects.equals(now.get(i), editor.original.get(i))) changed = true;
        }
        if (!changed) return;
        String field = editor.ender ? "enderchest" : "inventory";
        Player target = Bukkit.getPlayer(editor.target);
        if (target != null) {
            // Entró mientras se editaba y aún no se le aplicó: su inventario sigue siendo el de la foto.
            put(target, editor.ender, now);
        } else {
            File file = editFile(editor.target);
            YamlConfiguration edits = file.exists() ? YamlConfiguration.loadConfiguration(file) : new YamlConfiguration();
            edits.set(field, now);
            edits.set("by", viewer == null ? "?" : viewer.getName());
            YamlConfiguration data = load(editor.target);
            try {
                file.getParentFile().mkdirs();
                edits.save(file);
                // La foto refleja la edición, para que otra consulta vea lo que recibirá.
                if (data != null) {
                    data.set(field, now);
                    data.save(file(editor.target));
                }
            } catch (IOException e) {
                plugin.getLogger().severe("No se pudo guardar / Cannot save " + file + ": " + e.getMessage());
                if (viewer != null) plugin.lang().send(viewer, "offline.edit-failed", "player", editor.name);
                return;
            }
        }
        if (viewer != null && viewer.isOnline()) plugin.lang().send(viewer, "offline.edit-saved", "player", editor.name);
        plugin.audit(viewer == null ? "?" : viewer.getName(),
                (editor.ender ? "ENDERSEE EDIT " : "INVSEE EDIT ") + editor.name + " (offline)");
    }

    private static void put(Player p, boolean ender, List<ItemStack> items) {
        ItemStack[] array = items.toArray(new ItemStack[0]);
        if (ender) p.getEnderChest().setContents(array);
        else p.getInventory().setContents(array);
    }

    /** Al entrar, antes que nada: le aplica lo editado y cierra los editores abiertos sobre él. */
    public void applyEdits(Player p) {
        File file = editFile(p.getUniqueId());
        if (file.exists()) applyFile(p, file);
        // Después: un editor abierto parte de la foto ya editada y es lo más reciente.
        for (Editor editor : new ArrayList<>(editors.values())) {
            if (!editor.target.equals(p.getUniqueId())) continue;
            for (var viewer : new ArrayList<>(editor.inventory.getViewers())) viewer.closeInventory();
            save(editor, null);
        }
    }

    private void applyFile(Player p, File file) {
        YamlConfiguration edits = YamlConfiguration.loadConfiguration(file);
        List<?> inv = edits.getList("inventory");
        List<?> ender = edits.getList("enderchest");
        if (inv != null) put(p, false, slots(inv, PLAYER_SLOTS));
        if (ender != null) put(p, true, slots(ender, ENDER_SLOTS));
        if (!file.delete()) plugin.getLogger().warning("No se pudo borrar / Cannot delete " + file);
        String by = edits.getString("by", "?");
        plugin.notifyStaff("sysguard.staff", "offline.edit-applied", "player", p.getName(), "staff", by);
        plugin.audit(by, "OFFLINE EDIT APPLIED " + p.getName());
    }

    /** Ediciones que ya no se pueden aplicar con seguridad. */
    public void discardEdits(Player p) {
        File file = editFile(p.getUniqueId());
        if (file.exists() && file.delete()) {
            plugin.getLogger().warning("Edición offline descartada / Offline edit discarded: " + p.getName());
            plugin.audit("SysGuard", "OFFLINE EDIT DISCARDED " + p.getName());
        }
    }

    /** Al apagar: lo que estaba abierto se guarda. */
    public void closeEditors() {
        for (Editor editor : new ArrayList<>(editors.values())) {
            Player viewer = null;
            for (var v : new ArrayList<>(editor.inventory.getViewers())) {
                if (v instanceof Player pl) viewer = pl;
                v.closeInventory();
            }
            save(editor, viewer);
        }
    }

    /** Impide meter o sacar objetos del relleno y guarda al cerrar. */
    public final class EditorEvents implements Listener {
        @EventHandler(priority = EventPriority.LOW)
        public void onClick(InventoryClickEvent event) {
            if (!(event.getInventory().getHolder() instanceof Editor editor)) return;
            if (event.getAction() == InventoryAction.COLLECT_TO_CURSOR) {
                event.setCancelled(true);
                return;
            }
            int raw = event.getRawSlot();
            int top = event.getInventory().getSize();
            if (raw >= editor.usable && raw < top) event.setCancelled(true);
            else if (raw >= top && event.isShiftClick()) event.setCancelled(true);
        }

        @EventHandler(priority = EventPriority.LOW)
        public void onDrag(InventoryDragEvent event) {
            if (!(event.getInventory().getHolder() instanceof Editor editor)) return;
            int top = event.getInventory().getSize();
            for (int raw : event.getRawSlots()) {
                if (raw >= editor.usable && raw < top) {
                    event.setCancelled(true);
                    return;
                }
            }
        }

        @EventHandler
        public void onClose(InventoryCloseEvent event) {
            if (event.getInventory().getHolder() instanceof Editor editor) {
                save(editor, event.getPlayer() instanceof Player p ? p : null);
            }
        }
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
