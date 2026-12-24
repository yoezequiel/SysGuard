package dev.sysguard;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Utilidades puras (sin Bukkit), cubiertas por tests. */
public final class Util {
    private Util() {}

    private static final Pattern PART = Pattern.compile("(\\d{1,6})(mo|y|w|d|h|m|s)");

    /** "1d12h" -> milisegundos; "perm" -> 0; texto no válido -> -1. */
    public static long parseDuration(String input) {
        if (input == null) return -1;
        String text = input.toLowerCase(java.util.Locale.ROOT);
        if (text.equals("perm") || text.equals("permanent") || text.equals("permanente")) return 0;
        Matcher m = PART.matcher(text);
        long total = 0;
        int end = 0;
        while (m.find()) {
            if (m.start() != end) return -1;
            long unit = switch (m.group(2)) {
                case "s" -> 1L;
                case "m" -> 60L;
                case "h" -> 3600L;
                case "d" -> 86400L;
                case "w" -> 604800L;
                case "mo" -> 2592000L;
                default -> 31536000L;
            };
            total += Long.parseLong(m.group(1)) * unit * 1000L;
            end = m.end();
        }
        return end == text.length() && total > 0 ? total : -1;
    }

    /** Formato corto con las dos unidades más grandes: "1d 12h". */
    public static String formatDuration(long millis) {
        long s = Math.max(0, (millis + 999) / 1000);
        long[] sizes = {86400, 3600, 60, 1};
        String[] names = {"d", "h", "m", "s"};
        StringBuilder out = new StringBuilder();
        int parts = 0;
        for (int i = 0; i < sizes.length && parts < 2; i++) {
            long n = s / sizes[i];
            if (n > 0) {
                out.append(out.length() == 0 ? "" : " ").append(n).append(names[i]);
                s %= sizes[i];
                parts++;
            }
        }
        return out.length() == 0 ? "0s" : out.toString();
    }

    /** Regla de jerarquía: nunca hacia arriba; entre iguales según config (sin peso, siempre). */
    public static boolean canAffect(int actor, int target, boolean equalAllowed) {
        return target < actor || (target == actor && (actor == 0 || equalAllowed));
    }

    public static String json(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (b.length() > 1900) break;
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(' ');
            else b.append(c);
        }
        return b.toString();
    }

    public static String join(String[] args, int from) {
        return from >= args.length ? "" : String.join(" ", java.util.Arrays.copyOfRange(args, from, args.length));
    }
}
