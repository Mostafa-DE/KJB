import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.*;
import java.util.Base64;
import javax.crypto.*;
import javax.crypto.spec.*;

// Writes the spike's JVM golden vectors as Kotlin, with the same constructions as HuddleCrypto.kt and FileSeal
// (SongFiles.kt) at 59b2f230. Throwaway keys made on each run; nobody's identity. From ios-spike, on JDK 21:
// java tools/GoldenVectors.java > spike/src/iosMain/kotlin/app/lyrify/spike/JvmVectors.kt
public class GoldenVectors {
    static final SecureRandom RANDOM = new SecureRandom();
    static final byte[] P256_PREFIX = hex("3059301306072a8648ce3d020106082a8648ce3d030107034200");

    public static void main(String[] args) throws Exception {
        KeyPair wren = pair();
        KeyPair auk = pair();
        byte[] secret = agree(wren.getPrivate().getEncoded(), point(auk));
        KeyPair zeroA, zeroB;
        byte[] zeroSecret;
        do {
            zeroA = pair();
            zeroB = pair();
            zeroSecret = agree(zeroA.getPrivate().getEncoded(), point(zeroB));
        } while (zeroSecret[0] != 0);

        byte[] hkdfSalt = new byte[0];
        byte[] hkdfInfo = "kjb-huddle-spike".getBytes("UTF-8");
        byte[] hkdfOut = hkdf(secret, hkdfSalt, hkdfInfo, 64);

        byte[] sealKey = java.util.Arrays.copyOf(hkdfOut, 32);
        byte[] aad = "wren-mailbox".getBytes("UTF-8");
        byte[] plain = "Auk says hi to Wren".getBytes("UTF-8");
        byte[] sealed = seal(sealKey, plain, aad);

        char[] passphrase = "wren and auk backup".toCharArray();
        byte[] pbkdfSalt = bytes(16);
        int rounds = 210_000;
        byte[] pbkdfKey = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(new PBEKeySpec(passphrase, pbkdfSalt, rounds, 256)).getEncoded();

        byte[] fileKey = bytes(32);
        int fileIndex = 3;
        byte[] filePlain = bytes(1000);
        byte[] fileSealed = fileSeal(fileKey, fileIndex, true, filePlain);

        String q = "\"";
        StringBuilder out = new StringBuilder();
        out.append("package app.lyrify.spike\n\n");
        out.append("// Made by ios-spike/tools/GoldenVectors.java on the JVM (SunEC: its PKCS#8 has no public key). Test identities\n");
        out.append("// Wren and Auk, made for this file only; nobody's real key.\n");
        out.append("val JVM_VECTORS = VectorSet(\n");
        field(out, "source", "jvm " + System.getProperty("java.version"));
        field(out, "wrenPrivate", enc(wren.getPrivate().getEncoded()));
        field(out, "wrenPublic", enc(point(wren)));
        field(out, "aukPublic", enc(point(auk)));
        field(out, "secret", enc(secret));
        field(out, "zeroPrivate", enc(zeroA.getPrivate().getEncoded()));
        field(out, "zeroOwnPublic", enc(point(zeroA)));
        field(out, "zeroPublic", enc(point(zeroB)));
        field(out, "zeroSecret", enc(zeroSecret));
        field(out, "hkdfSalt", enc(hkdfSalt));
        field(out, "hkdfInfo", enc(hkdfInfo));
        field(out, "hkdfOut", enc(hkdfOut));
        field(out, "sealKey", enc(sealKey));
        field(out, "sealAad", enc(aad));
        field(out, "sealPlain", enc(plain));
        field(out, "sealed", enc(sealed));
        field(out, "passphrase", new String(passphrase));
        field(out, "pbkdfSalt", enc(pbkdfSalt));
        out.append("    pbkdfRounds = ").append(rounds).append(",\n");
        field(out, "pbkdfKey", enc(pbkdfKey));
        field(out, "fileKey", enc(fileKey));
        out.append("    fileIndex = ").append(fileIndex).append(",\n");
        out.append("    fileLast = true,\n");
        field(out, "filePlain", enc(filePlain));
        field(out, "fileSealed", enc(fileSealed));
        out.append(")\n");
        System.out.print(out);
    }

    static void field(StringBuilder out, String name, String value) {
        out.append("    ").append(name).append(" = \"").append(value).append("\",\n");
    }

    static KeyPair pair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
        return generator.generateKeyPair();
    }

    static byte[] point(KeyPair pair) {
        ECPoint w = ((ECPublicKey) pair.getPublic()).getW();
        ByteBuffer out = ByteBuffer.allocate(65).put((byte) 4);
        out.put(coordinate(w.getAffineX())).put(coordinate(w.getAffineY()));
        return out.array();
    }

    static byte[] coordinate(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 32) bytes = java.util.Arrays.copyOfRange(bytes, bytes.length - 32, bytes.length);
        byte[] out = new byte[32];
        System.arraycopy(bytes, 0, out, 32 - bytes.length, bytes.length);
        return out;
    }

    static byte[] agree(byte[] privateKey, byte[] publicPoint) throws Exception {
        KeyFactory keys = KeyFactory.getInstance("EC");
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(keys.generatePrivate(new PKCS8EncodedKeySpec(privateKey)));
        byte[] spki = new byte[P256_PREFIX.length + 65];
        System.arraycopy(P256_PREFIX, 0, spki, 0, P256_PREFIX.length);
        System.arraycopy(publicPoint, 0, spki, P256_PREFIX.length, 65);
        agreement.doPhase(keys.generatePublic(new X509EncodedKeySpec(spki)), true);
        return agreement.generateSecret();
    }

    static byte[] hkdf(byte[] secret, byte[] salt, byte[] info, int length) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(salt.length > 0 ? salt : new byte[32], "HmacSHA256"));
        byte[] prk = mac.doFinal(secret);
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] block = new byte[0];
        int counter = 1;
        while (out.size() < length) {
            mac.update(block);
            mac.update(info);
            mac.update((byte) counter);
            block = mac.doFinal();
            out.write(block);
            counter++;
        }
        return java.util.Arrays.copyOf(out.toByteArray(), length);
    }

    static byte[] seal(byte[] key, byte[] plain, byte[] aad) throws Exception {
        byte[] nonce = bytes(12);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(new byte[] {1});
        cipher.updateAAD(aad);
        byte[] text = cipher.doFinal(plain);
        return ByteBuffer.allocate(1 + 12 + text.length).put((byte) 1).put(nonce).put(text).array();
    }

    static byte[] fileSeal(byte[] key, int index, boolean last, byte[] plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
            new GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(index).array()));
        byte[] tag = "kjb-file-1".getBytes("UTF-8");
        cipher.updateAAD(ByteBuffer.allocate(tag.length + 9).put(tag).putLong(index).put((byte) (last ? 1 : 0)).array());
        return cipher.doFinal(plain);
    }

    static byte[] bytes(int n) {
        byte[] out = new byte[n];
        RANDOM.nextBytes(out);
        return out;
    }

    static String enc(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static byte[] hex(String text) {
        byte[] out = new byte[text.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(text.substring(2 * i, 2 * i + 2), 16);
        return out;
    }
}
