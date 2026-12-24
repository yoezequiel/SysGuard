package dev.sysguard;

import dev.sysguard.Database.Punishment;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.BroadcastMessageEvent;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Chat: mutes, silencio global, modo lento, filtro, staffchat, espías y entradas desde menús. */
public final class ChatListener implements Listener {
    private final SysGuard plugin;
    private final Map<UUID, Consumer<String>> prompts = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastMessage = new ConcurrentHashMap<>();
    private final Map<UUID, String> lastText = new ConcurrentHashMap<>();
    private final Set<UUID> staffChat = ConcurrentHashMap.newKeySet();
    private final Set<UUID> commandSpy = ConcurrentHashMap.newKeySet();
    private final Set<UUID> socialSpy = ConcurrentHashMap.newKeySet();
    private volatile boolean muted;
    private volatile int slow = -1;
    /** Peso de quien activó el silencio global y el modo lento: no afectan a rangos superiores. */
    private volatile int mutedBy;
    private volatile int slowBy = Integer.MAX_VALUE;

    public ChatListener(SysGuard plugin) { this.plugin = plugin; }

    public boolean muted() { return muted; }
    public int slow() { return slow >= 0 ? slow : plugin.getConfig().getInt("chat.slowmode-seconds", 0); }

    /** Un silencio o modo lento puesto por un rango superior no se puede cambiar. */
    private boolean outranked(CommandSender sender, int owner) {
        if (!(sender instanceof Player) || plugin.punishments().canAffect(Punishments.senderWeight(sender), owner)) {
            return false;
        }
        plugin.lang().send(sender, "error.hierarchy-chat");
        return true;
    }

    public void setMuted(CommandSender sender, boolean value) {
        if (muted && outranked(sender, mutedBy)) return;
        String staff = SysGuard.nameOf(sender);
        muted = value;
        mutedBy = Punishments.senderWeight(sender);
        Bukkit.broadcast(plugin.lang().prefixed(value ? "chat.muted" : "chat.unmuted", "staff", staff));
        plugin.audit(staff, value ? "CHAT MUTE" : "CHAT UNMUTE");
    }

    public void setSlow(CommandSender sender, int seconds) {
        if (slow > 0 && outranked(sender, slowBy)) return;
        String staff = SysGuard.nameOf(sender);
        slow = Math.max(0, Math.min(seconds, 600));
        slowBy = Punishments.senderWeight(sender);
        Bukkit.broadcast(plugin.lang().prefixed("chat.slow", "staff", staff, "seconds", slow));
        plugin.audit(staff, "CHAT SLOW " + slow);
    }

    public void clear(CommandSender sender) {
        String staff = SysGuard.nameOf(sender);
        int weight = Punishments.senderWeight(sender);
        Component blank = Component.text(" ");
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasPermission("sysguard.chat.bypass") || plugin.jail().isJailed(p.getUniqueId())
                    || (p != sender && !plugin.punishments().canAffect(weight, Punishments.weight(p)))) continue;
            for (int i = 0; i < 100; i++) p.sendMessage(blank);
        }
        Bukkit.broadcast(plugin.lang().prefixed("chat.cleared", "staff", staff));
        plugin.audit(staff, "CHAT CLEAR");
    }

    /** Pide texto por el chat (usado por los menús). */
    public void prompt(Player p, String key, Consumer<String> consumer) {
        p.closeInventory();
        plugin.lang().send(p, key);
        plugin.lang().send(p, "prompt.cancel-hint");
        prompts.put(p.getUniqueId(), consumer);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (prompts.remove(p.getUniqueId(), consumer)) plugin.lang().send(p, "prompt.expired");
        }, 20L * 45);
    }

    public void toggleStaffChat(Player p) {
        boolean on = !staffChat.remove(p.getUniqueId());
        if (on) staffChat.add(p.getUniqueId());
        plugin.lang().send(p, on ? "staffchat.on" : "staffchat.off");
    }

    public void staffMessage(String sender, String message) {
        Component out = plugin.lang().text("staffchat.format", "player", sender, "message", message);
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasPermission("sysguard.staffchat") && !plugin.jail().isJailed(p.getUniqueId())) p.sendMessage(out);
        }
        Bukkit.getConsoleSender().sendMessage(out);
    }

    public void toggleSpy(Player p, boolean social) {
        Set<UUID> set = social ? socialSpy : commandSpy;
        boolean on = !set.remove(p.getUniqueId());
        if (on) set.add(p.getUniqueId());
        plugin.lang().send(p, (social ? "spy.social-" : "spy.command-") + (on ? "on" : "off"));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        Player p = event.getPlayer();
        UUID id = p.getUniqueId();
        String text = PlainTextComponentSerializer.plainText().serialize(event.message());
        if (plugin.jail().isJailed(id)) {
            event.setCancelled(true);
            plugin.lang().send(p, "jail.blocked");
            return;
        }

        Consumer<String> prompt = prompts.remove(id);
        if (prompt != null) {
            event.setCancelled(true);
            plugin.sync(() -> {
                String word = text.trim();
                if (word.equalsIgnoreCase("cancel") || word.equalsIgnoreCase("cancelar")) {
                    plugin.lang().send(p, "prompt.cancelled");
                } else {
                    prompt.accept(word);
                }
            });
            return;
        }
        String prefix = plugin.getConfig().getString("staffchat.prefix", "#");
        boolean prefixed = prefix != null && !prefix.isEmpty() && text.startsWith(prefix)
                && text.length() > prefix.length();
        if ((staffChat.contains(id) || prefixed) && p.hasPermission("sysguard.staffchat")) {
            event.setCancelled(true);
            staffMessage(p.getName(), prefixed ? text.substring(prefix.length()).trim() : text);
            return;
        }
        if (plugin.staff().isFrozen(id)) {
            event.setCancelled(true);
            plugin.lang().send(p, "freeze.chat-sent");
            staffMessage(p.getName() + " [Freeze]", text);
            return;
        }
        Punishment mute = plugin.punishments().mute(id);
        if (mute != null) {
            event.setCancelled(true);
            plugin.punishments().tell(p, "notice.mute-blocked", mute);
            return;
        }
        if (p.hasPermission("sysguard.chat.bypass")) return;
        int weight = Punishments.weight(p);
        if (muted && plugin.punishments().canAffect(mutedBy, weight)) {
            event.setCancelled(true);
            plugin.lang().send(p, "chat.is-muted");
            return;
        }
        long now = System.currentTimeMillis();
        long wait = lastMessage.getOrDefault(id, 0L) + slow() * 1000L - now;
        if (wait > 0 && plugin.punishments().canAffect(slowBy, weight)) {
            event.setCancelled(true);
            plugin.lang().send(p, "chat.wait", "time", Util.formatDuration(wait));
            return;
        }
        String normalized = text.toLowerCase(Locale.ROOT).trim();
        if (plugin.getConfig().getBoolean("chat.block-repeated", true) && normalized.equals(lastText.get(id))) {
            event.setCancelled(true);
            plugin.lang().send(p, "chat.repeated");
            return;
        }
        for (String word : plugin.getConfig().getStringList("chat.blocked-words")) {
            if (word.isBlank()) continue;
            if (Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])" + Pattern.quote(word) + "(?![\\p{L}\\p{N}])")
                    .matcher(text).find()) {
                event.setCancelled(true);
                plugin.lang().send(p, "chat.blocked");
                plugin.sync(() -> plugin.notifyStaff("sysguard.alerts", "alert.filter",
                        "player", p.getName(), "message", text));
                return;
            }
        }
        lastMessage.put(id, now);
        lastText.put(id, normalized);
    }

    /** Los presos no leen el chat. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onViewers(AsyncChatEvent event) {
        event.viewers().removeIf(v -> v instanceof Player p && plugin.jail().isJailed(p.getUniqueId()));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBroadcast(BroadcastMessageEvent event) {
        event.getRecipients().removeIf(v -> v instanceof Player p && plugin.jail().isJailed(p.getUniqueId()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onJailedCommand(PlayerCommandPreprocessEvent event) {
        Player p = event.getPlayer();
        String[] parts = event.getMessage().substring(1).split(" ", 3);
        String label = parts[0].toLowerCase(Locale.ROOT);
        label = label.substring(label.indexOf(':') + 1);
        if (plugin.jail().isJailed(p.getUniqueId())) {
            if (!contains(plugin.getConfig().getStringList("jail.allowed-commands"), label)) {
                event.setCancelled(true);
                plugin.lang().send(p, "jail.blocked");
            }
            return;
        }
        // Tampoco reciben mensajes privados.
        if (parts.length > 1 && contains(plugin.getConfig().getStringList("chat.private-commands"), label)) {
            Player target = Bukkit.getPlayerExact(parts[1]);
            if (target != null && plugin.jail().isJailed(target.getUniqueId())) {
                event.setCancelled(true);
                plugin.lang().send(p, "jail.cannot-message", "player", target.getName());
            }
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player p = event.getPlayer();
        String line = event.getMessage().substring(1);
        String label = line.split(" ", 2)[0].toLowerCase(Locale.ROOT);
        label = label.substring(label.indexOf(':') + 1); // evita saltarse reglas con "minecraft:msg"

        if (plugin.staff().isFrozen(p.getUniqueId())
                && !contains(plugin.getConfig().getStringList("freeze.allowed-commands"), label)) {
            event.setCancelled(true);
            plugin.lang().send(p, "freeze.blocked");
            return;
        }
        boolean social = contains(plugin.getConfig().getStringList("chat.private-commands"), label);
        Punishment mute = plugin.punishments().mute(p.getUniqueId());
        if (mute != null && (social || contains(plugin.getConfig().getStringList("chat.muted-commands"), label))) {
            event.setCancelled(true);
            plugin.punishments().tell(p, "notice.mute-blocked", mute);
            return;
        }
        // No se espían comandos de autenticación (contraseñas).
        if (contains(plugin.getConfig().getStringList("spy.ignored-commands"), label)
                || p.hasPermission("sysguard-exempt.spy")) return;
        spy(commandSpy, p, "spy.command-format", line);
        if (social) spy(socialSpy, p, "spy.social-format", line);
    }

    private void spy(Set<UUID> set, Player source, String key, String line) {
        for (UUID id : set) {
            Player viewer = Bukkit.getPlayer(id);
            if (viewer != null && !viewer.equals(source)) {
                viewer.sendMessage(plugin.lang().text(key, "player", source.getName(), "command", line));
            }
        }
    }

    private static boolean contains(List<String> list, String label) {
        return list.stream().anyMatch(s -> s.equalsIgnoreCase(label));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        prompts.remove(id);
        lastText.remove(id);
        staffChat.remove(id);
        commandSpy.remove(id);
        socialSpy.remove(id);
    }
}
