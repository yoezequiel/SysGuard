package dev.sysguard;

import dev.sysguard.Database.Punishment;
import dev.sysguard.Database.Report;
import dev.sysguard.Punishments.Type;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

public final class Menus {
    private final SysGuard plugin;

    public Menus(SysGuard plugin) { this.plugin = plugin; }

    private Lang lang() { return plugin.lang(); }

    private Material material(String path, String fallback) {
        return Compat.material(plugin.getConfig().getString(path, fallback),
                Compat.material(fallback, Material.STONE));
    }

    /** Ejecuta un comando del plugin: así menú y comandos comparten permisos y lógica. */
    private void run(Player p, String command) { p.performCommand("sysguard:" + command); }

    private ItemStack icon(String menu, String id, String fallback, Object... args) {
        return Compat.item(material("menus." + menu + "." + id + ".material", fallback),
                lang().text("menu." + menu + "." + id + ".name", args),
                lang().lines("menu." + menu + "." + id + ".lore", args));
    }

    /** Botón con posición y material configurables; se oculta sin permiso o con slot -1. */
    private void button(Player p, Menu menu, String section, String id, String permission, Runnable action,
                        Object... args) {
        int slot = plugin.getConfig().getInt("menus." + section + "." + id + ".slot", -1);
        if (slot < 0 || !p.hasPermission(permission)) return;
        menu.set(slot, icon(section, id, "STONE", args), click -> action.run());
    }

    private Menu create(String section, int rows, Object... args) {
        return new Menu(rows, lang().text("menu." + section + ".title", args));
    }

    private void open(Player p, Menu menu) {
        menu.fill(plugin);
        p.openInventory(menu.getInventory());
    }

    private void back(Menu menu, Runnable action) {
        menu.set(menu.size() - 5, icon("common", "back", "ARROW"), c -> action.run());
    }

    /** Lista paginada con botón de volver. */
    private <T> void paged(Player p, String section, List<T> items, int page, Function<T, ItemStack> render,
                           BiConsumer<T, ClickType> onClick, Runnable back, Consumer<Menu> extra, Object... args) {
        if (!p.isOnline()) return;
        int pages = Math.max(1, (items.size() + 44) / 45);
        int current = Math.max(0, Math.min(page, pages - 1));
        Menu menu = create(section, 6, args);
        for (int i = 0; i < 45 && current * 45 + i < items.size(); i++) {
            T item = items.get(current * 45 + i);
            menu.set(i, render.apply(item), click -> onClick.accept(item, click));
        }
        if (items.isEmpty()) menu.set(22, icon("common", "empty", "BARRIER"));
        if (current > 0) {
            menu.set(45, icon("common", "previous", "SPECTRAL_ARROW"),
                    c -> paged(p, section, items, current - 1, render, onClick, back, extra, args));
        }
        if (current < pages - 1) {
            menu.set(53, icon("common", "next", "SPECTRAL_ARROW"),
                    c -> paged(p, section, items, current + 1, render, onClick, back, extra, args));
        }
        back(menu, back);
        if (extra != null) extra.accept(menu);
        open(p, menu);
    }

    public void confirm(Player p, String what, Runnable yes, Runnable no) {
        Menu menu = create("confirm", 3);
        menu.set(11, icon("confirm", "yes", "LIME_WOOL", "action", what), c -> yes.run());
        menu.set(15, icon("confirm", "no", "RED_WOOL", "action", what), c -> no.run());
        open(p, menu);
    }

    // ---- Principal ----
    public void main(Player p) {
        Menu menu = create("main", plugin.getConfig().getInt("menus.main.rows", 5));
        button(p, menu, "main", "players", "sysguard.punish", () -> players(p));
        button(p, menu, "main", "offline", "sysguard.offline", () -> offline(p));
        button(p, menu, "main", "reports", "sysguard.reports", () -> reports(p));
        button(p, menu, "main", "punishments", "sysguard.history", () -> activePunishments(p));
        button(p, menu, "main", "staffmode", "sysguard.staffmode", () -> {
            p.closeInventory();
            run(p, "staffmode");
        });
        button(p, menu, "main", "vanish", "sysguard.vanish", () -> {
            run(p, "vanish");
            main(p);
        });
        button(p, menu, "main", "chat", "sysguard.chat", () -> chat(p));
        button(p, menu, "main", "stafflist", "sysguard.stafflist", () -> staffList(p));
        button(p, menu, "main", "server", "sysguard.admin", () -> server(p));
        button(p, menu, "main", "commandspy", "sysguard.spy", () -> run(p, "spy commands"));
        button(p, menu, "main", "socialspy", "sysguard.spy", () -> run(p, "spy social"));
        button(p, menu, "main", "maintenance", "sysguard.admin", () -> {
            boolean on = plugin.getConfig().getBoolean("maintenance.enabled");
            confirm(p, lang().raw("menu.main.maintenance.name"), () -> {
                run(p, "sysguard maintenance " + (on ? "off" : "on"));
                main(p);
            }, () -> main(p));
        });
        button(p, menu, "main", "setjail", "sysguard.setjail",
                () -> confirm(p, lang().raw("menu.main.setjail.name"), () -> {
                    run(p, "setjail");
                    main(p);
                }, () -> main(p)));
        button(p, menu, "main", "language", "sysguard.admin", () -> {
            run(p, "sysguard lang " + (lang().code().equals("es") ? "en" : "es"));
            main(p);
        });
        open(p, menu);
    }

    // ---- Jugadores ----
    public void players(Player p) {
        List<Player> online = new ArrayList<>(Bukkit.getOnlinePlayers());
        online.removeIf(o -> !p.canSee(o));
        online.sort(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER));
        paged(p, "players", online, 0,
                o -> Compat.head(o, lang().text("menu.players.entry.name", "player", o.getName()),
                        lang().lines("menu.players.entry.lore", "ping", o.getPing(), "world", o.getWorld().getName())),
                (o, click) -> player(p, o.getName()), () -> main(p),
                menu -> {
                    search(p, menu);
                    if (p.hasPermission("sysguard.offline")) {
                        menu.set(51, icon("players", "offline", "SKELETON_SKULL"), c -> offline(p));
                    }
                });
    }

    private void search(Player p, Menu menu) {
        menu.set(47, icon("players", "search", "NAME_TAG"),
                c -> plugin.chat().prompt(p, "prompt.player", name -> player(p, name)));
    }

    /** Desconectados, del más reciente al más antiguo. */
    public void offline(Player p) {
        plugin.then(plugin.db().recentPlayers(450 + Bukkit.getOnlinePlayers().size()), list -> {
            var away = list.stream().filter(d -> {
                Player o = Bukkit.getPlayer(d.uuid());
                return o == null || !p.canSee(o);
            }).limit(450).toList();
            paged(p, "offline", away, 0,
                    d -> Compat.head(Bukkit.getOfflinePlayer(d.uuid()),
                            lang().text("menu.offline.entry.name", "player", d.name()),
                            lang().lines("menu.offline.entry.lore", "last", lang().date(d.lastSeen()))),
                    (d, click) -> player(p, d.name()), () -> main(p), menu -> search(p, menu));
        });
    }

    public void player(Player p, String name) {
        plugin.punishments().resolve(p, name, target -> {
            Player found = Bukkit.getPlayer(target.uuid());
            if (found != null && p.canSee(found)) {
                playerMenu(p, target, found, 0, List.of());
                return;
            }
            plugin.then(plugin.db().playerById(target.uuid()), data ->
                    plugin.then(plugin.db().pending(target.uuid()), pending -> playerMenu(p, target, null,
                            data == null ? 0 : data.lastSeen(), OfflineService.actions(pending))));
        });
    }

    /** online es null si está desconectado (o en vanish y no se le puede ver). */
    private void playerMenu(Player p, Punishments.Target target, Player online, long lastSeen,
                            List<Database.Pending> pending) {
        if (!p.isOnline()) return;
        String n = target.name();
        Menu menu = create("player", 5, "player", n);
        var lore = lang().lines(online != null ? "menu.player.info.online" : "menu.player.info.offline",
                "uuid", target.uuid(),
                "ip", p.hasPermission("sysguard.ip") ? target.ip() : "-",
                "last", lastSeen == 0 ? "-" : lang().date(lastSeen),
                "world", online == null ? "-" : online.getWorld().getName(),
                "x", online == null ? "-" : online.getLocation().getBlockX(),
                "y", online == null ? "-" : online.getLocation().getBlockY(),
                "z", online == null ? "-" : online.getLocation().getBlockZ(),
                "gamemode", online == null ? "-" : online.getGameMode().name(),
                "health", online == null ? "-" : Math.round(online.getHealth()),
                "ping", online == null ? "-" : online.getPing());
        menu.set(4, Compat.head(Bukkit.getOfflinePlayer(target.uuid()),
                lang().text("menu.player.info.name", "player", n), lore));
        button(p, menu, "player", "punish", "sysguard.punish", () -> punish(p, n));
        button(p, menu, "player", "history", "sysguard.history", () -> history(p, n));
        button(p, menu, "player", "notes", "sysguard.note", () -> notes(p, n));
        button(p, menu, "player", "alts", "sysguard.alts", () -> {
            p.closeInventory();
            run(p, "alts " + n);
        });
        // Los mismos comandos sirven estando desconectado: miran la foto o dejan la acción pendiente.
        button(p, menu, "player", "freeze", "sysguard.freeze", () -> {
            run(p, "freeze " + n);
            later(() -> player(p, n));
        });
        button(p, menu, "player", "invsee", "sysguard.invsee", () -> run(p, "invsee " + n));
        button(p, menu, "player", "endersee", "sysguard.endersee", () -> run(p, "endersee " + n));
        button(p, menu, "player", "teleport", "sysguard.teleport", () -> {
            p.closeInventory();
            run(p, "stp " + n);
        });
        button(p, menu, "player", "bring", "sysguard.teleport", () -> {
            run(p, "shere " + n);
            if (online == null) later(() -> player(p, n));
        });
        button(p, menu, "player", "heal", "sysguard.heal.others", () -> {
            run(p, "heal " + n);
            if (online == null) later(() -> player(p, n));
        });
        button(p, menu, "player", "clear", "sysguard.clearinv",
                () -> confirm(p, lang().raw("menu.player.clear.name"), () -> {
                    run(p, "clearinv " + n);
                    later(() -> player(p, n));
                }, () -> player(p, n)));
        if (online != null) {
            button(p, menu, "player", "cps", "sysguard.cps", () -> {
                p.closeInventory();
                run(p, "cps " + n);
            });
        }
        if (!pending.isEmpty() && p.hasPermission("sysguard.offline")) {
            menu.set(34, icon("player", "pending", "HOPPER", "actions", String.join(", ",
                    pending.stream().map(a -> plugin.offline().label(a.action())).toArray(String[]::new))), c -> {
                run(p, "pending " + n + " cancel");
                later(() -> player(p, n));
            });
        }
        back(menu, () -> {
            if (online != null || !p.hasPermission("sysguard.offline")) players(p);
            else offline(p);
        });
        open(p, menu);
    }

    /** Reabrir un menú cuando el comando ya haya escrito en la base de datos. */
    private void later(Runnable action) { Bukkit.getScheduler().runTaskLater(plugin, action, 5L); }

    // ---- Sancionar ----
    public void punish(Player p, String name) {
        Menu menu = create("punish", 6, "player", name);
        ConfigurationSection templates = plugin.getConfig().getConfigurationSection("punishments.templates");
        int slot = 0;
        if (templates != null) {
            for (String id : templates.getKeys(false)) {
                if (slot >= 36) break;
                String base = "punishments.templates." + id;
                Type type;
                try {
                    type = Type.valueOf(plugin.getConfig().getString(base + ".type", "warn").toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    plugin.getLogger().warning("Tipo no válido / Invalid type: " + base);
                    continue;
                }
                List<Long> times = suggestions(p, type, base);
                if (Punishments.isTimed(type) ? !canUse(p, type) : !p.hasPermission(Punishments.permission(type, 0))) {
                    continue;
                }
                String title = lang().raw("templates." + id);
                if (title.equals("templates." + id)) title = id;
                String reason = PlainTextComponentSerializer.plainText()
                        .serialize(MiniMessage.miniMessage().deserialize(title));
                String shown = Punishments.isTimed(type)
                        ? String.join(" / ", times.stream().map(lang()::duration).toArray(String[]::new)) : "-";
                menu.set(slot++, Compat.item(material(base + ".material", "PAPER"),
                        lang().text("menu.punish.template.name", "template", reason),
                        lang().lines("menu.punish.template.lore", "type", lang().raw("type." + type.name()),
                                "duration", shown)),
                        c -> {
                            if (Punishments.isTimed(type)) {
                                durations(p, name, type, times, time -> apply(p, name, type, time, reason));
                            } else {
                                confirmPunish(p, name, type, 0, reason);
                            }
                        });
            }
        }
        custom(p, menu, name, "ban", Type.BAN, 37, "IRON_SWORD");
        custom(p, menu, name, "ipban", Type.IPBAN, 38, "BARRIER");
        custom(p, menu, name, "mute", Type.MUTE, 39, "WRITABLE_BOOK");
        custom(p, menu, name, "jail", Type.JAIL, 40, "IRON_BARS");
        custom(p, menu, name, "warn", Type.WARN, 42, "YELLOW_DYE");
        custom(p, menu, name, "kick", Type.KICK, 43, "LEATHER_BOOTS");
        back(menu, () -> player(p, name));
        open(p, menu);
    }

    /** Puede usar el tipo con alguna duración. */
    private boolean canUse(Player p, Type type) {
        return p.hasPermission(Punishments.permission(type, 0)) || p.hasPermission(Punishments.permission(type, 1));
    }

    private boolean allowed(Player p, Type type, long time) {
        return p.hasPermission(Punishments.permission(type, time))
                && (time > 0 || p.hasPermission("sysguard.punish.permanent"));
    }

    /** Los dos tiempos recomendados: los de la plantilla o, si no tiene, los del tipo. */
    private List<Long> suggestions(Player p, Type type, String template) {
        if (!Punishments.isTimed(type)) return List.of();
        List<String> values = template == null ? List.of()
                : plugin.getConfig().getStringList(template + ".durations");
        if (values.isEmpty()) {
            values = plugin.getConfig().getStringList("punishments.suggested-durations."
                    + type.name().toLowerCase(Locale.ROOT));
        }
        return values.stream().map(Util::parseDuration).filter(t -> t >= 0 && allowed(p, type, t)).limit(2).toList();
    }

    private void durations(Player p, String name, Type type, List<Long> times, Consumer<Long> pick) {
        Menu menu = create("duration", 3, "player", name, "type", lang().raw("type." + type.name()));
        int[] slots = {11, 13};
        for (int i = 0; i < times.size(); i++) {
            long time = times.get(i);
            menu.set(slots[i], icon("duration", "suggested", "CLOCK", "duration", lang().duration(time)),
                    c -> pick.accept(time));
        }
        menu.set(15, icon("duration", "custom", "NAME_TAG"),
                c -> plugin.chat().prompt(p, "prompt.duration", input -> {
                    long time = Util.parseDuration(input);
                    if (time < 0) lang().send(p, "error.duration");
                    else pick.accept(time);
                }));
        back(menu, () -> punish(p, name));
        open(p, menu);
    }

    private void apply(Player p, String name, Type type, long duration, String reason) {
        confirmPunish(p, name, type, duration, reason);
    }

    private void confirmPunish(Player p, String name, Type type, long duration, String reason) {
        String what = lang().raw("type." + type.name()) + " " + name
                + (Punishments.isTimed(type) ? " (" + lang().duration(duration) + ")" : "");
        confirm(p, what, () -> {
            p.closeInventory();
            plugin.punishments().resolve(p, name, t -> plugin.punishments().issue(p, t, type, duration, reason));
        }, () -> punish(p, name));
    }

    /** Sanción manual: primero el tiempo (si tiene) y después el motivo por chat. */
    private void custom(Player p, Menu menu, String name, String id, Type type, int slot, String icon) {
        if (!canUse(p, type)) return;
        Consumer<Long> askReason = time -> plugin.chat().prompt(p, "prompt.reason",
                reason -> confirmPunish(p, name, type, time, reason));
        menu.set(slot, icon("punish", id, icon), c -> {
            if (Punishments.isTimed(type)) durations(p, name, type, suggestions(p, type, null), askReason);
            else askReason.accept(0L);
        });
    }

    // ---- Historial y sanciones activas ----
    public void history(Player p, String name) {
        plugin.punishments().resolve(p, name, t -> plugin.then(plugin.db().history(t.uuid()),
                list -> punishmentList(p, "history", list, () -> player(p, t.name()),
                        () -> history(p, t.name()), "player", t.name())));
    }

    public void activePunishments(Player p) {
        plugin.then(plugin.db().activePunishments(), list -> punishmentList(p, "active", list, () -> main(p),
                () -> activePunishments(p)));
    }

    private void punishmentList(Player p, String section, List<Punishment> list, Runnable back, Runnable reopen,
                                Object... args) {
        paged(p, section, list, 0, pu -> {
            String state = pu.isActive() ? "active" : pu.removedBy() != null ? "revoked" : "expired";
            ItemStack item = Compat.item(material("menus.punishment-icons." + pu.type(), "PAPER"),
                    lang().text("menu.punishment.name", "id", pu.id(), "type", lang().raw("type." + pu.type()),
                            "player", pu.targetName()),
                    lang().lines("menu.punishment.lore", "reason", pu.reason(), "staff", pu.staffName(),
                            "date", lang().date(pu.created()), "expires",
                            pu.expires() == 0 ? lang().raw("permanent") : lang().date(pu.expires()),
                            "state", lang().raw("state." + state)));
            return pu.isActive() ? Compat.glow(item) : item;
        }, (pu, click) -> {
            if (!pu.isActive()) return;
            confirm(p, lang().raw("menu.punishment.revoke") + " #" + pu.id(), () -> {
                plugin.punishments().revoke(p, pu.id());
                Bukkit.getScheduler().runTaskLater(plugin, reopen, 5L);
            }, reopen);
        }, back, null, args);
    }

    // ---- Notas ----
    public void notes(Player p, String name) {
        plugin.punishments().resolve(p, name, t -> plugin.then(plugin.db().notes(t.uuid()), notes ->
                paged(p, "notes", notes, 0,
                        n -> Compat.item(material("menus.notes.icon", "PAPER"),
                                lang().text("menu.notes.entry.name", "id", n.id(), "staff", n.author()),
                                lang().lines("menu.notes.entry.lore", "text", n.text(), "date", lang().date(n.created()))),
                        (n, click) -> {
                            if (click.isShiftClick() && plugin.punishments().canTarget(p, t)) {
                                plugin.then(plugin.db().deleteNote(n.id(), t.uuid()), x -> notes(p, t.name()));
                            }
                        },
                        () -> player(p, t.name()),
                        menu -> menu.set(47, icon("notes", "add", "WRITABLE_BOOK"), c -> {
                            if (!plugin.punishments().canTarget(p, t)) return;
                            plugin.chat().prompt(p, "prompt.note", text ->
                                    plugin.then(plugin.db().addNote(t.uuid(), p.getName(), text),
                                            id -> notes(p, t.name())));
                        }),
                        "player", t.name())));
    }

    // ---- Reportes ----
    public void reports(Player p) {
        plugin.then(plugin.db().pendingReports(), reports -> paged(p, "reports", reports, 0,
                r -> Compat.item(material("menus.reports.icons." + r.status(), "PAPER"),
                        lang().text("menu.reports.entry.name", "id", r.id(), "player", r.targetName()),
                        lang().lines("menu.reports.entry.lore", "reporter", r.reporterName(), "reason", r.reason(),
                                "date", lang().date(r.created()), "status", lang().raw("state." + r.status()),
                                "handler", r.handler().isEmpty() ? "-" : r.handler())),
                (r, click) -> reportClick(p, r, click),
                () -> main(p), null));
    }

    private void reportClick(Player p, Report r, ClickType click) {
        if (click == ClickType.LEFT) {
            p.closeInventory();
            run(p, "reports claim " + r.id());
            return;
        }
        if (click == ClickType.SHIFT_LEFT) {
            player(p, r.targetName());
            return;
        }
        if (click == ClickType.RIGHT) run(p, "reports close " + r.id());
        else if (click == ClickType.SHIFT_RIGHT) run(p, "reports reject " + r.id());
        else return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> reports(p), 5L);
    }

    // ---- Chat, staff y servidor ----
    public void chat(Player p) {
        Menu menu = create("chat", 3);
        menu.set(11, icon("chat", "mute", "BARRIER", "state",
                lang().raw(plugin.chat().muted() ? "state.on" : "state.off")), c -> {
            run(p, "chat mute");
            chat(p);
        });
        menu.set(13, icon("chat", "clear", "SPONGE"),
                c -> confirm(p, lang().raw("menu.chat.clear.name"), () -> {
                    run(p, "chat clear");
                    chat(p);
                }, () -> chat(p)));
        menu.set(15, icon("chat", "slow", "CLOCK", "seconds", plugin.chat().slow()), c -> {
            int next = c.isRightClick() ? 0 : switch (plugin.chat().slow()) {
                case 0 -> 3;
                case 3 -> 5;
                case 5 -> 10;
                case 10 -> 30;
                default -> 0;
            };
            run(p, "chat slow " + next);
            chat(p);
        });
        back(menu, () -> main(p));
        open(p, menu);
    }

    public void staffList(Player p) {
        List<Player> staff = new ArrayList<>(Bukkit.getOnlinePlayers());
        staff.removeIf(o -> !o.hasPermission("sysguard.staff") || !p.canSee(o));
        paged(p, "stafflist", staff, 0,
                o -> Compat.head(o, lang().text("menu.players.entry.name", "player", o.getName()),
                        lang().lines("menu.stafflist.entry.lore",
                                "duty", lang().raw(plugin.staff().onDuty(o) ? "state.on" : "state.off"),
                                "vanish", lang().raw(plugin.staff().isVanished(o.getUniqueId())
                                        ? "state.on" : "state.off"))),
                (o, click) -> {
                    if (p.hasPermission("sysguard.teleport")) run(p, "stp " + o.getName());
                }, () -> main(p), null);
    }

    public void server(Player p) {
        Menu menu = create("server", 3);
        Runtime rt = Runtime.getRuntime();
        int chunks = 0;
        int entities = 0;
        for (var world : Bukkit.getWorlds()) {
            chunks += world.getLoadedChunks().length;
            entities += world.getEntities().size();
        }
        menu.set(13, Compat.item(material("menus.server.stats.material", "COMPARATOR"),
                lang().text("menu.server.stats.name"),
                lang().lines("menu.server.stats.lore",
                        "tps", String.format(Locale.ROOT, "%.2f", Math.min(20, Bukkit.getTPS()[0])),
                        "mspt", String.format(Locale.ROOT, "%.2f", Bukkit.getAverageTickTime()),
                        "used", (rt.totalMemory() - rt.freeMemory()) / 1048576, "max", rt.maxMemory() / 1048576,
                        "online", Bukkit.getOnlinePlayers().size(), "slots", Bukkit.getMaxPlayers(),
                        "chunks", chunks, "entities", entities,
                        "version", Bukkit.getBukkitVersion())), c -> server(p));
        back(menu, () -> main(p));
        open(p, menu);
    }
}
