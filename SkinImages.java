package dev.headswap.profile;

import com.google.common.hash.Hashing;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.util.Identifier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Lectura/validacion de PNG de skin y calculo del id de textura que vanilla espera. */
public final class SkinImages {
    private SkinImages() {}

    /**
     * Lee un PNG de skin. Acepta 64x64 (y multiplos) y el formato antiguo 64x32, que se pasa a 64x64.
     * Solo se usa la zona de la cabeza, asi que no hace falta remapear brazos/piernas.
     */
    public static NativeImage read(byte[] png) throws IOException {
        NativeImage img;
        try {
            img = NativeImage.read(new ByteArrayInputStream(png));
        } catch (IOException e) {
            throw new IOException("El archivo no es un PNG valido (puede ser una pagina de bloqueo)", e);
        }
        int w = img.getWidth();
        int h = img.getHeight();
        if (w < 64 || w % 64 != 0 || (h != w && h != w / 2)) {
            img.close();
            throw new IOException("Tamano de skin no valido: " + w + "x" + h + " (se espera 64x64 o 64x32)");
        }
        if (h == w) return img;

        NativeImage full = new NativeImage(w, w, true);
        int s = w / 64;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int c = img.getColor(x, y);
                if (x < 32 * s && y < 16 * s) c |= 0xFF000000; // base de la cabeza opaca, como vanilla
                full.setColor(x, y, c);
            }
        }
        img.close();
        return full;
    }

    public static String sha256Hex(byte[] data) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder(64);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Id con el que PlayerSkinProvider#loadSkin busca una textura ya registrada para un hash dado.
     * Si registramos nuestra imagen bajo este id, vanilla la usa y no intenta descargar nada.
     */
    public static Identifier vanillaSkinTextureId(String textureHash) {
        return new Identifier("skins/" + Hashing.sha1().hashUnencodedChars(textureHash).toString());
    }
}
