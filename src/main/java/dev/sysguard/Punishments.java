package dev.sysguard;

import dev.sysguard.Database.Punishment;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public final class Punishments {
    public enum Type { BAN, IPBAN, MUTE, KICK, WARN, JAIL }

    /** Jugador objetivo, conectado o no. */
    public record Target(UUID uuid, String name, String ip, int weight) {}

    private final SysGuard plugin;
    private final Map<UUID, Punishment> mutes = new ConcurrentHashMap<>();

    public Punishments(SysGuard plugin) { this.plugin = plugin; }

    public static int weight(Player p) {
        if (p.hasPermission("sysguard-exempt.punish")) return 1000;
        int max = 0;
        for (var info : p.getEffectivePermissions()) {
            String perm = info.getPermission();
            if (info.getValue() && perm.startsWith("sysguard.weight.")) {
                try {
                    max = Math.max(max, Integer.parseInt(perm.substring("sysguard.weight.".length())));
                } catch (NumberFormatException ignored) {
                    // permiso mal escrito
                }
            }
        }
        return max;
    }

    public boolean canAffect(int actor, int target) {
        return Util.canAffect(actor, target, plugin.getConfig().getBoolean("weights.equal-can-affect", true));
    }

    /** Peso de quien ejecuta; la consola está por encima de todos. */
    public static int senderWeight(CommandSender sender) {
        return sender instanceof Player p ? Math.min(weight(p), 999) : Integer.MAX_VALUE;
    }

    public static String ip(Player p) {
        var address = p.getAddress();
        return address == null || address.getAddress() == null ? "" : address.getAddress().getHostAddress();
    }

    public static Target target(Player p) {
        return new Target(p.getUniqueId(), p.getName(), ip(p), weight(p));
    }

    /** Busca un jugador conectado o registrado; avisa al remitente si no existe. */
    public void resolve(CommandSender sender, String name, Consumer<Target> consumer) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            consumer.accept(target(online));
            return;
        }
        plugin.then(plugin.db().playerByName(name), data -> {
            if (data != null) {
                consumer.accept(new Target(data.uuid(), data.name(), data.ip(), data.weight()));
                return;
            }
            var cached = Bukkit.getOfflinePlayerIfCached(name);
            if (cached != null) consumer.accept(new Target(cached.getUniqueId(), name, "", 0));
            else plugin.lang().send(sender, "error.unknown-player", "player", name);
        });
    }

    public boolean canTarget(CommandSender sender, Target target) {
        if (!(sender instanceof Player actor)) return true;
        if (actor.getUniqueId().equals(target.uuid())) {
            plugin.lang().send(sender, "error.self");
            return false;
        }
        if (!canAffect(Math.min(weight(actor), 999), target.weight())) {
            plugin.lang().send(sender, "error.hierarchy", "player", target.name());
            return false;
        }
        return true;
    }

    public static boolean isTimed(Type type) {
        return type != Type.KICK && type != Type.WARN;
    }

    public static String permission(Type type, long duration) {
        if (type == Type.BAN && duration > 0) return "sysguard.tempban";
        if (type == Type.MUTE && duration > 0) return "sysguard.tempmute";
        return "sysguard." + type.name().toLowerCase(Locale.ROOT);
    }

    /** duration en ms; 0 = permanente. */
    public void issue(CommandSender sender, Target target, Type type, long duration, String reason) {
        if (!sender.hasPermission(permission(type, duration))) {
            plugin.lang().send(sender, "error.no-permission");
            return;
        }
        boolean timed = isTimed(type);
        if (timed && duration == 0 && !sender.hasPermission("sysguard.punish.permanent")) {
            plugin.lang().send(sender, "error.no-permanent");
            return;
        }
        if (!canTarget(sender, target)) return;
        if (type == Type.JAIL && plugin.jail().location() == null) {
            plugin.lang().send(sender, "jail.not-set");
            return;
        }
        if (type == Type.IPBAN && target.ip().isEmpty()) {
            plugin.lang().send(sender, "error.no-ip", "player", target.name());
            return;
        }
        if (type == Type.KICK && Bukkit.getPlayer(target.uuid()) == null) {
            plugin.lang().send(sender, "error.offline", "player", target.name());
            return;
        }
        if (type == Type.IPBAN && sender instanceof Player) {
            plugin.then(plugin.db().playersByIp(target.ip()), sharing -> {
                for (var other : sharing) {
                    Player online = Bukkit.getPlayer(other.uuid());
                    int weight = online != null ? weight(online) : other.weight();
                    if (!other.uuid().equals(target.uuid())
                            && !canTarget(sender, new Target(other.uuid(), other.name(), other.ip(), weight))) return;
                }
                store(sender, target, type, duration, reason);
            });
            return;
        }
        store(sender, target, type, duration, reason);
    }

    private void store(CommandSender sender, Target target, Type type, long duration, String reason) {
        boolean timed = isTimed(type);
        String staffName = SysGuard.nameOf(sender);
        String text = reason == null || reason.isBlank() ? plugin.lang().raw("no-reason") : reason.trim();
        long expires = timed && duration > 0 ? System.currentTimeMillis() + duration : 0;
        boolean active = type != Type.KICK;
        String storedIp = type == Type.IPBAN ? target.ip() : "";

        CompletableFuture<?> before = switch (type) {
            case BAN, IPBAN -> plugin.db().deactivate(target.uuid(), staffName, "BAN", "IPBAN");
            case MUTE -> plugin.db().deactivate(target.uuid(), staffName, "MUTE");
            case JAIL -> plugin.db().unjail(target.uuid(), staffName);
            default -> CompletableFuture.completedFuture(null);
        };
        plugin.then(before.thenCompose(x -> plugin.db().addPunishment(type.name(), target.uuid(), target.name(),
                storedIp, staffName, text, expires, active)), id -> {
            Punishment p = new Punishment(id, type.name(), target.uuid(), target.name(), storedIp, staffName, text,
                    System.currentTimeMillis(), expires, active, null);
            apply(p);
            announce(p, duration);
            if (type == Type.WARN) escalate(target);
        });
    }

    private void apply(Punishment p) {
        Player online = Bukkit.getPlayer(p.target());
        switch (Type.valueOf(p.type())) {
            case BAN, KICK -> {
                if (online != null) online.kick(screen(p));
            }
            case IPBAN -> {
                for (Player other : Bukkit.getOnlinePlayers()) {
                    if (ip(other).equals(p.ip()) && (other.equals(online) || !other.hasPermission("sysguard.staff"))) {
                        other.kick(screen(p));
                    }
                }
            }
            case MUTE -> {
                mutes.put(p.target(), p);
                if (online != null) tell(online, "notice.muted", p);
            }
            case JAIL -> {
                if (online != null) plugin.jail().sentence(p.target(), p);
            }
            case WARN -> {
                if (online != null) {
                    tell(online, "notice.warned", p);
                    Compat.sound(plugin, online, "warn");
                } else {
                    plugin.offline().warnLater(p);
                }
            }
        }
    }

    /** Valores disponibles en los avisos al sancionado. */
    private Object[] details(Punishment p) {
        return new Object[]{"player", p.targetName(), "reason", p.reason(), "staff", p.staffName(), "id", p.id(),
                "duration", remaining(p), "date", plugin.lang().date(p.created()),
                "expires", p.expires() == 0 ? plugin.lang().raw("permanent") : plugin.lang().date(p.expires())};
    }

    /** Pantalla de desconexión (ban o expulsión). */
    public Component screen(Punishment p) {
        String key = switch (p.type()) {
            case "KICK" -> "notice.kick";
            case "IPBAN" -> "notice.ipban";
            default -> p.expires() == 0 ? "notice.ban-permanent" : "notice.ban-temporary";
        };
        return plugin.lang().block(key, details(p));
    }

    /** Aviso en el chat: "notice.muted", "notice.mute-blocked" o "notice.warned". */
    public void tell(Player player, String key, Punishment p) {
        player.sendMessage(plugin.lang().block(key, details(p)));
    }

    private void tellUnmuted(UUID target) {
        Player online = Bukkit.getPlayer(target);
        if (online != null) online.sendMessage(plugin.lang().block("notice.unmuted"));
    }

    public String remaining(Punishment p) {
        return p.expires() == 0 ? plugin.lang().raw("permanent")
                : Util.formatDuration(p.expires() - System.currentTimeMillis());
    }

    private void announce(Punishment p, long duration) {
        String type = p.type().toLowerCase(Locale.ROOT);
        var message = plugin.lang().prefixed("broadcast." + type, "player", p.targetName(), "staff", p.staffName(),
                "reason", p.reason(), "duration", plugin.lang().duration(duration), "id", p.id());
        boolean everyone = plugin.getConfig().getBoolean("punishments.broadcast." + type);
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (everyone || viewer.hasPermission("sysguard.staff")) viewer.sendMessage(message);
        }
        Bukkit.getConsoleSender().sendMessage(message);
        plugin.audit(p.staffName(), p.type() + " #" + p.id() + " " + p.targetName() + " ("
                + plugin.lang().duration(duration) + "): " + p.reason());
    }

    /** Ejecuta las acciones configuradas al acumular advertencias. */
    private void escalate(Target target) {
        plugin.then(plugin.db().history(target.uuid()), history -> {
            long warns = history.stream().filter(p -> p.type().equals("WARN") && p.isActive()).count();
            String command = plugin.getConfig().getString("punishments.warn-actions." + warns);
            if (command != null && !command.isBlank()) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command.replace("{player}", target.name()));
            }
        });
    }

    /** Levanta un ban o mute por jugador. */
    public void pardon(CommandSender sender, Target target, boolean mute) {
        if (!canTarget(sender, target)) return;
        String staffName = SysGuard.nameOf(sender);
        String[] types = mute ? new String[]{"MUTE"} : new String[]{"BAN", "IPBAN"};
        plugin.then(plugin.db().deactivate(target.uuid(), staffName, types), count -> {
            if (count == 0) {
                plugin.lang().send(sender, mute ? "error.not-muted" : "error.not-banned", "player", target.name());
                return;
            }
            if (mute) {
                mutes.remove(target.uuid());
                tellUnmuted(target.uuid());
            }
            plugin.notifyStaff("sysguard.staff", mute ? "broadcast.unmute" : "broadcast.unban",
                    "player", target.name(), "staff", staffName);
            plugin.audit(staffName, (mute ? "UNMUTE " : "UNBAN ") + target.name());
        });
    }

    public void unjail(CommandSender sender, Target target) {
        if (!canTarget(sender, target)) return;
        String staffName = SysGuard.nameOf(sender);
        plugin.then(plugin.db().unjail(target.uuid(), staffName), count -> {
            if (count == 0) {
                plugin.lang().send(sender, "jail.not-jailed", "player", target.name());
                return;
            }
            plugin.jail().release(target.uuid());
            plugin.notifyStaff("sysguard.staff", "broadcast.unjail", "player", target.name(), "staff", staffName);
            plugin.audit(staffName, "UNJAIL " + target.name());
        });
    }

    public void pardonIp(CommandSender sender, String ip) {
        plugin.then(plugin.db().deactivateIp(ip, SysGuard.nameOf(sender)), count -> {
            plugin.lang().send(sender, count > 0 ? "punish.ip-pardoned" : "error.ip-not-banned");
            if (count > 0) plugin.audit(SysGuard.nameOf(sender), "UNBAN-IP " + ip);
        });
    }

    public void revoke(CommandSender sender, long id) {
        plugin.then(plugin.db().punishmentById(id), p -> {
            if (p == null || !p.isActive()) {
                plugin.lang().send(sender, "error.not-found", "id", id);
                return;
            }
            String needed = switch (p.type()) {
                case "BAN", "IPBAN" -> "sysguard.unban";
                case "MUTE" -> "sysguard.unmute";
                case "JAIL" -> "sysguard.unjail";
                default -> "sysguard.unwarn";
            };
            if (!sender.hasPermission(needed)) {
                plugin.lang().send(sender, "error.no-permission");
                return;
            }
            plugin.then(plugin.db().playerById(p.target()), data -> {
                Player online = Bukkit.getPlayer(p.target());
                int weight = online != null ? weight(online) : data == null ? 0 : data.weight();
                if (canTarget(sender, new Target(p.target(), p.targetName(), p.ip(), weight))) remove(sender, p);
            });
        });
    }

    private void remove(CommandSender sender, Punishment p) {
        long id = p.id();
        plugin.then(plugin.db().deactivateId(id, SysGuard.nameOf(sender)), count -> {
            if (p.type().equals("MUTE")) {
                cacheMute(p.target());
                tellUnmuted(p.target());
            }
            if (p.type().equals("JAIL")) plugin.jail().release(p.target());
            plugin.lang().send(sender, "punish.revoked", "id", id, "player", p.targetName());
            plugin.audit(SysGuard.nameOf(sender), "REVOKE #" + id + " " + p.targetName());
        });
    }

    public void cacheMute(UUID uuid) {
        plugin.db().activeMute(uuid).thenAccept(p -> putMute(uuid, p));
    }

    public void putMute(UUID uuid, Punishment p) {
        if (p == null) mutes.remove(uuid);
        else mutes.put(uuid, p);
    }

    public Punishment mute(UUID uuid) {
        Punishment p = mutes.get(uuid);
        if (p != null && !p.isActive()) {
            mutes.remove(uuid);
            return null;
        }
        return p;
    }
}
