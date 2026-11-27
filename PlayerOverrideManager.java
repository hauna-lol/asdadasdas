package dev.headswap.exclusion;

import dev.headswap.config.ConfigManager;
import dev.headswap.config.HeadSwapConfig.PlayerOverride;
import dev.headswap.profile.HeadSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Cabezas personalizadas asignadas a jugadores concretos (por UUID, persistidas en la config). */
public final class PlayerOverrideManager {
    private static final Map<UUID, PlayerOverride> MAP = new ConcurrentHashMap<>();

    private PlayerOverrideManager() {}

    public static void reload() {
        MAP.clear();
        for (PlayerOverride o : ConfigManager.get().playerOverrides) {
            UUID id = HeadSource.tryParseUuid(o.uuid);
            if (id != null) MAP.put(id, o);
        }
    }

    public static PlayerOverride get(UUID id) {
        return id == null ? null : MAP.get(id);
    }

    public static void set(UUID id, String name, String source) {
        remove(id);
        PlayerOverride o = new PlayerOverride(id.toString(), name == null ? "" : name, source);
        ConfigManager.get().playerOverrides.add(o);
        MAP.put(id, o);
        ConfigManager.save();
    }

    public static boolean remove(UUID id) {
        if (MAP.remove(id) == null) return false;
        ConfigManager.get().playerOverrides.removeIf(o -> id.equals(HeadSource.tryParseUuid(o.uuid)));
        ConfigManager.save();
        return true;
    }

    public static List<PlayerOverride> list() {
        return new ArrayList<>(ConfigManager.get().playerOverrides);
    }

    public static Optional<PlayerOverride> findByName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return ConfigManager.get().playerOverrides.stream()
                .filter(o -> o.name != null && o.name.toLowerCase(Locale.ROOT).equals(n))
                .findFirst();
    }
}
