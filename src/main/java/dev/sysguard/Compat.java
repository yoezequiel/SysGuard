package dev.sysguard;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Único punto para lo que suele cambiar entre versiones de Minecraft.
 * Sonidos y materiales se leen como texto para no depender de enums.
 */
public final class Compat {
    private Compat() {}

    public static Material material(String name, Material fallback) {
        Material m = name == null ? null : Material.matchMaterial(name);
        return m != null && m.isItem() ? m : fallback;
    }

    public static void sound(SysGuard plugin, Player player, String id) {
        String key = plugin.getConfig().getString("sounds." + id, "");
        if (key != null && !key.isBlank()) player.playSound(player.getLocation(), key, 0.7f, 1f);
    }

    public static ItemStack item(Material material, Component name, List<Component> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return item;
        meta.displayName(plain(name));
        if (lore != null) meta.lore(lore.stream().map(Compat::plain).collect(Collectors.toList()));
        meta.addItemFlags(ItemFlag.values());
        item.setItemMeta(meta);
        return item;
    }

    public static ItemStack head(OfflinePlayer owner, Component name, List<Component> lore) {
        ItemStack item = item(material("PLAYER_HEAD", Material.PAPER), name, lore);
        if (item.getItemMeta() instanceof SkullMeta meta) {
            meta.setOwningPlayer(owner);
            item.setItemMeta(meta);
        }
        return item;
    }

    @SuppressWarnings("deprecation")
    public static ItemStack glow(ItemStack item) {
        Enchantment any = Enchantment.getByKey(NamespacedKey.minecraft("unbreaking"));
        ItemMeta meta = item.getItemMeta();
        if (any != null && meta != null) {
            meta.addEnchant(any, 1, true);
            item.setItemMeta(meta);
        }
        return item;
    }

    /**
     * Quita jugadores del ping del servidor. La lista cambió de API entre versiones
     * (getPlayerSample -> getListedPlayers), por eso se accede por reflexión.
     */
    public static void hideFromPing(Object event, Predicate<UUID> hidden, int hiddenOnline) {
        try {
            var type = event.getClass();
            type.getMethod("setNumPlayers", int.class).invoke(event,
                    Math.max(0, (int) type.getMethod("getNumPlayers").invoke(event) - hiddenOnline));
            boolean modern = Arrays.stream(type.getMethods()).anyMatch(m -> m.getName().equals("getListedPlayers"));
            List<?> sample = (List<?>) type.getMethod(modern ? "getListedPlayers" : "getPlayerSample").invoke(event);
            sample.removeIf(entry -> {
                try {
                    var id = entry.getClass().getMethod(modern ? "id" : "getId");
                    id.setAccessible(true);
                    return hidden.test((UUID) id.invoke(entry));
                } catch (ReflectiveOperationException e) {
                    return false;
                }
            });
        } catch (ReflectiveOperationException | UnsupportedOperationException ignored) {
            // versión sin lista editable: no es crítico
        }
    }

    private static Component plain(Component c) {
        return c.decoration(TextDecoration.ITALIC) == TextDecoration.State.NOT_SET
                ? c.decoration(TextDecoration.ITALIC, false) : c;
    }
}
