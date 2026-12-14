package tvsec;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * TV 端配置中心：证书绑定 → 分片解密 → 11 条明文只驻留内存。
 * 对应手机端 com.github.avbox.osc.api.SecureConfig。
 *
 * 调用点：Application.onCreate，必须走 IO 线程（读 assets + 反射 dex + 网络握手）。
 */
public final class SecureConfig {
    private SecureConfig() {}

    private static volatile boolean ok = false;
    private static final ConcurrentHashMap<String, String> VALUES = new ConcurrentHashMap<String, String>();
    private static volatile byte[] eff = null;
    private static volatile byte[] verifyKey = null;
    private static volatile String certDigest = "";

    public static boolean ready() { return ok; }
    public static String str(String id) { String v = VALUES.get(id); return v == null ? "" : v; }
    public static byte[] masterEff() { byte[] v = eff; return v == null ? new byte[0] : v; }
    public static byte[] verifyKey() { byte[] v = verifyKey; return v == null ? new byte[0] : v; }
    public static String certDigest() { return certDigest; }
    public static int epoch() { return ShardMeta.EPOCH; }
    public static int appid() {
        try { return Integer.parseInt(str("appid")); } catch (Exception e) { return 0; }
    }
    public static String apiPath() { String s = str("api_path"); return s.isEmpty() ? "/api.php" : s; }
    public static String handshakeAct() { return str("hs_act"); }
    public static String buildId() { return str("build_id"); }
    public static String httpEndpoint() { return str("ep_http"); }
    public static String httpsEndpoint() { return str("ep_https"); }
    public static String certPin() { return str("pin"); }

    /** 优先 https，回退 http；HTTPS 证书主机名不匹配时由 SecureLinkV2 自动降级 */
    public static String[] endpoints() {
        String h = httpsEndpoint(), p = httpEndpoint();
        if (h.isEmpty()) return new String[]{p};
        if (p.isEmpty() || p.equals(h)) return new String[]{h};
        return new String[]{h, p};
    }

    public static synchronized boolean init(Context rawCtx) {
        VALUES.clear(); eff = null; verifyKey = null; certDigest = ""; ok = false;
        try {
            // attachBaseContext 阶段 getApplicationContext() 还是 null（真机实测），
            // 直接用传入的 base ContextImpl，它已能访问 sourceDir / getSharedPreferences
            Context app = rawCtx.getApplicationContext();
            final Context ctx = app != null ? app : rawCtx;
            byte[] cert = signingCertDer(ctx);
            if (cert == null) throw new IllegalStateException("no signing cert");
            byte[] salt = SecCrypto.sha256(cert);
            certDigest = SecCrypto.hex(salt);
            byte[] epb = SecCrypto.be32(ShardMeta.EPOCH);
            // shardKey 只由签名证书派生：换证书重签 → salt 变化 → 66 分片全解不开
            final byte[] shardKey = SecCrypto.hmac(salt, SecCrypto.concat(SecCrypto.ascii("SHARD"), epb));

            Map<String, String> vals = ShardLoader.load(shardKey, new ShardLoader.CarrierReader() {
                @Override public byte[] read(int pos) throws Exception {
                    return readContainer(ctx, pos);
                }
            });
            VALUES.putAll(vals);

            byte[] master = SecCrypto.unhex(str("master"));
            if (master.length != 32) throw new IllegalStateException("bad master");
            eff = SecCrypto.hmac(master, SecCrypto.concat(SecCrypto.ascii("BIND"), salt));
            verifyKey = SecCrypto.unhex(str("verify"));

            ok = !httpEndpoint().isEmpty() && !handshakeAct().isEmpty()
                 && !str("appid").isEmpty() && verifyKey.length == 32;
            return ok;
        } catch (Throwable t) {
            VALUES.clear(); eff = null; verifyKey = null; certDigest = ""; ok = false;
            SecLog.e("SecureConfig", "init failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 按 ShardMeta.LOC 从 6 个物理载体读容器 */
    private static byte[] readContainer(Context ctx, int pos) throws Exception {
        switch (ShardMeta.LOC[pos]) {
            case DEX: {
                // classes10.dex 由 ART 加载，反射取回 Base64 常量
                String s = (String) Class.forName(ShardMeta.DEX_CLASS)
                        .getMethod("value").invoke(null);
                return SecCrypto.b64decode(s);
            }
            case RAW: {
                // res/IT.dat 是从手机端包原样注入的 ZIP 条目，TV 包的 resources.arsc 里
                // 并没有注册这个 raw 资源名，getIdentifier 必然返回 0。直接按 APK 条目读。
                String p = ShardMeta.PATH[pos];
                java.util.zip.ZipFile zf = new java.util.zip.ZipFile(ctx.getApplicationInfo().sourceDir);
                try {
                    java.util.zip.ZipEntry e = zf.getEntry(p);
                    if (e == null) return null;
                    return readAll(zf.getInputStream(e));
                } finally {
                    try { zf.close(); } catch (Exception ignored) {}
                }
            }
            case ASSET:
            default: {
                String p = ShardMeta.PATH[pos];
                String rel = p.startsWith("assets/") ? p.substring("assets/".length()) : p;
                byte[] b = readAll(ctx.getAssets().open(rel));
                // 伪装 dex 载体：前 12 字节是 magic(8) + 长度(4)，需剥离
                if (rel.endsWith(ShardMeta.FAKE_DEX_SUFFIX) && b.length > 12) {
                    b = SecCrypto.slice(b, 12, b.length);
                }
                return b;
            }
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    private static byte[] signingCertDer(Context ctx) {
        try {
            PackageManager pm = ctx.getPackageManager();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageInfo info = pm.getPackageInfo(ctx.getPackageName(),
                        PackageManager.GET_SIGNING_CERTIFICATES);
                Signature[] arr = info.signingInfo.getApkContentsSigners();
                if (arr.length > 0) return arr[0].toByteArray();
            } else {
                @SuppressWarnings("deprecation")
                PackageInfo info = pm.getPackageInfo(ctx.getPackageName(),
                        PackageManager.GET_SIGNATURES);
                if (info.signatures != null && info.signatures.length > 0)
                    return info.signatures[0].toByteArray();
            }
        } catch (Throwable ignored) {}
        // attachBaseContext 阶段 PackageManager 的签名查询尚未就绪（真机实测返回 null），
        // 退化到直接读 v1 签名块 META-INF/*.RSA 里的 PKCS#7 证书，纯 Zip 字节操作。
        return certFromV1Block(ctx);
    }

    /** 从 APK 的 v1 签名块提证书 DER；CertificateFactory 支持 PKCS#7 SignedData。 */
    private static byte[] certFromV1Block(Context ctx) {
        java.util.zip.ZipFile zf = null;
        try {
            zf = new java.util.zip.ZipFile(ctx.getApplicationInfo().sourceDir);
            java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                java.util.zip.ZipEntry e = en.nextElement();
                String n = e.getName();
                if (!n.startsWith("META-INF/")) continue;
                if (!n.endsWith(".RSA") && !n.endsWith(".DSA") && !n.endsWith(".EC")) continue;
                java.io.InputStream in = zf.getInputStream(e);
                try {
                    java.util.Collection<? extends java.security.cert.Certificate> cs =
                            java.security.cert.CertificateFactory.getInstance("X.509")
                                    .generateCertificates(in);
                    if (!cs.isEmpty()) return cs.iterator().next().getEncoded();
                } finally {
                    try { in.close(); } catch (Exception ignored) {}
                }
            }
        } catch (Throwable t) {
            SecLog.w("SecureConfig", "certFromV1Block: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
        } finally {
            if (zf != null) try { zf.close(); } catch (Exception ignored) {}
        }
        return null;
    }
}
