package dev.sysguard;

import dev.sysguard.Database.Report;
import dev.sysguard.Punishments.Type;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public final class Commands implements TabExecutor {
    private enum Duration { NONE, OPTIONAL, REQUIRED }

    private final SysGuard plugin;
    private final Map<UUID, Long> reportCooldown = new ConcurrentHashMap<>();

    public Commands(SysGuard plugin) { this.plugin = plugin; }

    public void register() {
        for (String name : plugin.getDescription().getCommands().keySet()) {
            PluginCommand command = plugin.getCommand(name);
            if (command != null) {
                command.setExecutor(this);
                command.setTabCompleter(this);
            }
        }
    }

    private Lang lang() { return plugin.lang(); }

    private Player player(CommandSender sender) {
        if (sender instanceof Player p) return p;
        lang().send(sender, "error.players-only");
        return null;
    }

    private Player online(CommandSender sender, String name) {
        Player p = visible(sender, name);
        if (p == null) lang().send(sender, "error.offline", "player", name);
        return p;
    }

    /** Conectado y visible para quien ejecuta: un vanish oculto cuenta como desconectado. */
    private Player visible(CommandSender sender, String name) {
        Player p = Bukkit.getPlayerExact(name);
        return p == null || (sender instanceof Player s && !s.canSee(p)) ? null : p;
    }

    /** Para lo que también funciona con jugadores desconectados. */
    private void either(CommandSender sender, String name, Consumer<Player> online,
                        Consumer<Punishments.Target> offline) {
        Player p = visible(sender, name);
        if (p != null) online.accept(p);
        else plugin.punishments().resolve(sender, name, offline);
    }

    private boolean can(CommandSender sender, String permission) {
        if (sender.hasPermission(permission)) return true;
        lang().send(sender, "error.no-permission");
        return false;
    }

    private void usage(CommandSender sender, String command) { lang().send(sender, "usage." + command); }

    /** Jerarquía para acciones sobre jugadores conectados. */
    private boolean allowedOn(CommandSender sender, Player target) {
        return plugin.punishments().canTarget(sender, Punishments.target(target));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (!name.equals("sysguard") && plugin.getConfig().getStringList("disabled-commands").contains(name)) {
            lang().send(sender, "error.disabled");
            return true;
        }
        switch (name) {
            case "sysguard" -> root(sender, args);
            case "staffmode" -> {
                Player p = player(sender);
                if (p != null) plugin.staff().toggleDuty(p);
            }
            case "vanish" -> {
                Player p = args.length == 0 ? player(sender)
                        : can(sender, "sysguard.vanish.others") ? online(sender, args[0]) : null;
                if (p != null && (p == sender || allowedOn(sender, p))) {
                    plugin.staff().setVanished(p, !plugin.staff().isVanished(p.getUniqueId()));
                }
            }
            case "freeze" -> {
                if (args.length < 1) usage(sender, name);
                else {
                    either(sender, args[0], t -> {
                        if (allowedOn(sender, t)) {
                            plugin.staff().setFrozen(sender, t, !plugin.staff().isFrozen(t.getUniqueId()));
                        }
                    }, t -> plugin.offline().toggleFreeze(sender, t));
                }
            }
            case "staffchat" -> {
                if (args.length > 0) plugin.chat().staffMessage(SysGuard.nameOf(sender), Util.join(args, 0));
                else {
                    Player p = player(sender);
                    if (p != null) plugin.chat().toggleStaffChat(p);
                }
            }
            case "ban" -> punish(sender, name, args, Type.BAN, Duration.OPTIONAL);
            case "tempban" -> punish(sender, name, args, Type.BAN, Duration.REQUIRED);
            case "ipban" -> punish(sender, name, args, Type.IPBAN, Duration.OPTIONAL);
            case "mute" -> punish(sender, name, args, Type.MUTE, Duration.OPTIONAL);
            case "tempmute" -> punish(sender, name, args, Type.MUTE, Duration.REQUIRED);
            case "kick" -> punish(sender, name, args, Type.KICK, Duration.NONE);
            case "warn" -> punish(sender, name, args, Type.WARN, Duration.NONE);
            case "unban" -> {
                if (args.length < 1) usage(sender, name);
                else if (args[0].contains(".") || args[0].contains(":")) plugin.punishments().pardonIp(sender, args[0]);
                else plugin.punishments().resolve(sender, args[0], t -> plugin.punishments().pardon(sender, t, false));
            }
            case "unmute" -> {
                if (args.length < 1) usage(sender, name);
                else plugin.punishments().resolve(sender, args[0], t -> plugin.punishments().pardon(sender, t, true));
            }
            case "jail" -> punish(sender, name, args, Type.JAIL, Duration.OPTIONAL);
            case "unjail" -> {
                if (args.length < 1) usage(sender, name);
                else plugin.punishments().resolve(sender, args[0], t -> plugin.punishments().unjail(sender, t));
            }
            case "setjail" -> {
                Player p = player(sender);
                if (p != null && plugin.jail().setLocation(p.getLocation())) {
                    lang().send(p, "jail.set");
                    plugin.audit(p.getName(), "SETJAIL");
                }
            }
            case "deljail" -> {
                if (plugin.jail().setLocation(null)) {
                    lang().send(sender, "jail.removed");
                    plugin.audit(SysGuard.nameOf(sender), "DELJAIL");
                }
            }
            case "unwarn" -> {
                long id = args.length > 0 ? number(args[0]) : -1;
                if (id < 0) usage(sender, name);
                else plugin.punishments().revoke(sender, id);
            }
            case "punish" -> {
                Player p = player(sender);
                if (p == null) break;
                if (args.length < 1) plugin.menus().players(p);
                else plugin.punishments().resolve(p, args[0], t -> plugin.menus().punish(p, t.name()));
            }
            case "history" -> history(sender, args);
            case "report" -> report(sender, args);
            case "reports" -> reports(sender, args);
            case "helpop" -> {
                if (args.length < 1) usage(sender, name);
                else {
                    plugin.notifyStaff("sysguard.staff", "helpop.staff", "player", SysGuard.nameOf(sender),
                            "message", Util.join(args, 0));
                    lang().send(sender, "helpop.sent");
                }
            }
            case "note" -> note(sender, args);
            case "invsee", "endersee" -> inspect(sender, name, args);
            case "clearinv" -> {
                if (args.length < 1) usage(sender, name);
                else either(sender, args[0], t -> {
                    if (!allowedOn(sender, t)) return;
                    if (plugin.staff().onDuty(t) || plugin.jail().isJailed(t.getUniqueId())) {
                        lang().send(sender, "error.on-duty", "player", t.getName());
                        return;
                    }
                    t.getInventory().clear();
                    lang().send(sender, "player.cleared", "player", t.getName());
                    plugin.audit(SysGuard.nameOf(sender), "CLEARINV " + t.getName());
                }, t -> plugin.offline().queue(sender, t, "clearinv", ""));
            }
            case "alts" -> {
                if (args.length < 1) usage(sender, name);
                else plugin.punishments().resolve(sender, args[0], t -> plugin.then(plugin.db().alts(t.uuid()), alts ->
                        lang().send(sender, alts.isEmpty() ? "alts.none" : "alts.list", "player", t.name(), "alts",
                                String.join(", ", alts.stream().map(Database.PlayerData::name).toArray(String[]::new)))));
            }
            case "whois" -> {
                if (args.length < 1) usage(sender, name);
                else plugin.punishments().resolve(sender, args[0], t -> plugin.then(plugin.db().playerById(t.uuid()),
                        data -> lang().lines("whois", "player", t.name(), "uuid", t.uuid(),
                                "ip", sender.hasPermission("sysguard.ip") ? t.ip() : "-",
                                "first", data == null ? "-" : lang().date(data.firstSeen()),
                                "last", data == null ? "-" : lang().date(data.lastSeen())
                        ).forEach(sender::sendMessage)));
            }
            case "chat" -> chat(sender, args);
            case "spy" -> {
                Player p = player(sender);
                if (p == null) break;
                if (args.length < 1) usage(sender, name);
                else plugin.chat().toggleSpy(p, args[0].equalsIgnoreCase("social"));
            }
            case "stafflist" -> {
                List<String> names = new ArrayList<>();
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (p.hasPermission("sysguard.staff") && !(sender instanceof Player s && !s.canSee(p))) {
                        names.add(p.getName());
                    }
                }
                lang().send(sender, "stafflist", "count", names.size(), "staff", String.join(", ", names));
            }
            case "cps" -> cps(sender, args);
            case "offline" -> offlineList(sender, args);
            case "pending" -> pending(sender, args);
            case "stp", "shere" -> {
                Player p = player(sender);
                if (p == null) break;
                if (args.length < 1) usage(sender, name);
                else {
                    boolean go = name.equals("stp");
                    either(sender, args[0], t -> {
                        if (go) p.teleport(t);
                        else if (allowedOn(p, t)) t.teleport(p);
                        else return;
                        lang().send(p, go ? "teleport.to" : "teleport.here", "player", t.getName());
                        plugin.audit(p.getName(), name.toUpperCase(Locale.ROOT) + " " + t.getName());
                    }, t -> {
                        if (go) plugin.offline().teleport(p, t);
                        else plugin.offline().queue(p, t, "bring", OfflineService.encode(p.getLocation()));
                    });
                }
            }
            case "gm" -> gamemode(sender, args);
            case "fly", "heal", "feed", "god" -> utility(sender, name, args);
            case "speed" -> {
                Player p = player(sender);
                if (p == null) break;
                long value = args.length > 0 ? number(args[0]) : -1;
                if (value < 1 || value > 10) usage(sender, name);
                else {
                    if (p.isFlying()) p.setFlySpeed(value / 10f);
                    else p.setWalkSpeed(Math.min(1f, 0.2f + (value - 1) * 0.08f));
                    lang().send(p, "player.speed", "value", value);
                }
            }
            case "broadcast" -> {
                if (args.length < 1) usage(sender, name);
                else {
                    Bukkit.broadcast(lang().text("broadcast.message", "message", Util.join(args, 0),
                            "staff", SysGuard.nameOf(sender)));
                    plugin.audit(SysGuard.nameOf(sender), "BROADCAST " + Util.join(args, 0));
                }
            }
            default -> { }
        }
        return true;
    }

    private static long number(String text) {
        try {
            return Long.parseLong(text.replace("#", ""));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void root(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "", "menu" -> {
                if (sender instanceof Player p) plugin.menus().main(p);
                else lang().lines("help").forEach(sender::sendMessage);
            }
            case "reload" -> {
                if (!can(sender, "sysguard.admin")) return;
                plugin.reloadAll();
                lang().send(sender, "reloaded");
            }
            case "lang" -> {
                if (!can(sender, "sysguard.admin")) return;
                if (args.length < 2 || !args[1].matches("(?i)es|en")) {
                    usage(sender, "lang");
                    return;
                }
                plugin.getConfig().set("language", args[1].toLowerCase(Locale.ROOT));
                plugin.saveConfig();
                lang().load();
                lang().send(sender, "language-changed");
            }
            case "maintenance" -> {
                if (!can(sender, "sysguard.admin")) return;
                boolean on = args.length > 1 ? args[1].equalsIgnoreCase("on")
                        : !plugin.getConfig().getBoolean("maintenance.enabled");
                plugin.getConfig().set("maintenance.enabled", on);
                plugin.saveConfig();
                if (on) {
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (!p.hasPermission("sysguard.staff") && !p.isOp()) {
                            p.kick(lang().block("notice.maintenance"));
                        }
                    }
                }
                plugin.notifyStaff("sysguard.staff", on ? "maintenance.on" : "maintenance.off",
                        "staff", SysGuard.nameOf(sender));
                plugin.audit(SysGuard.nameOf(sender), "MAINTENANCE " + on);
            }
            case "restore" -> restore(sender, args);
            default -> lang().lines("help").forEach(sender::sendMessage);
        }
    }

    /** /sg restore <jugador> lista las copias; con número, repone esa. */
    private void restore(CommandSender sender, String[] args) {
        if (!can(sender, "sysguard.admin")) return;
        if (args.length < 2) {
            usage(sender, "restore");
            return;
        }
        either(sender, args[1], t -> {
            if (t == sender || allowedOn(sender, t)) restore(sender, args, t.getUniqueId(), t.getName(), t);
        }, t -> {
            if (plugin.punishments().canTarget(sender, t)) restore(sender, args, t.uuid(), t.name(), null);
        });
    }

    /** t es null si el jugador está desconectado: la copia se repone cuando vuelva. */
    private void restore(CommandSender sender, String[] args, UUID id, String player, Player t) {
        var backups = plugin.staff().backups(id);
        if (backups.isEmpty()) {
            lang().send(sender, "restore.none", "player", player);
            return;
        }
        if (args.length < 3) {
            lang().send(sender, "restore.header", "player", player);
            for (int i = 0; i < backups.size(); i++) {
                String name = backups.get(i).getName();
                long time = Long.parseLong(name.substring(name.lastIndexOf('-') + 1, name.length() - 4));
                sender.sendMessage(lang().text("restore.line", "number", i + 1, "date", lang().date(time)));
            }
            return;
        }
        long n = number(args[2]);
        if (n < 1 || n > backups.size()) {
            usage(sender, "restore");
        } else if (t == null) {
            plugin.offline().queue(sender, new Punishments.Target(id, player, "", 0), "restore",
                    backups.get((int) n - 1).getName());
        } else if (plugin.staff().onDuty(t) || plugin.jail().isJailed(id)) {
            lang().send(sender, "error.on-duty", "player", player);
        } else if (plugin.staff().restoreBackup(t, backups.get((int) n - 1))) {
            lang().send(sender, "restore.done", "player", player, "number", n);
            plugin.audit(SysGuard.nameOf(sender), "RESTORE " + player + " #" + n);
        } else {
            lang().send(sender, "restore.failed");
        }
    }

    private void punish(CommandSender sender, String command, String[] args, Type type, Duration mode) {
        if (args.length < 1) {
            usage(sender, command);
            return;
        }
        long duration = 0;
        int from = 1;
        if (mode != Duration.NONE && args.length > 1) {
            long parsed = Util.parseDuration(args[1]);
            if (parsed >= 0) {
                duration = parsed;
                from = 2;
            }
        }
        if (mode == Duration.REQUIRED && duration <= 0) {
            usage(sender, command);
            return;
        }
        long time = duration;
        String reason = Util.join(args, from);
        plugin.punishments().resolve(sender, args[0], t -> plugin.punishments().issue(sender, t, type, time, reason));
    }

    private void inspect(CommandSender sender, String name, String[] args) {
        Player p = player(sender);
        if (p == null) return;
        if (args.length < 1) {
            usage(sender, name);
            return;
        }
        either(sender, args[0], t -> {
            if (!allowedOn(p, t)) return;
            org.bukkit.inventory.Inventory inventory;
            if (name.equals("invsee")) inventory = LiveInventory.open(plugin, p, t); // con armadura y segunda mano
            else {
                inventory = t.getEnderChest();
                p.openInventory(inventory);
            }
            StaffListener.INSPECTING.put(p.getUniqueId(), inventory);
            plugin.audit(p.getName(), name.toUpperCase(Locale.ROOT) + " " + t.getName());
        }, t -> plugin.offline().inspect(p, t, name.equals("endersee")));
    }

    private void offlineList(CommandSender sender, String[] args) {
        if (sender instanceof Player p) {
            plugin.menus().offline(p);
            return;
        }
        int page = (int) Math.max(1, Math.min(args.length > 0 ? number(args[0]) : 1, 1000));
        plugin.then(plugin.db().recentPlayers(page * 15 + Bukkit.getOnlinePlayers().size()), list -> {
            var away = list.stream().filter(d -> Bukkit.getPlayer(d.uuid()) == null)
                    .skip((page - 1) * 15L).limit(15).toList();
            lang().send(sender, "offline.header", "page", page, "count", away.size());
            for (var d : away) {
                sender.sendMessage(lang().text("offline.line", "player", d.name(), "date", lang().date(d.lastSeen())));
            }
        });
    }

    /** /pending <jugador> [cancel] */
    private void pending(CommandSender sender, String[] args) {
        if (args.length < 1 || (args.length > 1 && !args[1].equalsIgnoreCase("cancel"))) {
            usage(sender, "pending");
            return;
        }
        plugin.punishments().resolve(sender, args[0], t -> {
            if (args.length > 1) {
                plugin.offline().cancel(sender, t);
                return;
            }
            plugin.then(plugin.db().pending(t.uuid()), list -> {
                var actions = OfflineService.actions(list);
                lang().send(sender, "pending.header", "player", t.name(), "count", actions.size());
                for (var a : actions) {
                    sender.sendMessage(lang().text("pending.line", "action", plugin.offline().label(a.action()),
                            "staff", a.staffName(), "date", lang().date(a.created())));
                }
            });
        });
    }

    private void history(CommandSender sender, String[] args) {
        if (args.length < 1) {
            usage(sender, "history");
            return;
        }
        if (sender instanceof Player p) {
            plugin.menus().history(p, args[0]);
            return;
        }
        plugin.punishments().resolve(sender, args[0], t -> plugin.then(plugin.db().history(t.uuid()), list -> {
            lang().send(sender, "history.header", "player", t.name(), "count", list.size());
            for (var pu : list) {
                sender.sendMessage(lang().text("history.line", "id", pu.id(), "type", lang().raw("type." + pu.type()),
                        "reason", pu.reason(), "staff", pu.staffName(), "date", lang().date(pu.created())));
            }
        }));
    }

    private void report(CommandSender sender, String[] args) {
        Player p = player(sender);
        if (p == null) return;
        if (args.length < 2) {
            usage(sender, "report");
            return;
        }
        long wait = reportCooldown.getOrDefault(p.getUniqueId(), 0L)
                + plugin.getConfig().getLong("reports.cooldown-seconds", 60) * 1000 - System.currentTimeMillis();
        if (wait > 0) {
            lang().send(p, "report.cooldown", "time", Util.formatDuration(wait));
            return;
        }
        String reason = Util.join(args, 1);
        plugin.punishments().resolve(p, args[0], t -> {
            if (t.uuid().equals(p.getUniqueId())) {
                lang().send(p, "error.self");
                return;
            }
            reportCooldown.put(p.getUniqueId(), System.currentTimeMillis());
            Player target = Bukkit.getPlayer(t.uuid());
            Location loc = (target != null ? target : p).getLocation();
            plugin.then(plugin.db().addReport(p.getUniqueId(), p.getName(), t.uuid(), t.name(), reason,
                    loc.getWorld().getName(), loc.getX(), loc.getY(), loc.getZ()), id -> {
                lang().send(p, "report.sent", "player", t.name());
                plugin.notifyStaff("sysguard.reports", "report.new", "id", id, "player", t.name(),
                        "reporter", p.getName(), "reason", reason);
                plugin.audit(p.getName(), "REPORT #" + id + " " + t.name() + ": " + reason);
            });
        });
    }

    private void reports(CommandSender sender, String[] args) {
        if (args.length == 0) {
            if (sender instanceof Player p) plugin.menus().reports(p);
            else plugin.then(plugin.db().pendingReports(), list -> {
                lang().send(sender, "report.pending", "count", list.size());
                for (Report r : list) {
                    sender.sendMessage(lang().text("report.line", "id", r.id(), "player", r.targetName(),
                            "reporter", r.reporterName(), "reason", r.reason()));
                }
            });
            return;
        }
        long id = args.length > 1 ? number(args[1]) : -1;
        String status = switch (args[0].toLowerCase(Locale.ROOT)) {
            case "claim" -> "CLAIMED";
            case "close" -> "CLOSED";
            case "reject" -> "REJECTED";
            default -> null;
        };
        if (id < 0 || status == null) {
            usage(sender, "reports");
            return;
        }
        String handler = SysGuard.nameOf(sender);
        plugin.then(plugin.db().reportById(id), r -> {
            if (r == null || !(r.status().equals("OPEN") || r.status().equals("CLAIMED"))) {
                lang().send(sender, "error.not-found", "id", id);
                return;
            }
            plugin.then(plugin.db().setReport(id, status, handler), x -> {
                String key = "report." + status.toLowerCase(Locale.ROOT);
                plugin.notifyStaff("sysguard.reports", key, "id", id, "staff", handler, "player", r.targetName());
                Player reporter = Bukkit.getPlayer(r.reporter());
                if (reporter != null) lang().send(reporter, key + "-reporter", "player", r.targetName());
                plugin.audit(handler, status + " REPORT #" + id);
                if (status.equals("CLAIMED") && sender instanceof Player p
                        && plugin.getConfig().getBoolean("reports.teleport-on-claim", true)) {
                    Player target = Bukkit.getPlayer(r.target());
                    var world = Bukkit.getWorld(r.world());
                    if (target != null) p.teleport(target);
                    else if (world != null) p.teleport(new Location(world, r.x(), r.y(), r.z()));
                }
            });
        });
    }

    private void note(CommandSender sender, String[] args) {
        if (args.length < 1) {
            usage(sender, "note");
            return;
        }
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        if (action.isEmpty() && sender instanceof Player p) {
            plugin.menus().notes(p, args[0]);
            return;
        }
        plugin.punishments().resolve(sender, args[0], t -> {
            if (!action.isEmpty() && !plugin.punishments().canTarget(sender, t)) return;
            if (action.equals("add") && args.length > 2) {
                plugin.then(plugin.db().addNote(t.uuid(), SysGuard.nameOf(sender), Util.join(args, 2)),
                        id -> lang().send(sender, "note.added", "player", t.name(), "id", id));
            } else if (action.equals("del") && args.length > 2) {
                plugin.then(plugin.db().deleteNote(number(args[2]), t.uuid()),
                        n -> lang().send(sender, n > 0 ? "note.deleted" : "error.not-found", "id", args[2]));
            } else if (action.isEmpty()) {
                plugin.then(plugin.db().notes(t.uuid()), notes -> {
                    lang().send(sender, "note.header", "player", t.name(), "count", notes.size());
                    notes.forEach(n -> sender.sendMessage(lang().text("note.line", "id", n.id(),
                            "staff", n.author(), "text", n.text())));
                });
            } else {
                usage(sender, "note");
            }
        });
    }

    private void chat(CommandSender sender, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "" -> {
                if (sender instanceof Player p) plugin.menus().chat(p);
                else usage(sender, "chat");
            }
            case "clear" -> plugin.chat().clear(sender);
            case "mute" -> plugin.chat().setMuted(sender, !plugin.chat().muted());
            case "slow" -> {
                long seconds = args.length > 1 ? number(args[1]) : -1;
                if (seconds < 0) usage(sender, "chat");
                else plugin.chat().setSlow(sender, (int) Math.min(seconds, 600));
            }
            default -> usage(sender, "chat");
        }
    }

    private void cps(CommandSender sender, String[] args) {
        if (args.length < 1) {
            usage(sender, "cps");
            return;
        }
        Player t = online(sender, args[0]);
        if (t == null || !allowedOn(sender, t)) return;
        int seconds = Math.max(1, plugin.getConfig().getInt("cps-test-seconds", 10));
        if (StaffListener.CLICKS.putIfAbsent(t.getUniqueId(), new int[1]) != null) {
            lang().send(sender, "cps.running", "player", t.getName());
            return;
        }
        lang().send(sender, "cps.start", "player", t.getName(), "seconds", seconds);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            int[] clicks = StaffListener.CLICKS.remove(t.getUniqueId());
            if (clicks != null) {
                lang().send(sender, "cps.result", "player", t.getName(),
                        "cps", String.format(Locale.ROOT, "%.1f", clicks[0] / (double) seconds));
            }
        }, seconds * 20L);
    }

    private void gamemode(CommandSender sender, String[] args) {
        GameMode mode = args.length < 1 ? null : switch (args[0].toLowerCase(Locale.ROOT)) {
            case "0", "s", "survival" -> GameMode.SURVIVAL;
            case "1", "c", "creative" -> GameMode.CREATIVE;
            case "2", "a", "adventure" -> GameMode.ADVENTURE;
            case "3", "sp", "spectator" -> GameMode.SPECTATOR;
            default -> null;
        };
        if (mode == null) {
            usage(sender, "gm");
            return;
        }
        if (args.length < 2) {
            Player self = player(sender);
            if (self != null) setGameMode(sender, self, mode);
        } else if (can(sender, "sysguard.gm.others")) {
            either(sender, args[1], t -> {
                if (t == sender || allowedOn(sender, t)) setGameMode(sender, t, mode);
            }, t -> plugin.offline().queue(sender, t, "gamemode", mode.name()));
        }
    }

    private void setGameMode(CommandSender sender, Player t, GameMode mode) {
        t.setGameMode(mode);
        lang().send(sender, "player.gamemode", "player", t.getName(), "mode", mode.name());
        plugin.audit(SysGuard.nameOf(sender), "GAMEMODE " + mode + " " + t.getName());
    }

    private void utility(CommandSender sender, String name, String[] args) {
        if (args.length < 1) {
            Player self = player(sender);
            if (self != null) utility(sender, name, self);
        } else if (can(sender, "sysguard." + name + ".others")) {
            Consumer<Player> online = t -> {
                if (t == sender || allowedOn(sender, t)) utility(sender, name, t);
            };
            // fly y god son estados de la sesión: solo tienen sentido conectado.
            if (name.equals("heal") || name.equals("feed")) {
                either(sender, args[0], online, t -> plugin.offline().queue(sender, t, name, ""));
            } else {
                Player t = online(sender, args[0]);
                if (t != null) online.accept(t);
            }
        }
    }

    private void utility(CommandSender sender, String name, Player t) {
        switch (name) {
            case "fly" -> {
                boolean on = !t.getAllowFlight();
                t.setAllowFlight(on);
                if (!on) t.setFlying(false);
                lang().send(sender, on ? "player.fly-on" : "player.fly-off", "player", t.getName());
            }
            case "heal" -> {
                t.setHealth(t.getMaxHealth());
                t.setFoodLevel(20);
                t.setFireTicks(0);
                lang().send(sender, "player.healed", "player", t.getName());
            }
            case "feed" -> {
                t.setFoodLevel(20);
                t.setSaturation(20);
                lang().send(sender, "player.fed", "player", t.getName());
            }
            default -> {
                boolean on = plugin.staff().toggleGod(t.getUniqueId());
                lang().send(sender, on ? "player.god-on" : "player.god-off", "player", t.getName());
            }
        }
        plugin.audit(SysGuard.nameOf(sender), name.toUpperCase(Locale.ROOT) + " " + t.getName());
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        List<String> options = new ArrayList<>();
        int i = args.length;
        switch (name) {
            case "sysguard" -> {
                if (i == 1) options.addAll(List.of("menu", "reload", "lang", "maintenance", "restore", "help"));
                else if (i == 2 && args[0].equalsIgnoreCase("lang")) options.addAll(List.of("es", "en"));
                else if (i == 2 && args[0].equalsIgnoreCase("maintenance")) options.addAll(List.of("on", "off"));
                else if (i == 2 && args[0].equalsIgnoreCase("restore")) addPlayers(sender, options);
            }
            case "chat" -> {
                if (i == 1) options.addAll(List.of("clear", "mute", "slow"));
            }
            case "spy" -> {
                if (i == 1) options.addAll(List.of("commands", "social"));
            }
            case "reports" -> {
                if (i == 1) options.addAll(List.of("claim", "close", "reject"));
            }
            case "gm" -> {
                if (i == 1) options.addAll(List.of("survival", "creative", "adventure", "spectator"));
                else if (i == 2) addPlayers(sender, options);
            }
            case "offline" -> { }
            case "pending" -> {
                if (i == 1) addPlayers(sender, options);
                else if (i == 2) options.add("cancel");
            }
            case "setjail", "deljail", "speed", "staffmode", "stafflist", "broadcast", "helpop", "staffchat", "unwarn" -> { }
            default -> {
                if (i == 1) addPlayers(sender, options);
                else if (i == 2 && name.equals("note")) options.addAll(List.of("add", "del"));
                else if (i == 2 && (name.endsWith("ban") || name.endsWith("mute") || name.endsWith("jail")) && !name.startsWith("un")) {
                    options.addAll(List.of("30m", "1h", "1d", "7d", "30d", "perm"));
                }
            }
        }
        String last = args[i - 1].toLowerCase(Locale.ROOT);
        options.removeIf(o -> !o.toLowerCase(Locale.ROOT).startsWith(last));
        return options;
    }

    private void addPlayers(CommandSender sender, List<String> options) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!(sender instanceof Player s) || s.canSee(p)) options.add(p.getName());
        }
    }
}
