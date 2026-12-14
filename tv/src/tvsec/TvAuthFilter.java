package tvsec;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Set;

/**
 * 后台 app/api.json 的 tvAuth 权限过滤 + 登录。
 *
 * tvAuth 结构（实测）：
 *   {"users":{"zhangsan":"123456","lisi":"abc888"},
 *    "locked":["VIP专区","内部线路"],
 *    "allow":{"VIP专区":["zhangsan"],"内部线路":["lisi"]}}
 *
 * 规则：未登录 → 移除 locked 中的 sites/lives；
 *       已登录 → 保留 allow[名称] 含该用户的 locked 线路。
 * 后端零改动：过滤完全在 TV 端本地做。
 */
public final class TvAuthFilter {
    private TvAuthFilter() {}

    private static volatile String loggedUser = "";
    private static volatile JSONObject cachedConfig = null;
    private static volatile JSONObject cachedAuth = null;
    private static volatile long cachedAt = 0;
    private static final long TTL_MS = 10 * 60 * 1000L;

    public static String user() { return loggedUser; }

    public static boolean login(String u, String p) {
        JSONObject auth = cachedAuth;
        if (auth == null) return false;
        JSONObject users = auth.optJSONObject("users");
        if (users == null || u == null || p == null) return false;
        String want = users.optString(u, "");
        if (want.isEmpty() || !want.equals(p)) return false;
        loggedUser = u;
        cachedConfig = null;   // 权限变化后立即重算配置
        return true;
    }

    public static void logout() { loggedUser = ""; cachedConfig = null; }

    /** 取配置：优先后台静态 /app/api.json（带 tvAuth），失败回落 ini.app_json */
    public static JSONObject config() {
        long now = System.currentTimeMillis();
        if (cachedConfig != null && now - cachedAt < TTL_MS) return cachedConfig;
        // 优先后台 ini 下发的 app_json（真实点播配置），不是本地演示 api.json
        String primary = BackendIni.appJson();
        if (primary.isEmpty()) {
            JSONObject ini = SecureLinkV2.call("ini");
            if (ini != null) {
                JSONObject msg = ini.optJSONObject("msg");
                if (msg != null) primary = msg.optString("app_json", "");
            }
        }
        JSONObject cfg = primary.isEmpty() ? null : fetch(primary);
        if (cfg == null) {
            cfg = fetch(SecureConfig.httpEndpoint().replaceAll("/+$", "") + "/app/api.json");
        }
        if (cfg == null) return null;
        cachedAuth = cfg.optJSONObject("tvAuth");
        JSONObject filtered = apply(cfg);
        cachedConfig = filtered;
        cachedAt = now;
        return filtered;
    }

    /** 按当前登录态过滤 sites 与 lives，返回新 JSONObject，不改原对象 */
    public static JSONObject apply(JSONObject src) {
        JSONObject out = cloneJson(src);
        JSONObject auth = src.optJSONObject("tvAuth");
        if (auth == null) return out;
        Set<String> locked = new HashSet<String>();
        JSONArray lk = auth.optJSONArray("locked");
        if (lk != null) for (int i = 0; i < lk.length(); i++) locked.add(lk.optString(i, ""));
        JSONObject allow = auth.optJSONObject("allow");
        String u = loggedUser;
        for (String field : new String[]{"sites", "lives"}) {
            JSONArray arr = src.optJSONArray(field);
            if (arr == null) continue;
            JSONArray keep = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String name = item.optString("name", "");
                if (!locked.contains(name)) { keep.put(item); continue; }
                if (u.isEmpty() || allow == null) continue;
                JSONArray users = allow.optJSONArray(name);
                if (users == null) continue;
                for (int k = 0; k < users.length(); k++) {
                    if (u.equals(users.optString(k, ""))) { keep.put(item); break; }
                }
            }
            // Android 版 org.json.JSONObject.put 声明受检 JSONException；字段与值都是本方法内构造的，不可能失败
            try { out.put(field, keep); } catch (Exception ignored) {}
        }
        return out;
    }

    /** 状态串，供 /status 与日志使用 */
    public static JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            o.put("secv2_ready", SecureConfig.ready());
            o.put("handshake", SecureLinkV2.sessionValid());
            o.put("endpoint", SecureLinkV2.endpoint());
            o.put("sid_len", SecureLinkV2.sid().length());
            o.put("user", loggedUser);
            o.put("config_cached", cachedConfig != null);
            o.put("proxy_port", ShardMeta.PROXY_PORT);
            o.put("api_url", ShardMeta.LOCAL_API_URL);
        } catch (Exception ignored) {}
        return o;
    }

    private static JSONObject cloneJson(JSONObject src) {
        try { return new JSONObject(src.toString()); }
        catch (Exception e) { return new JSONObject(); }
    }

    private static JSONObject fetch(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0");
            InputStream in = c.getInputStream();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            in.close();
            return new JSONObject(new String(b.toByteArray(), "UTF-8"));
        } catch (Exception e) {
            SecLog.w("TvAuthFilter", "fetch failed " + url + " : " + e.getMessage());
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
