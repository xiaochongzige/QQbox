package tvsec;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * TV 端唯一接入点。在 Application.onCreate 里调用 initAsync(ctx) 即可：
 *
 *   @Override public void onCreate() {
 *       super.onCreate();
 *       tvsec.SecBootstrap.initAsync(this);
 *   }
 *
 * 挂载 api_url：TV 版配置地址存 KV["api_url"]（CatTV 仓库 KVKeys.kt:4）。
 * 本类把 ShardMeta.LOCAL_API_URL 写入 SharedPreferences 供 smali/源码层读取，
 * 同时暴露 apiUrl() 让二开层直接取值，避免后台域名出现在任何持久化明文里。
 */
public final class SecBootstrap {
    private SecBootstrap() {}

    private static volatile boolean done = false;
    private static volatile boolean success = false;
    private static volatile String lastError = "";

    public static boolean isDone() { return done; }
    public static boolean isSuccess() { return success; }
    public static String lastError() { return lastError; }
    public static String apiUrl() { return ShardMeta.LOCAL_API_URL; }

    public static void initAsync(final Context ctx) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() { init(ctx); }
        }, "SecV2-Bootstrap");
        t.setDaemon(true);
        t.start();
    }

    /**
     * attachBaseContext 阶段的同步初始化：抢在 TV 原生读 Config.url 之前
     * 把后台 ini 下发的地址写进 Room Config 表与 config_<type> 偏好。
     * 失败不阻塞启动，onCreate 里的 initAsync 会重试。
     */
    public static synchronized void initEarly(final Context base) {
        // 网络必须在子线程：主线程 HttpURLConnection 会抛 NetworkOnMainThreadException
        // （真机实测 "handshake failed: null"）。主线程只 join 等待，不碰 socket。
        Thread worker = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    if (!SecureConfig.init(base)) return;
                    if (!SecureLinkV2.handshake()) return;
                    if (BackendIni.fetch() == null) return;
                    String r = SecConfigInject.injectBackend(base, BackendIni.appJson(),
                            BackendIni.appJsonB().isEmpty()
                                    ? BackendIni.appJson() : BackendIni.appJsonB(),
                            BackendIni.appJsonC());
                    SecLog.i("SecBootstrap", "early backend config " + r);
                } catch (Throwable t) {
                    SecLog.w("SecBootstrap", "initEarly: " + t.getClass().getSimpleName()
                            + " " + t.getMessage());
                }
            }
        }, "SecV2-EarlyBind");
        worker.setDaemon(true);
        worker.start();
        try { worker.join(3000); } catch (InterruptedException ignored) {}
    }

    /** 同步初始化；失败可重试，任一环节失败 → success=false，门禁页不放行 */
    public static synchronized boolean init(Context rawCtx) {
        done = false; success = false; lastError = "";
        try {
            Context ctx = rawCtx.getApplicationContext();
            // 1 代理优先且幂等：SecApplication.attachBaseContext 已起一次，这里只做兜底
            if (!SecProxy.start()) { lastError = "proxy"; return false; }
            // 2 证书绑定 / 分片重组 / 端点派生，纯本地计算
            if (!SecureConfig.init(ctx)) { lastError = "config"; return false; }
            // 3 仅当 initEarly 没拿到后台地址时，才写本地代理兜底，
            //   避免把 initEarly 已写好的后台地址覆盖回 127.0.0.1
            if (!BackendIni.ready()) {
                String early = SecConfigInject.inject(ctx);
                SecLog.i("SecBootstrap", "fallback config injected via "
                        + (early == null ? "none" : early));
            }
            // 4 secv2 握手 → 取后台 ini 下发的真实接口地址
            if (!SecureLinkV2.handshake()) { lastError = "handshake"; return false; }
            if (BackendIni.fetch() == null) { lastError = "ini"; return false; }
            // 5 用后台地址覆盖兜底地址：设置页「点播」显示 ini.app_json，
            //   多仓地址 ini.app_jsonc 作为另一条 Config 记录由 TV 原生 Depot 加载器展开
            String backend = SecConfigInject.injectBackend(ctx, BackendIni.appJson(),
                    BackendIni.appJsonB().isEmpty() ? BackendIni.appJson() : BackendIni.appJsonB(),
                    BackendIni.appJsonC());
            if (backend == null) { lastError = "backend config inject"; return false; }
            SecLog.i("SecBootstrap", "backend config " + backend);
            // 6 预热代理 /api.json（内容取自 ini.app_json，不再是本地演示配置）
            if (TvAuthFilter.config() == null) { lastError = "config fetch"; return false; }
            writeApiUrl(ctx);
            guardBackendConfig(ctx);
            success = true;
            SecLog.i("SecBootstrap", "ready " + TvAuthFilter.status().toString()
                    + " backend=" + BackendIni.appJson() + " depot=" + BackendIni.appJsonC());
            return true;
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            SecLog.e("SecBootstrap", "init failed " + lastError);
            return false;
        } finally {
            done = true;
        }
    }

    /** 写后台下发地址；ep_http、build_id、master 等一律不落盘。
     *  不再回调 inject(ctx)，避免把 127.0.0.1 的兜底地址写回 Config 表。 */
    private static void writeApiUrl(Context ctx) {
        String url = BackendIni.appJson().isEmpty()
                ? ShardMeta.LOCAL_API_URL : BackendIni.appJson();
        SharedPreferences sp = ctx.getSharedPreferences("cattv_sec", Context.MODE_PRIVATE);
        sp.edit().putString("api_url", url).apply();
    }

    /**
     * TV 原生启动时会用内存里缓存的旧 Config 再调一次 Config.update()，
     * 把 config_0 写回 127.0.0.1 并重新插入记录（真机设置页实测）。
     * 启动后短时间内重复覆盖几次，保证最终态是后台 ini 下发的地址。
     * 复杂度 O(1) × 3，只在冷启动执行一次，6.5 秒后线程结束。
     */
    private static void guardBackendConfig(final Context ctx) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                long[] delays = {1200, 3000, 6500};
                for (long d : delays) {
                    try { Thread.sleep(d); } catch (InterruptedException e) { return; }
                    String r = SecConfigInject.injectBackend(ctx, BackendIni.appJson(),
                            BackendIni.appJsonB().isEmpty()
                                    ? BackendIni.appJson() : BackendIni.appJsonB(),
                            BackendIni.appJsonC());
                    SecLog.i("SecBootstrap", "backend guard " + (r == null ? "FAIL" : "OK"));
                }
            }
        }, "SecV2-ConfigGuard");
        t.setDaemon(true);
        t.start();
    }

    public static String readApiUrl(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("cattv_sec", Context.MODE_PRIVATE);
        return sp.getString("api_url", ShardMeta.LOCAL_API_URL);
    }
}
