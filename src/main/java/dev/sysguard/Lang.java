package dev.sysguard;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Textos en lang/<código>.yml con formato MiniMessage y placeholders {nombre}. */
public final class Lang {
    private static final MiniMessage MM = MiniMessage.miniMessage();
    private final SysGuard plugin;
    private YamlConfiguration messages;
    private String code;

    public Lang(SysGuard plugin) { this.plugin = plugin; }

    public void load() {
        for (String lang : new String[]{"es", "en"}) {
            if (!new File(plugin.getDataFolder(), "lang/" + lang + ".yml").exists()) {
                plugin.saveResource("lang/" + lang + ".yml", false);
            }
        }
        code = plugin.getConfig().getString("language", "es").toLowerCase(Locale.ROOT);
        File file = new File(plugin.getDataFolder(), "lang/" + code + ".yml");
        if (!code.matches("[a-z_-]{2,10}") || !file.exists()) {
            plugin.getLogger().warning("Idioma no encontrado / Language not found: " + code + " -> es");
            code = "es";
            file = new File(plugin.getDataFolder(), "lang/es.yml");
        }
        messages = YamlConfiguration.loadConfiguration(file);
        // Las claves nuevas de futuras versiones se toman del jar sin pisar las ediciones del usuario.
        var bundled = plugin.getResource("lang/" + code + ".yml");
        if (bundled == null) bundled = plugin.getResource("lang/en.yml");
        if (bundled != null) {
            var defaults = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(bundled, StandardCharsets.UTF_8));
            messages.setDefaults(defaults);
            addMissing(file, defaults);
        }
    }

    /** Escribe las claves nuevas en el archivo para que se puedan editar. */
    private void addMissing(File file, YamlConfiguration defaults) {
        if (defaults.getKeys(true).stream().allMatch(k -> messages.isSet(k))) return;
        messages.options().copyDefaults(true);
        try {
            messages.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("No se pudo actualizar / Cannot update " + file.getName() + ": " + e.getMessage());
        }
    }

    public String code() { return code; }

    public String raw(String key, Object... args) {
        return fill(messages.getString(key, key), args);
    }

    /** Enlace de Discord: disponible como {discord} en cualquier texto. */
    private String discord() {
        var config = plugin.getConfig();
        if (!config.isSet("punishments.discord-url") && config.isSet("punishments.appeal")) {
            return config.getString("punishments.appeal", "");
        }
        return config.getString("punishments.discord-url", "");
    }

    private String fill(String text, Object[] args) {
        text = text.replace("{discord}", MM.escapeTags(discord()));
        for (int i = 0; i + 1 < args.length; i += 2) {
            // Se escapan las etiquetas: un jugador no puede inyectar formato ni clics.
            text = text.replace("{" + args[i] + "}", MM.escapeTags(String.valueOf(args[i + 1])));
        }
        return text;
    }

    public Component text(String key, Object... args) { return MM.deserialize(raw(key, args)); }

    public Component prefixed(String key, Object... args) {
        return MM.deserialize(messages.getString("prefix", "") + raw(key, args));
    }

    public List<Component> lines(String key, Object... args) {
        List<Component> out = new ArrayList<>();
        for (String line : messages.getStringList(key)) out.add(MM.deserialize(fill(line, args)));
        return out;
    }

    /** Lista del idioma unida en un solo mensaje (pantallas y avisos a jugadores). */
    public Component block(String key, Object... args) {
        return Component.join(JoinConfiguration.newlines(), lines(key, args));
    }

    public void send(CommandSender to, String key, Object... args) { to.sendMessage(prefixed(key, args)); }

    public String date(long millis) {
        return new SimpleDateFormat(raw("date-format")).format(new Date(millis));
    }

    public String duration(long millis) {
        return millis <= 0 ? raw("permanent") : Util.formatDuration(millis);
    }
}
