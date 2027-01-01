package dev.sysguard;

import com.destroystokyo.paper.event.server.PaperServerListPingEvent;
import dev.sysguard.Database.Punishment;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

public final class StaffListener implements Listener {
    private final SysGuard plugin;
    /** Inventarios ajenos abiertos por un miembro del staff. */
    static final Map<UUID, Inventory> INSPECTING = new HashMap<>();
    static final Map<UUID, int[]> CLICKS = new HashMap<>();
    private final Map<String, long[]> mining = new HashMap<>();

    public StaffListener(SysGuard plugin) { this.plugin = plugin; }

    private StaffService staff() { return plugin.staff(); }

    private boolean locked(Player p) { return restrained(p) || staff().onDuty(p); }

    private boolean restrained(Player p) {
        return staff().isFrozen(p.getUniqueId()) || plugin.jail().isJailed(p.getUniqueId());
    }

    // ---- Conexión ----
    @EventHandler(priority = EventPriority.HIGH)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;
        UUID id = event.getUniqueId();
        String ip = event.getAddress().getHostAddress();
        try {
            Punishment ban = plugin.db().activeBan(id, ip).get(8, TimeUnit.SECONDS);
            if (ban != null) {
                event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, plugin.punishments().screen(ban));
                return;
            }
            if (plugin.getConfig().getBoolean("maintenance.enabled") && !allowedInMaintenance(id, event.getName())) {
                event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, plugin.lang().block("notice.maintenance"));
                return;
            }
            plugin.punishments().putMute(id, plugin.db().activeMute(id).get(8, TimeUnit.SECONDS));
            plugin.jail().cache(id, plugin.db().activeJail(id).get(8, TimeUnit.SECONDS));
        } catch (Exception e) {
            plugin.getLogger().warning("Comprobación de acceso fallida / Login check failed: " + e);
            if (plugin.getConfig().getBoolean("punishments.deny-login-on-error", true)) {
                event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, plugin.lang().block("notice.login-error"));
            }
        }
    }

    private boolean allowedInMaintenance(UUID id, String name) throws Exception {
        if (Bukkit.getOfflinePlayer(id).isOp()) return true;
        if (plugin.getConfig().getStringList("maintenance.allowed-players").stream()
                .anyMatch(name::equalsIgnoreCase)) return true;
        var data = plugin.db().playerById(id).get(8, TimeUnit.SECONDS);
        return data != null && data.staff();
    }

    private void remember(Player p) {
        plugin.db().savePlayer(p.getUniqueId(), p.getName(), Punishments.ip(p), Punishments.weight(p),
                p.hasPermission("sysguard.staff"));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        remember(p);
        // Antes que la cárcel o el modo staff toquen su inventario.
        plugin.offline().applyEdits(p);
        staff().handleJoin(p);
        plugin.jail().handleJoin(p);
        plugin.offline().handleJoin(p);
        plugin.then(plugin.db().alts(p.getUniqueId()), alts -> {
            if (!alts.isEmpty() && plugin.getConfig().getBoolean("alerts.alts", true)) {
                plugin.notifyStaff("sysguard.alerts", "alert.alts", "player", p.getName(), "alts",
                        String.join(", ", alts.stream().map(Database.PlayerData::name).limit(8).toArray(String[]::new)));
            }
        });
        if (p.hasPermission("sysguard.reports")) {
            plugin.then(plugin.db().pendingReports(), reports -> {
                if (!reports.isEmpty() && p.isOnline()) {
                    plugin.lang().send(p, "report.pending", "count", reports.size());
                }
            });
        }
    }

    /** El mensaje de entrada de un staff en vanish se oculta antes de difundirse. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onSilentJoin(PlayerJoinEvent event) {
        if (!event.getPlayer().hasPermission("sysguard.vanish")) return;
        try {
            if (plugin.db().flags(event.getPlayer().getUniqueId()).get(2, TimeUnit.SECONDS).contains("vanish")) {
                event.joinMessage(null);
            }
        } catch (Exception e) {
            plugin.getLogger().warning("Vanish join: " + e);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onQuit(PlayerQuitEvent event) {
        Player p = event.getPlayer();
        if (staff().isVanished(p.getUniqueId())) event.quitMessage(null);
        remember(p);
        staff().handleQuit(p);
        plugin.offline().snapshot(p);
        plugin.jail().handleQuit(p);
        INSPECTING.remove(p.getUniqueId());
        CLICKS.remove(p.getUniqueId());
        mining.keySet().removeIf(k -> k.startsWith(p.getUniqueId().toString()));
    }

    // ---- Herramientas ----
    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        Player p = event.getPlayer();
        if (restrained(p)) {
            event.setCancelled(true);
            return;
        }
        if (!staff().onDuty(p)) return;
        event.setCancelled(true);
        Action action = event.getAction();
        if (event.getHand() != EquipmentSlot.HAND
                || (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK)) return;
        String tool = staff().toolId(event.getItem());
        if (tool == null) return;
        switch (tool) {
            case "menu" -> plugin.menus().main(p);
            case "players" -> plugin.menus().players(p);
            case "reports" -> run(p, "reports");
            case "vanish" -> run(p, "vanish");
            case "exit" -> run(p, "staffmode");
            case "random" -> randomTeleport(p);
            default -> plugin.lang().send(p, "staffmode.use-on-player");
        }
    }

    private void run(Player p, String command) {
        Bukkit.getScheduler().runTask(plugin, () -> p.performCommand("sysguard:" + command));
    }

    private void randomTeleport(Player p) {
        var others = new ArrayList<Player>(Bukkit.getOnlinePlayers());
        others.removeIf(o -> o.equals(p) || o.hasPermission("sysguard.staff"));
        if (others.isEmpty()) {
            plugin.lang().send(p, "staffmode.nobody");
            return;
        }
        Player target = others.get(ThreadLocalRandom.current().nextInt(others.size()));
        p.teleport(target);
        plugin.lang().send(p, "teleport.to", "player", target.getName());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        Player p = event.getPlayer();
        if (restrained(p)) {
            event.setCancelled(true);
            return;
        }
        if (!staff().onDuty(p)) return;
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND || !(event.getRightClicked() instanceof Player target)) return;
        String tool = staff().toolId(p.getInventory().getItemInMainHand());
        if (tool == null) return;
        switch (tool) {
            case "inspect", "menu", "players" -> plugin.menus().player(p, target.getName());
            case "freeze" -> run(p, "freeze " + target.getName());
            case "invsee" -> run(p, "invsee " + target.getName());
            case "cps" -> run(p, "cps " + target.getName());
            default -> { }
        }
    }

    // ---- Protecciones de modo staff y freeze ----
    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (!staff().isFrozen(event.getPlayer().getUniqueId())) return;
        Location from = event.getFrom();
        Location to = event.getTo();
        if (to != null && (from.getX() != to.getX() || from.getZ() != to.getZ() || to.getY() > from.getY())) {
            Location back = from.clone();
            back.setYaw(to.getYaw());
            back.setPitch(to.getPitch());
            event.setTo(back);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (staff().isFrozen(event.getPlayer().getUniqueId())
                && event.getCause() != PlayerTeleportEvent.TeleportCause.PLUGIN
                && event.getCause() != PlayerTeleportEvent.TeleportCause.COMMAND) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onJailMove(PlayerMoveEvent event) {
        if (plugin.jail().isJailed(event.getPlayer().getUniqueId())) plugin.jail().keepInside(event.getPlayer());
    }

    @EventHandler(ignoreCancelled = true)
    public void onJailTeleport(PlayerTeleportEvent event) {
        var cause = event.getCause();
        if (plugin.jail().isJailed(event.getPlayer().getUniqueId())
                && cause != PlayerTeleportEvent.TeleportCause.PLUGIN
                && cause != PlayerTeleportEvent.TeleportCause.COMMAND) event.setCancelled(true);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Location jail = plugin.jail().location();
        if (jail != null && plugin.jail().isJailed(event.getPlayer().getUniqueId())) event.setRespawnLocation(jail);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (locked(event.getPlayer())) {
            event.setCancelled(true);
            return;
        }
        xray(event.getPlayer(), event.getBlock().getType());
    }

    private void xray(Player p, Material type) {
        int limit = plugin.getConfig().getInt("alerts.xray.blocks." + type.name(), 0);
        if (limit <= 0 || !plugin.getConfig().getBoolean("alerts.xray.enabled", true)
                || p.hasPermission("sysguard-exempt.alerts")) return;
        long window = plugin.getConfig().getLong("alerts.xray.window-seconds", 300) * 1000;
        long now = System.currentTimeMillis();
        long[] data = mining.computeIfAbsent(p.getUniqueId() + type.name(), k -> new long[]{now, 0});
        if (now - data[0] > window) {
            data[0] = now;
            data[1] = 0;
        }
        if (++data[1] % limit == 0) {
            plugin.notifyStaff("sysguard.alerts", "alert.xray", "player", p.getName(), "amount", data[1],
                    "block", type.name(), "time", Util.formatDuration(now - data[0]));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (locked(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (locked(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (locked(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player p && (locked(p) || staff().isVanished(p.getUniqueId()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player p && (locked(p) || staff().isGod(p.getUniqueId()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player p && locked(p)) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onFood(FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player p && locked(p)) event.setCancelled(true);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        Player p = event.getEntity();
        if (staff().onDuty(p) || plugin.jail().isJailed(p.getUniqueId())) {
            event.setKeepInventory(true);
            event.getDrops().clear();
            event.setKeepLevel(true);
            event.setDroppedExp(0);
        }
        if (staff().isVanished(p.getUniqueId())) event.deathMessage(null);
    }

    @EventHandler
    public void onAdvancement(PlayerAdvancementDoneEvent event) {
        if (staff().isVanished(event.getPlayer().getUniqueId())) event.message(null);
    }

    @EventHandler(ignoreCancelled = true)
    public void onTarget(EntityTargetEvent event) {
        if (event.getTarget() instanceof Player p && (staff().isVanished(p.getUniqueId()) || staff().onDuty(p))) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPing(PaperServerListPingEvent event) {
        int hidden = (int) Bukkit.getOnlinePlayers().stream()
                .filter(p -> staff().isVanished(p.getUniqueId())).count();
        if (hidden > 0) Compat.hideFromPing(event, staff()::isVanished, hidden);
    }

    // ---- Inventarios ----
    private boolean blocked(Player p, Inventory top) {
        Inventory inspected = INSPECTING.get(p.getUniqueId());
        boolean readOnly = inspected != null && inspected.equals(top) && !p.hasPermission("sysguard.invsee.modify");
        return readOnly || locked(p);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player p && blocked(p, event.getInventory())) event.setCancelled(true);
        else if (LiveInventory.isFiller(event.getView().getTopInventory(), event.getRawSlot())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player p && blocked(p, event.getInventory())) event.setCancelled(true);
        else for (int raw : event.getRawSlots()) if (LiveInventory.isFiller(event.getView().getTopInventory(), raw)) event.setCancelled(true);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        INSPECTING.remove(event.getPlayer().getUniqueId());
    }

    // ---- Prueba de CPS ----
    @EventHandler
    public void onSwing(PlayerAnimationEvent event) {
        int[] counter = CLICKS.get(event.getPlayer().getUniqueId());
        if (counter != null) counter[0]++;
    }
}
