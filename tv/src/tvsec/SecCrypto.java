package tvsec;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 与 include/secure_link.php 严格一致的三层加密：
 *   L1 HMAC-SHA256-CTR 认证加密 -> L2 RC4 -> L3 Base64
 *
 * 对照 PHP：
 *   sl_hmac  = hash_hmac('sha256', $msg, $key, true)
 *   sl_ctr   = HMAC(key, 'KS' + ib + epb + nonce + pack('J', c))，每块 32B，ctr 大端 uint64
 *   sl_encrypt 的 L1 = 0x01 + epb(4) + nonce(12) + pack('N',len(ct)) + ct + TAG(32)
 *   L2 key = HMAC(key, 'L2' + ib + epb)[0:16]
 *   TAG    = HMAC(key, 'TAG' + ib + epb + nonce + ct)
 *
 * 复杂度：ctr / rc4 均为 O(n)，n = 载荷字节数；HMAC 调用数 = ceil(n/32)。
 * 瓶颈在 HMAC 次数，业务 JSON 通常 < 100KB，不构成问题。
 */
public final class SecCrypto {
    private SecCrypto() {}

    private static final String HMAC_ALGO = "HmacSHA256";
    private static final SecureRandom RNG = new SecureRandom();

    public static byte[] hmac(byte[] key, byte[] msg) {
        try {
            Mac m = Mac.getInstance(HMAC_ALGO);
            m.init(new SecretKeySpec(key, HMAC_ALGO));
            return m.doFinal(msg);
        } catch (Exception e) {
            throw new IllegalStateException("hmac failed", e);
        }
    }

    public static String hmacHex(byte[] key, byte[] msg) {
        return hex(hmac(key, msg));
    }

    public static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (Exception e) {
            throw new IllegalStateException("sha256 failed", e);
        }
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xFF));
        return sb.toString();
    }

    public static byte[] unhex(String s) {
        if (s == null || s.length() % 2 != 0) return new byte[0];
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16);
            int lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return new byte[0];
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    public static byte[] ascii(String s) {
        try {
            return s.getBytes("US-ASCII");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] be32(int v) {
        return ByteBuffer.allocate(4).putInt(v).array();
    }

    /** pack('J', c)：8 字节大端 uint64，与 PHP 'J' / Java putLong 一致 */
    public static byte[] be64(long v) {
        return ByteBuffer.allocate(8).putLong(v).array();
    }

    public static int be32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
             | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    public static int be16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    public static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) total += p == null ? 0 : p.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream(total);
        for (byte[] p : parts) if (p != null) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    public static byte[] slice(byte[] b, int from, int to) {
        return Arrays.copyOfRange(b, from, to);
    }

    /** 标准 RC4，KSA + PRGA；与 PHP sl_rc4 逐字节一致 */
    public static byte[] rc4(byte[] key, byte[] data) {
        if (key.length == 0) throw new IllegalArgumentException("empty rc4 key");
        int[] s = new int[256];
        for (int i = 0; i < 256; i++) s[i] = i;
        int j = 0;
        for (int i = 0; i < 256; i++) {
            j = (j + s[i] + (key[i % key.length] & 0xFF)) % 256;
            int t = s[i]; s[i] = s[j]; s[j] = t;
        }
        int a = 0; j = 0;
        byte[] out = new byte[data.length];
        for (int n = 0; n < data.length; n++) {
            a = (a + 1) % 256;
            j = (j + s[a]) % 256;
            int t = s[a]; s[a] = s[j]; s[j] = t;
            out[n] = (byte) ((data[n] & 0xFF) ^ s[(s[a] + s[j]) % 256]);
        }
        return out;
    }

    /** HMAC-SHA256-CTR，自反；加解密同一函数 */
    public static byte[] ctr(byte[] key, byte[] ib, int ep, byte[] nonce, byte[] data) {
        byte[] epb = be32(ep);
        byte[] out = new byte[data.length];
        long c = 0;
        int filled = 0;
        while (filled < data.length) {
            byte[] ks = hmac(key, concat(ascii("KS"), ib, epb, nonce, be64(c)));
            c++;
            int take = Math.min(ks.length, data.length - filled);
            for (int i = 0; i < take; i++) {
                out[filled + i] = (byte) ((data[filled + i] & 0xFF) ^ (ks[i] & 0xFF));
            }
            filled += take;
        }
        return out;
    }

    /** sl_encrypt(ident, plain) 的客户端等价实现；返回 Base64(NO_WRAP) */
    public static String encryptEnvelope(byte[] key, String ident, int ep, byte[] plain) {
        byte[] ib = ascii(ident);
        byte[] epb = be32(ep);
        byte[] nonce = new byte[12];
        RNG.nextBytes(nonce);
        byte[] ct = ctr(key, ib, ep, nonce, plain);
        byte[] tag = hmac(key, concat(ascii("TAG"), ib, epb, nonce, ct));
        byte[] l1 = concat(new byte[]{1}, epb, nonce, be32(ct.length), ct, tag);
        byte[] l2key = slice(hmac(key, concat(ascii("L2"), ib, epb)), 0, 16);
        byte[] l2 = rc4(l2key, l1);
        return b64encode(l2);
    }

    /** sl_decrypt(ident, b64) 的客户端等价实现；tag 不符返回 null */
    public static byte[] decryptEnvelope(byte[] key, String ident, int ep, String b64) {
        try {
            byte[] ib = ascii(ident);
            byte[] epb = be32(ep);
            byte[] l2 = b64decode(b64);
            byte[] l2key = slice(hmac(key, concat(ascii("L2"), ib, epb)), 0, 16);
            byte[] l1 = rc4(l2key, l2);
            if (l1.length < 21 + 32 || (l1[0] & 0xFF) != 1) return null;
            if (be32(l1, 1) != ep) return null;
            byte[] nonce = slice(l1, 5, 17);
            int n = be32(l1, 17);
            if (n < 0 || 21 + n + 32 != l1.length) return null;
            byte[] ct = slice(l1, 21, 21 + n);
            byte[] tag = slice(l1, 21 + n, 21 + n + 32);
            byte[] want = hmac(key, concat(ascii("TAG"), ib, epb, nonce, ct));
            if (!MessageDigest.isEqual(tag, want)) return null;
            return ctr(key, ib, ep, nonce, ct);
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------- 分片层辅助（与 SecureConfig.decryptShards 一致） ----------------

    /** MASK 密钥流：HMAC(key, 'MASK' + idxByte)，32 字节循环使用 */
    public static byte[] unmask(byte[] key, int idx, byte[] body) {
        byte[] mk = hmac(key, concat(ascii("MASK"), new byte[]{(byte) idx}));
        byte[] out = new byte[body.length];
        for (int i = 0; i < body.length; i++) {
            out[i] = (byte) ((body[i] & 0xFF) ^ (mk[i % 32] & 0xFF) ^ ((i * 31) & 0xFF));
        }
        return out;
    }

    /** CRC-16/CCITT-FALSE，poly 0x1021，初值 0xFFFF */
    public static int crc16(byte[] data) {
        int c = 0xFFFF;
        for (byte b : data) {
            c ^= (b & 0xFF) << 8;
            for (int k = 0; k < 8; k++) {
                c = ((c & 0x8000) != 0) ? (((c << 1) ^ 0x1021) & 0xFFFF) : ((c << 1) & 0xFFFF);
            }
        }
        return c;
    }

    // ---------------- Base64：Android 上用 android.util.Base64，JVM 上用 java.util.Base64 ----------------

    // 反射调用 android.util.Base64，使本模块在纯 JDK 下也能编译，便于离线交叉验证。
    // Android 上 NO_WRAP=2、DEFAULT=0；JVM 回退到 java.util.Base64。
    public static String b64encode(byte[] b) {
        try {
            Class<?> c = Class.forName("android.util.Base64");
            return (String) c.getMethod("encodeToString", byte[].class, int.class)
                    .invoke(null, b, 2);
        } catch (Throwable t) {
            return java.util.Base64.getEncoder().encodeToString(b);
        }
    }

    public static byte[] b64decode(String s) {
        try {
            Class<?> c = Class.forName("android.util.Base64");
            return (byte[]) c.getMethod("decode", String.class, int.class).invoke(null, s, 0);
        } catch (Throwable t) {
            return java.util.Base64.getDecoder().decode(s);
        }
    }
}
