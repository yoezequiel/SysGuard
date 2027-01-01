package dev.sysguard;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.Objects;

/**
 * Inventario de un jugador conectado en 6 filas, con armadura y segunda mano.
 * Casilleros 0-35 inventario, 36-39 botas a casco, 40 segunda mano (como la vista offline).
 * Se sincroniza cada tick en las dos direcciones.
 */
final class LiveInventory implements InventoryHolder {
    static final int USABLE = 41;

    private final SysGuard plugin;
    private final Player viewer, target;
    private final Inventory inv;
    private ItemStack[] last;
    private BukkitTask task;

    private LiveInventory(SysGuard plugin, Player viewer, Player target) {
        this.plugin = plugin;
        this.viewer = viewer;
        this.target = target;
        this.inv = Bukkit.createInventory(this, 54, plugin.lang().text("invsee.live-title", "player", target.getName()));
    }

    static Inventory open(SysGuard plugin, Player viewer, Player target) {
        LiveInventory v = new LiveInventory(plugin, viewer, target);
        v.last = v.targetContents();
        for (int i = 0; i < USABLE; i++) v.inv.setItem(i, copy(v.last[i]));
        ItemStack filler = Compat.item(Compat.material("GRAY_STAINED_GLASS_PANE", org.bukkit.Material.STONE), Component.text(" "), List.of());
        for (int i = USABLE; i < 54; i++) v.inv.setItem(i, filler);
        viewer.openInventory(v.inv);
        v.task = Bukkit.getScheduler().runTaskTimer(plugin, v::sync, 1L, 1L);
        return v.inv;
    }

    Inventory inventory() { return inv; }

    @Override
    public Inventory getInventory() { return inv; }

    static boolean isFiller(Inventory top, int rawSlot) {
        return top.getHolder() instanceof LiveInventory && rawSlot >= USABLE && rawSlot < 54;
    }

    private ItemStack[] targetContents() {
        ItemStack[] c = target.getInventory().getContents();
        ItemStack[] out = new ItemStack[USABLE];
        for (int i = 0; i < USABLE && i < c.length; i++) out[i] = copy(c[i]);
        return out;
    }

    private ItemStack[] viewContents() {
        ItemStack[] out = new ItemStack[USABLE];
        for (int i = 0; i < USABLE; i++) out[i] = copy(inv.getItem(i));
        return out;
    }

    private static ItemStack copy(ItemStack i) { return i == null || i.getType().isAir() ? null : i.clone(); }

    private static boolean same(ItemStack[] a, ItemStack[] b) {
        for (int i = 0; i < USABLE; i++) if (!Objects.equals(a[i], b[i])) return false;
        return true;
    }

    private void sync() {
        boolean viewing = viewer.isOnline() && viewer.getOpenInventory().getTopInventory().equals(inv);
        if (!viewing || !target.isOnline()) {
            task.cancel();
            if (viewing) viewer.closeInventory();
            return;
        }
        ItemStack[] mine = viewContents();
        if (!same(mine, last)) {
            // el staff movió algo: se aplica al jugador
            ItemStack[] full = target.getInventory().getContents();
            for (int i = 0; i < USABLE && i < full.length; i++) full[i] = copy(mine[i]);
            target.getInventory().setContents(full);
            last = mine;
            return;
        }
        ItemStack[] theirs = targetContents();
        if (!same(theirs, last)) {
            for (int i = 0; i < USABLE; i++) if (!Objects.equals(theirs[i], last[i])) inv.setItem(i, copy(theirs[i]));
            last = theirs;
        }
    }
}
