package dev.headswap.profile;

import java.net.URI;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Interpreta el texto "source" de una regla. Formatos aceptados:
 * <ul>
 *   <li>UUID de jugador premium (con o sin guiones)</li>
 *   <li>nick premium: "Notch"  (skin actual)  |  "Notch#2" (2.a skin segun NameMC, experimental)</li>
 *   <li>hash o URL de textures.minecraft.net</li>
 *   <li>link de NameMC: https://namemc.com/skin/ID  o  https://s.namemc.com/i/ID.png</li>
 *   <li>cualquier URL directa a un PNG de skin</li>
 *   <li>archivo local: file:nombre.png (carpeta config/headswap/skins/)</li>
 * </ul>
 */
public record HeadSource(Kind kind, String value, int slot) {

    public enum Kind { UUID, MOJANG_TEXTURE, DOWNLOAD_URL, LOCAL_FILE, USERNAME, INVALID }

    private static final Pattern UUID_DASHED =
            Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern UUID_PLAIN = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final Pattern TEXTURE_HASH = Pattern.compile("^[0-9a-fA-F]{40,64}$");
    private static final Pattern NAMEMC_SKIN_PAGE =
            Pattern.compile("^https?://(?:www\\.)?namemc\\.com/skin/([0-9A-Za-z]+)(?:[/?#].*)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NICK_WITH_SLOT = Pattern.compile("^([A-Za-z0-9_]{3,16})#(\\d{1,2})$");
    private static final Pattern NICK = Pattern.compile("^[A-Za-z0-9_]{3,16}$");

    public static HeadSource parse(String raw) {
        if (raw == null) return invalid("");
        String s = raw.trim();
        if (s.isEmpty()) return invalid("");

        UUID uuid = tryParseUuid(s);
        if (uuid != null) return new HeadSource(Kind.UUID, uuid.toString(), 1);

        if (TEXTURE_HASH.matcher(s).matches()) {
            return new HeadSource(Kind.MOJANG_TEXTURE,
                    "http://textures.minecraft.net/textures/" + s.toLowerCase(Locale.ROOT), 1);
        }

        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("file:") || lower.startsWith("local:")) {
            String name = s.substring(s.indexOf(':') + 1).trim();
            return name.isEmpty() ? invalid(s) : new HeadSource(Kind.LOCAL_FILE, name, 1);
        }

        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            Matcher m = NAMEMC_SKIN_PAGE.matcher(s);
            if (m.matches()) {
                return new HeadSource(Kind.DOWNLOAD_URL, "https://s.namemc.com/i/" + m.group(1).toLowerCase(Locale.ROOT) + ".png", 1);
            }
            String host = hostOf(s);
            if (host == null) return invalid(s);
            if (host.equals("textures.minecraft.net") || host.endsWith(".minecraft.net") || host.endsWith(".mojang.com")) {
                return new HeadSource(Kind.MOJANG_TEXTURE, s, 1);
            }
            return new HeadSource(Kind.DOWNLOAD_URL, s, 1);
        }

        Matcher slot = NICK_WITH_SLOT.matcher(s);
        if (slot.matches()) {
            int n = Integer.parseInt(slot.group(2));
            return n >= 1 ? new HeadSource(Kind.USERNAME, slot.group(1), n) : invalid(s);
        }
        if (NICK.matcher(s).matches()) return new HeadSource(Kind.USERNAME, s, 1);

        return invalid(s);
    }

    private static HeadSource invalid(String s) {
        return new HeadSource(Kind.INVALID, s, 1);
    }

    private static String hostOf(String url) {
        try {
            String h = URI.create(url).getHost();
            return h == null ? null : h.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** @return el UUID si el texto es un UUID (con o sin guiones); si no, null. */
    public static UUID tryParseUuid(String s) {
        if (s == null) return null;
        s = s.trim();
        try {
            if (UUID_DASHED.matcher(s).matches()) {
                return UUID.fromString(s);
            }
            if (UUID_PLAIN.matcher(s).matches()) {
                return UUID.fromString(s.replaceFirst(
                        "([0-9a-fA-F]{8})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{12})",
                        "$1-$2-$3-$4-$5"));
            }
        } catch (IllegalArgumentException ignored) {
        }
        return null;
    }
}
