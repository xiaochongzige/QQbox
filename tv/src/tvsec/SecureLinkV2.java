package tvsec;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.SecureRandom;
import java.util.Iterator;

/**
 * secv2 握手与业务加密通道。对应手机端 SecureLinkV2.kt，与 api.php 的
 * sl_verify_request() / sl_out_v2() / sl_out_session() 严格对齐。
 *
 * 请求：POST <ep><api_path>?act=<act>&app=<appid>&v=2
 *   form: p=<encryptEnvelope("req", payload)> & sig=HMAC(eff,"REQ"+p+n+ts+bid)
 *         & n=<16B hex> & ts=<unix> & bid=<build_id> & v=2 & sid=<握手后必带>
 * 响应：{"code":..,"msg":<payload>,"t":<unix>} + header X-Secure-Sig
 *   sig = HMAC(verify,"RESP"+payload+t+n)，payload 用 eff 解 "resp" 信封
 *
 * 注意：后台 HTTPS 证书主机名不匹配（实测 CERTIFICATE_VERIFY_FAILED），
 * 因此 endpoints() 里 https 失败自动降级到 http，不关闭证书校验。
 */
public final class SecureLinkV2 {
    private SecureLinkV2() {}

    private static final SecureRandom RNG = new SecureRandom();
    private static final int TIMEOUT_MS = 12000;

    private static volatile String sid = "";
    private static volatile long exp = 0;
    private static volatile int srvEpoch = 0;
    private static volatile String srvNonce = "";
    private static volatile String activeEndpoint = "";

    public static String sid() { return sid; }
    public static String endpoint() { return activeEndpoint; }
    public static boolean sessionValid() { return !sid.isEmpty() && exp > System.currentTimeMillis() / 1000 + 5; }

    /** 握手：act = hs_act，payload 带 bid/ep/v/nonce/ts/sig_digest */
    public static synchronized boolean handshake() {
        sid = ""; exp = 0; srvEpoch = 0; srvNonce = ""; activeEndpoint = "";
        if (!SecureConfig.ready()) return false;
        Exception last = null;
        for (String ep : SecureConfig.endpoints()) {
            if (ep.isEmpty()) continue;
            try {
                String n = randHex(16);
                String ts = String.valueOf(System.currentTimeMillis() / 1000);
                String bid = SecureConfig.buildId();

                JSONObject hello = new JSONObject();
                hello.put("bid", bid);
                hello.put("ep", SecureConfig.epoch());
                hello.put("v", 2);
                hello.put("nonce", n);
                hello.put("ts", Long.parseLong(ts));
                hello.put("sig_digest", SecureConfig.certDigest());

                String p = SecCrypto.encryptEnvelope(SecureConfig.masterEff(), "req",
                        SecureConfig.epoch(), hello.toString().getBytes("UTF-8"));
                String sig = SecCrypto.hmacHex(SecureConfig.masterEff(),
                        SecCrypto.ascii("REQ" + p + n + ts + bid));

                JSONObject body = post(ep, SecureConfig.handshakeAct(), p, sig, n, ts, bid, null);
                JSONObject ses = parseVerified(body, n);
                if (ses == null) throw new IllegalStateException("bad session envelope");
                String s = ses.optString("sid", "");
                if (s.isEmpty()) throw new IllegalStateException("empty sid");
                sid = s;
                exp = ses.optLong("exp", 0);
                srvEpoch = ses.optInt("epoch", SecureConfig.epoch());
                srvNonce = ses.optString("srv_nonce", "");
                activeEndpoint = ep;
                return true;
            } catch (Exception e) {
                last = e;
                SecLog.w("SecureLinkV2", "handshake via " + ep + " failed: " + e.getMessage());
            }
        }
        if (last != null) SecLog.e("SecureLinkV2", "all endpoints failed");
        return false;
    }

    /** 业务请求：payload 只含 act/sid/ts/nonce（后台 sl_verify_request 只复核这四个） */
    public static JSONObject call(String act) { return call(act, null); }

    public static synchronized JSONObject call(String act, JSONObject extra) {
        if (!sessionValid()) {
            if (!handshake()) return null;
        }
        String ep = activeEndpoint.isEmpty() ? SecureConfig.httpEndpoint() : activeEndpoint;
        try {
            String n = randHex(16);
            String ts = String.valueOf(System.currentTimeMillis() / 1000);
            String bid = SecureConfig.buildId();

            JSONObject payload = new JSONObject();
            payload.put("act", act);
            payload.put("sid", sid);
            payload.put("ts", Long.parseLong(ts));
            payload.put("nonce", n);
            if (extra != null) {
                Iterator<String> it = extra.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (!payload.has(k)) payload.put(k, extra.get(k));
                }
            }

            String p = SecCrypto.encryptEnvelope(SecureConfig.masterEff(), "req",
                    SecureConfig.epoch(), payload.toString().getBytes("UTF-8"));
            String sig = SecCrypto.hmacHex(SecureConfig.masterEff(),
                    SecCrypto.ascii("REQ" + p + n + ts + bid));
            JSONObject body = post(ep, act, p, sig, n, ts, bid, sid);
            return parseVerified(body, n);
        } catch (Exception e) {
            SecLog.e("SecureLinkV2", "call " + act + " failed: " + e.getMessage());
            return null;
        }
    }

    /** 验 X-Secure-Sig 并解 "resp" 信封，返回内层 JSON */
    private static JSONObject parseVerified(JSONObject body, String n) {
        if (body == null) return null;
        String payload = body.optString("msg", "");
        String t = body.optString("t", "");
        String gotSig = body.optString("_sig", "");
        if (payload.isEmpty() || t.isEmpty() || gotSig.isEmpty()) return null;
        String want = SecCrypto.hmacHex(SecureConfig.verifyKey(),
                SecCrypto.ascii("RESP" + payload + t + n));
        if (!want.equalsIgnoreCase(gotSig)) return null;
        byte[] plain = SecCrypto.decryptEnvelope(SecureConfig.masterEff(), "resp",
                SecureConfig.epoch(), payload);
        if (plain == null) return null;
        try {
            return new JSONObject(new String(plain, "UTF-8"));
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONObject post(String ep, String act, String p, String sig,
                                   String n, String ts, String bid, String session) throws Exception {
        String url = ep.replaceAll("/+$", "") + SecureConfig.apiPath()
                + "?act=" + enc(act) + "&app=" + enc(String.valueOf(SecureConfig.appid())) + "&v=2";
        StringBuilder form = new StringBuilder();
        form.append("p=").append(enc(p))
            .append("&sig=").append(enc(sig))
            .append("&n=").append(enc(n))
            .append("&ts=").append(enc(ts))
            .append("&bid=").append(enc(bid))
            .append("&v=2");
        if (session != null) form.append("&sid=").append(enc(session));

        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        c.setRequestProperty("User-Agent", "Mozilla/5.0");
        OutputStream os = c.getOutputStream();
        os.write(form.toString().getBytes("UTF-8"));
        os.flush(); os.close();

        int code = c.getResponseCode();
        String raw = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
        String hs = c.getHeaderField("X-Secure-Sig");
        c.disconnect();
        JSONObject out = new JSONObject(raw);
        if (hs != null && !hs.isEmpty()) out.put("_sig", hs);
        return out;
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "{}";
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return new String(b.toByteArray(), "UTF-8");
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    private static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }

    private static String randHex(int bytes) {
        byte[] b = new byte[bytes];
        RNG.nextBytes(b);
        return SecCrypto.hex(b);
    }
}
