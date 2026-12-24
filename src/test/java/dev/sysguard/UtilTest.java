package dev.sysguard;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class UtilTest {
    @Test
    void parsesDurations() {
        assertEquals(1_800_000L, Util.parseDuration("30m"));
        assertEquals(129_600_000L, Util.parseDuration("1d12h"));
        assertEquals(2_592_000_000L, Util.parseDuration("1mo"));
        assertEquals(0L, Util.parseDuration("perm"));
        for (String bad : new String[]{"", "abc", "10", "1x", "1d!", "0m", "99999999999999999999d"}) {
            assertEquals(-1L, Util.parseDuration(bad), bad);
        }
    }

    @Test
    void weightsNeverAffectUpwards() {
        assertTrue(Util.canAffect(0, 0, false));
        assertFalse(Util.canAffect(10, 20, true));
        assertFalse(Util.canAffect(0, 10, true));
        assertTrue(Util.canAffect(20, 10, false));
        assertTrue(Util.canAffect(10, 0, false));
        assertTrue(Util.canAffect(10, 10, true));
        assertFalse(Util.canAffect(10, 10, false));
    }

    @Test
    void formatsDurations() {
        assertEquals("1d 12h", Util.formatDuration(129_600_000L));
        assertEquals("1s", Util.formatDuration(1));
    }

    private static YamlConfiguration load(String path) {
        return YamlConfiguration.loadConfiguration(new File("src/main/resources/" + path));
    }

    @Test
    void languagesHaveSameKeysAndPlaceholders() {
        var es = load("lang/es.yml");
        var en = load("lang/en.yml");
        assertFalse(es.getKeys(true).isEmpty());
        assertEquals(es.getKeys(true), en.getKeys(true));
        var placeholder = Pattern.compile("\\{[a-z]+}");
        for (String key : es.getKeys(true)) {
            if (es.isConfigurationSection(key)) continue;
            var a = placeholder.matcher(String.valueOf(es.get(key))).results().map(r -> r.group()).sorted().distinct().toList();
            var b = placeholder.matcher(String.valueOf(en.get(key))).results().map(r -> r.group()).sorted().distinct().toList();
            assertEquals(a, b, key);
        }
    }

    @Test
    void everyConfiguredItemHasTexts() {
        var config = load("config.yml");
        var es = load("lang/es.yml");
        for (String id : config.getConfigurationSection("punishments.templates").getKeys(false)) {
            assertTrue(es.contains("templates." + id), id);
        }
        for (String id : config.getConfigurationSection("staffmode.tools").getKeys(false)) {
            assertTrue(es.contains("tool." + id + ".name"), id);
        }
        for (String section : new String[]{"main", "player"}) {
            for (String id : config.getConfigurationSection("menus." + section).getKeys(false)) {
                if (!id.equals("rows")) assertTrue(es.contains("menu." + section + "." + id + ".name"), id);
            }
        }
    }

    @Test
    void everyLiteralLangKeyExists() throws Exception {
        var es = load("lang/es.yml");
        var call = Pattern.compile("(?:send\\([\\w.()]+, |prefixed\\(|text\\(|lines\\(|block\\(|raw\\(|prompt\\(p, )\"([a-z][\\w.-]*[\\w])\"[,)]");
        var files = new File("src/main/java/dev/sysguard").listFiles();
        assertNotNull(files);
        for (File file : files) {
            var matcher = call.matcher(java.nio.file.Files.readString(file.toPath()));
            while (matcher.find()) assertTrue(es.contains(matcher.group(1)), file.getName() + ": " + matcher.group(1));
        }
    }
}
