package dev.headswap.profile;

import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.minecraft.MinecraftSessionService;
import com.mojang.authlib.properties.Property;
import dev.headswap.HeadSwapClient;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtHelper;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Convierte un "source" en un ItemStack PLAYER_HEAD local (solo para renderizar, nunca va al servidor).
 * Todo lo que requiere red o disco se hace en un hilo aparte y se cachea.
 *
 * Skins que NO vienen de Mojang (NameMC, PNG propio, archivo local): se registran como textura local bajo
 * el id que vanilla calcula para un "hash" inventado, y el perfil apunta a textures.minecraft.net/<hash>.
 * Asi vanilla encuentra la textura ya cargada y la usa sin tocar la red.
 */
public final class HeadProfileResolver {

    private static final String MOJANG_TEXTURES = "http://textures.minecraft.net/textures/";
    private static final long RETRY_AFTER_MS = 120_000L;
    private static final long DISK_CACHE_TTL_MS = 7L * 24 * 60 * 60 * 1000;

    private static final Map<String, ItemStack> READY = new ConcurrentHashMap<>();
    private static final Map<String, Long> RETRY_AT = new ConcurrentHashMap<>();
    private static final Set<String> LOADING = ConcurrentHashMap.newKeySet();
    private static final Set<String> NOTIFIED = ConcurrentHashMap.newKeySet();

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "HeadSwap-ProfileLoader");
        t.setDaemon(true);
        return t;
    });

    @FunctionalInterface
    private interface Task {
        void run() throws Exception;
    }

    private HeadProfileResolver() {}

    public static void clearCache() {
        READY.clear();
        RETRY_AT.clear();
        NOTIFIED.clear();
    }

    public static Path skinsFolder() {
        return FabricLoader.getInstance().getConfigDir().resolve("headswap").resolve("skins");
    }

    private static Path cacheFolder() {
        return FabricLoader.getInstance().getConfigDir().resolve("headswap").resolve("cache");
    }

    /**
     * @return la cabeza lista para renderizar, o null si aun carga / fallo (se muestra la original).
     */
    public static ItemStack resolve(String rawSource) {
        if (rawSource == null) return null;
        String key = rawSource.trim();
        if (key.isEmpty()) return null;

        ItemStack ready = READY.get(key);
        if (ready != null) return ready;

        Long retryAt = RETRY_AT.get(key);
        if (retryAt != null && System.currentTimeMillis() < retryAt) return null; // fallo reciente: no insistir

        HeadSource source = HeadSource.parse(key);
        switch (source.kind()) {
            case MOJANG_TEXTURE -> {
                ItemStack stack = buildStack(profileFromTextureUrl(source.value()));
                READY.put(key, stack);
                return stack;
            }
            case UUID -> async(key, () -> loadFromUuid(key, UUID.fromString(source.value())));
            case USERNAME -> async(key, () -> loadFromUsername(key, source.value(), source.slot()));
            case DOWNLOAD_URL -> async(key, () -> loadFromUrl(key, source.value()));
            case LOCAL_FILE -> async(key, () -> loadFromFile(key, source.value()));
            default -> fail(key, "formato no valido (usa nick, UUID, link de skin, hash o file:nombre.png)");
        }
        return null;
    }

    // ------------------------------------------------------------------ carga asincrona

    private static void async(String key, Task task) {
        if (!LOADING.add(key)) return;
        EXECUTOR.execute(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                fail(key, t.getMessage() != null ? t.getMessage() : t.toString());
                LOADING.remove(key);
            }
        });
    }

    /** Cada tarea que termina bien debe llamar a finish(...) (que libera LOADING). */
    private static void finish(String key, ItemStack stack) {
        READY.put(key, stack);
        LOADING.remove(key);
    }

    private static void fail(String key, String reason) {
        RETRY_AT.put(key, System.currentTimeMillis() + RETRY_AFTER_MS);
        HeadSwapClient.LOGGER.warn("No se pudo cargar la cabeza '{}': {}", key, reason);
        if (NOTIFIED.add(key)) {
            MinecraftClient client = MinecraftClient.getInstance();
            client.execute(() -> {
                if (client.player != null) {
                    client.player.sendMessage(Text.literal("[HeadSwap] No se pudo cargar '" + key + "': " + reason), false);
                }
            });
        }
    }

    private static void loadFromUuid(String key, UUID uuid) throws IOException {
        MinecraftSessionService sessionService = MinecraftClient.getInstance().getSessionService();
        GameProfile filled = sessionService.fillProfileProperties(new GameProfile(uuid, null), true);
        if (filled == null || !filled.getProperties().containsKey("textures")) {
            throw new IOException("Mojang no devolvio textura para el UUID " + uuid + " (invalido o limite de peticiones)");
        }
        finish(key, buildStack(filled));
    }

    private static void loadFromUsername(String key, String name, int slot) throws IOException {
        UUID uuid = SkinWeb.lookupUuid(name);
        if (slot <= 1) {
            loadFromUuid(key, uuid);
            return;
        }
        List<String> ids = SkinWeb.nameMcSkinIds(name);
        if (slot - 1 >= ids.size()) {
            throw new IOException("NameMC solo devolvio " + ids.size() + " skin(s) para " + name + " (pediste la " + slot + ")");
        }
        String url = "https://s.namemc.com/i/" + ids.get(slot - 1) + ".png";
        HeadSwapClient.LOGGER.info("{} -> {}", key, url);
        loadFromUrl(key, url);
    }

    private static void loadFromUrl(String key, String url) throws IOException {
        Path cacheFile = cacheFolder().resolve(SkinImages.sha256Hex(url.getBytes(StandardCharsets.UTF_8)) + ".png");
        byte[] bytes = null;
        boolean fromCache = false;
        try {
            if (Files.isRegularFile(cacheFile)
                    && System.currentTimeMillis() - Files.getLastModifiedTime(cacheFile).toMillis() < DISK_CACHE_TTL_MS) {
                bytes = Files.readAllBytes(cacheFile);
                fromCache = true;
            }
        } catch (IOException ignored) {
        }
        if (bytes == null) bytes = SkinWeb.getBytes(url);

        installImage(key, bytes); // valida el PNG antes de cachear
        if (!fromCache) {
            try {
                Files.createDirectories(cacheFile.getParent());
                Files.write(cacheFile, bytes);
            } catch (IOException e) {
                HeadSwapClient.LOGGER.debug("No se pudo escribir la cache de skins", e);
            }
        }
    }

    private static void loadFromFile(String key, String fileName) throws IOException {
        if (fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")) {
            throw new IOException("Nombre de archivo no permitido");
        }
        if (!fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".png")) fileName += ".png";
        Path file = skinsFolder().resolve(fileName);
        if (!Files.isRegularFile(file)) {
            throw new IOException("No existe " + file);
        }
        installImage(key, Files.readAllBytes(file));
    }

    /** Decodifica el PNG (hilo auxiliar), y registra la textura + publica la cabeza en el hilo de render. */
    private static void installImage(String key, byte[] png) throws IOException {
        NativeImage image = SkinImages.read(png);
        String hash = SkinImages.sha256Hex(png);
        Identifier textureId = SkinImages.vanillaSkinTextureId(hash);
        ItemStack stack = buildStack(profileFromTextureUrl(MOJANG_TEXTURES + hash));

        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> {
            try {
                client.getTextureManager().registerTexture(textureId, new NativeImageBackedTexture(image));
                finish(key, stack);
            } catch (Throwable t) {
                fail(key, t.toString());
                LOADING.remove(key);
            }
        });
    }

    // ------------------------------------------------------------------ construccion del ItemStack

    private static GameProfile profileFromTextureUrl(String url) {
        JsonObject skin = new JsonObject();
        skin.addProperty("url", url);
        JsonObject textures = new JsonObject();
        textures.add("SKIN", skin);
        JsonObject root = new JsonObject();
        root.add("textures", textures);
        String encoded = Base64.getEncoder().encodeToString(root.toString().getBytes(StandardCharsets.UTF_8));

        UUID id = UUID.nameUUIDFromBytes(("headswap:" + url).getBytes(StandardCharsets.UTF_8));
        GameProfile profile = new GameProfile(id, null);
        profile.getProperties().put("textures", new Property("textures", encoded));
        return profile;
    }

    private static ItemStack buildStack(GameProfile profile) {
        ItemStack stack = new ItemStack(Items.PLAYER_HEAD);
        NbtCompound owner = new NbtCompound();
        NbtHelper.writeGameProfile(owner, profile);
        stack.setSubNbt("SkullOwner", owner);
        return stack;
    }
}
