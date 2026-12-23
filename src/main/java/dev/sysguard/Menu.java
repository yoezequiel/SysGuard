package dev.sysguard;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Menú de cofre. Solo usa Inventory (no InventoryView, que cambió entre versiones). */
public final class Menu implements InventoryHolder {
    private final Inventory inventory;
    private final Map<Integer, Consumer<ClickType>> actions = new HashMap<>();

    public Menu(int rows, Component title) {
        inventory = Bukkit.createInventory(this, Math.max(1, Math.min(rows, 6)) * 9, title);
    }

    @Override
    public Inventory getInventory() { return inventory; }

    public int size() { return inventory.getSize(); }

    public void set(int slot, ItemStack item) { set(slot, item, null); }

    public void set(int slot, ItemStack item, Consumer<ClickType> action) {
        if (slot < 0 || slot >= inventory.getSize()) return;
        inventory.setItem(slot, item);
        if (action == null) actions.remove(slot);
        else actions.put(slot, action);
    }

    public void fill(SysGuard plugin) {
        Material material = Compat.material(plugin.getConfig().getString("menus.filler"), null);
        if (material == null) return;
        ItemStack filler = Compat.item(material, Component.text(" "), List.of());
        for (int i = 0; i < inventory.getSize(); i++) {
            if (inventory.getItem(i) == null) inventory.setItem(i, filler);
        }
    }

    public static final class Events implements Listener {
        private final SysGuard plugin;

        public Events(SysGuard plugin) { this.plugin = plugin; }

        @EventHandler
        public void onClick(InventoryClickEvent event) {
            if (!(event.getInventory().getHolder() instanceof Menu menu)) return;
            event.setCancelled(true);
            if (!(event.getWhoClicked() instanceof Player p)
                    || !menu.getInventory().equals(event.getClickedInventory())) return;
            ClickType click = event.getClick();
            if (click == ClickType.DOUBLE_CLICK) return;
            Consumer<ClickType> action = menu.actions.get(event.getSlot());
            if (action == null || !p.hasPermission("sysguard.menu")) return;
            Compat.sound(plugin, p, "click");
            // Un tick después: abrir o cerrar inventarios dentro del evento no es seguro.
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (p.isOnline()) action.accept(click);
            });
        }

        @EventHandler
        public void onDrag(InventoryDragEvent event) {
            if (event.getInventory().getHolder() instanceof Menu) event.setCancelled(true);
        }
    }
}
