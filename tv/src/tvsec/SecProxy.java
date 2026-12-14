package tvsec;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;

/**
 * 极简本地 HTTP 代理，只用 JDK 类，避免与 TV APK 自带 NanoHTTPD(9978) 抢端口或撞依赖。
 * 绑定 127.0.0.1:9979（ShardMeta.PROXY_PORT），只服务本机。
 *
 * 路由：
 *   GET /api.json             → tvAuth 过滤后的 TVBox 配置
 *   GET /login?u=..&p=..      → 登录，返回 {"ok":true,"user":".."}
 *   GET /logout               → 退出登录
 *   GET /status               → secv2 握手/会话/用户状态
 *
 * 每请求一线程（NanoHTTPD 同款模型），本地并发量小，瓶颈不在此。
 */
public final class SecProxy {
    private SecProxy() {}

    private static volatile ServerSocket server = null;
    private static volatile Thread acceptThread = null;

    public static synchronized boolean start() {
        if (server != null) return true;
        try {
            final ServerSocket ss = new ServerSocket(
                    ShardMeta.PROXY_PORT, 16, InetAddress.getByName("127.0.0.1"));
            server = ss;
            acceptThread = new Thread(new Runnable() {
                @Override public void run() {
                    while (!ss.isClosed()) {
                        try {
                            final Socket s = ss.accept();
                            new Thread(new Runnable() {
                                @Override public void run() { handle(s); }
                            }, "SecProxy-Worker").start();
                        } catch (Exception e) {
                            if (!ss.isClosed()) SecLog.w("SecProxy", "accept: " + e.getMessage());
                        }
                    }
                }
            }, "SecProxy-Accept");
            acceptThread.setDaemon(true);
            acceptThread.start();
            SecLog.i("SecProxy", "listening 127.0.0.1:" + ShardMeta.PROXY_PORT);
            return true;
        } catch (Exception e) {
            SecLog.e("SecProxy", "start failed: " + e.getMessage());
            server = null;
            return false;
        }
    }

    public static synchronized void stop() {
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        server = null;
    }

    private static void handle(Socket s) {
        try {
            s.setSoTimeout(8000);
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String line = r.readLine();
            if (line == null || !line.startsWith("GET ")) { reply(s, 400, "text/plain", "bad request"); return; }
            String[] parts = line.split(" ");
            String target = parts.length > 1 ? parts[1] : "/";
            String path = target, query = "";
            int q = target.indexOf('?');
            if (q >= 0) { path = target.substring(0, q); query = target.substring(q + 1); }
            // 丢弃剩余请求头
            while ((line = r.readLine()) != null && !line.isEmpty()) { /* skip */ }

            if ("/api.json".equals(path)) {
                // 启动竞态兜底：Config.url 已注入时后台配置可能还在预热，
                // 短轮询等它就绪（最多 12*250ms=3s），避免原生侧收到 502 后提示"配置取得失败"
                org.json.JSONObject cfg = null;
                for (int i = 0; i < 12; i++) {
                    cfg = TvAuthFilter.config();
                    if (cfg != null) break;
                    try { Thread.sleep(250); } catch (InterruptedException e) { break; }
                }
                if (cfg == null) { reply(s, 502, "text/plain", "config unavailable"); return; }
                reply(s, 200, "application/json; charset=utf-8", cfg.toString());
            } else if ("/login".equals(path)) {
                String u = param(query, "u"), p = param(query, "p");
                boolean ok = TvAuthFilter.login(u, p);
                reply(s, ok ? 200 : 403, "application/json; charset=utf-8",
                        "{\"ok\":" + ok + ",\"user\":\"" + esc(TvAuthFilter.user()) + "\"}");
            } else if ("/logout".equals(path)) {
                TvAuthFilter.logout();
                reply(s, 200, "application/json; charset=utf-8", "{\"ok\":true}");
            } else if ("/status".equals(path)) {
                reply(s, 200, "application/json; charset=utf-8", TvAuthFilter.status().toString());
            } else {
                reply(s, 404, "text/plain", "not found");
            }
        } catch (Exception e) {
            SecLog.w("SecProxy", "handle: " + e.getMessage());
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static String param(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String kv : query.split("&")) {
            int i = kv.indexOf('=');
            if (i < 0) continue;
            if (key.equals(kv.substring(0, i))) {
                try { return URLDecoder.decode(kv.substring(i + 1), "UTF-8"); }
                catch (Exception e) { return kv.substring(i + 1); }
            }
        }
        return "";
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static void reply(Socket s, int code, String type, String body) throws Exception {
        byte[] b = body.getBytes("UTF-8");
        String reason = code == 200 ? "OK" : code == 400 ? "Bad Request"
                      : code == 403 ? "Forbidden" : code == 404 ? "Not Found"
                      : code == 502 ? "Bad Gateway" : "Error";
        OutputStream o = s.getOutputStream();
        o.write(("HTTP/1.1 " + code + " " + reason + "\r\n"
               + "Content-Type: " + type + "\r\n"
               + "Content-Length: " + b.length + "\r\n"
               + "Cache-Control: no-store\r\n"
               + "Connection: close\r\n\r\n").getBytes("US-ASCII"));
        o.write(b);
        o.flush();
    }
}
