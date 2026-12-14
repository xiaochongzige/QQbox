package tvsec;

import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 分片重组与三层解密。与手机端 SecureConfig.init() / decryptShards() 逐字节一致。
 *
 * 容器格式：0xA7 0x5C + be16(count) + [ idLen(1) + id(ASCII) + be32(len) + data ] * count
 * 分片格式：0xA7 + idx(1) + be16(crc16(body)) + body(被掩码)
 * 分片层密钥 shardKey = HMAC(SHA256(certDER), "SHARD" + be32(epoch))
 */
public final class ShardLoader {
    private ShardLoader() {}

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Charset ASCII = Charset.forName("US-ASCII");

    /** 载体读取抽象；Android 侧按 ShardMeta.LOC 分派到 assets / res/raw / dex 反射 */
    public interface CarrierReader {
        byte[] read(int pos) throws Exception;
    }

    /** 返回 11 条明文（id → UTF-8 字符串），失败抛异常 */
    public static Map<String, String> load(byte[] shardKey, CarrierReader reader) throws Exception {
        byte[][] containers = new byte[ShardMeta.N][];
        for (int pos = 0; pos < ShardMeta.N; pos++) {
            byte[] blob = reader.read(pos);
            if (blob == null) throw new IllegalStateException("shard missing at pos " + pos);
            containers[ShardMeta.ORDER[pos]] = blob;
        }

        List<Map<String, byte[]>> parsed = new ArrayList<Map<String, byte[]>>(ShardMeta.N);
        for (int i = 0; i < ShardMeta.N; i++) {
            if (containers[i] == null) throw new IllegalStateException("shard hole at logical " + i);
            parsed.add(unpackContainer(containers[i]));
        }

        Map<String, String> values = new HashMap<String, String>();
        for (String id : ShardMeta.IDS) {
            List<byte[]> shards = new ArrayList<byte[]>(ShardMeta.N);
            for (int logical = 0; logical < ShardMeta.N; logical++) {
                byte[] sh = parsed.get(logical).get(id);
                if (sh == null) throw new IllegalStateException("shard missing for " + id + "/" + logical);
                shards.add(sh);
            }
            byte[] plain = decryptShards(shardKey, id, ShardMeta.EPOCH, shards);
            if (plain == null) throw new IllegalStateException("decrypt failed for " + id);
            values.put(id, new String(plain, UTF8));
        }
        return values;
    }

    public static Map<String, byte[]> unpackContainer(byte[] blob) {
        if (blob.length < 4 || (blob[0] & 0xFF) != 0xA7 || (blob[1] & 0xFF) != 0x5C) {
            throw new IllegalArgumentException("bad container magic");
        }
        int cnt = SecCrypto.be16(blob, 2);
        int p = 4;
        Map<String, byte[]> out = new HashMap<String, byte[]>(cnt);
        for (int i = 0; i < cnt; i++) {
            int il = blob[p] & 0xFF; p += 1;
            String id = new String(blob, p, il, ASCII); p += il;
            int ln = SecCrypto.be32(blob, p); p += 4;
            if (p + ln > blob.length) throw new IllegalArgumentException("container truncated");
            out.put(id, SecCrypto.slice(blob, p, p + ln));
            p += ln;
        }
        return out;
    }

    /** 与生成器 encrypt_one 的逆过程：逆掩码 → crc16 → RC4 → HMAC-CTR → TAG 校验 */
    public static byte[] decryptShards(byte[] key, String ident, int ep, List<byte[]> shards) {
        if (shards.size() != ShardMeta.N) return null;
        byte[] ib = SecCrypto.ascii(ident);
        byte[] epb = SecCrypto.be32(ep);
        List<byte[]> parts = new ArrayList<byte[]>(shards.size());
        for (int idx = 0; idx < shards.size(); idx++) {
            byte[] sh = shards.get(idx);
            if (sh.length < 4 || (sh[0] & 0xFF) != 0xA7 || (sh[1] & 0xFF) != idx) return null;
            byte[] body = SecCrypto.slice(sh, 4, sh.length);
            if (SecCrypto.crc16(body) != SecCrypto.be16(sh, 2)) return null;
            parts.add(SecCrypto.unmask(key, idx, body));
        }
        byte[] l2 = SecCrypto.concat(parts.toArray(new byte[parts.size()][]));
        byte[] l2key = SecCrypto.slice(SecCrypto.hmac(key, SecCrypto.concat(SecCrypto.ascii("L2"), ib, epb)), 0, 16);
        byte[] l1 = SecCrypto.rc4(l2key, l2);
        if (l1.length < 21 + 32 || (l1[0] & 0xFF) != 1) return null;
        if (SecCrypto.be32(l1, 1) != ep) return null;
        byte[] nonce = SecCrypto.slice(l1, 5, 17);
        int n = SecCrypto.be32(l1, 17);
        if (n < 0 || 21 + n + 32 != l1.length) return null;
        byte[] ct = SecCrypto.slice(l1, 21, 21 + n);
        byte[] tag = SecCrypto.slice(l1, 21 + n, 21 + n + 32);
        byte[] want = SecCrypto.hmac(key, SecCrypto.concat(SecCrypto.ascii("TAG"), ib, epb, nonce, ct));
        if (!MessageDigest.isEqual(tag, want)) return null;
        return SecCrypto.ctr(key, ib, ep, nonce, ct);
    }
}
