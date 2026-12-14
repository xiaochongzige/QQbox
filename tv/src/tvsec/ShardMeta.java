package tvsec;

/**
 * 分片元数据 —— TV 端注入后的实际路径。
 *
 * 与手机端 ShardMeta 的常量（EPOCH/N/ORDER/IDS/DEX_CLASS）完全一致，
 * 仅 PATH 不同：tv_patch.py 把 donor 的 classes8.dex 改名为 classes10.dex，
 * 避免覆盖 TV APK 自带的 classes8.dex。
 *
 * 载体来源（手机端线上包 build_1.apk 实测）：
 *   assets/sec/a/n0.dat              305B
 *   assets/fonts/n1.dat              305B
 *   res/IT.dat                       334B  (raw 资源名 "IT")
 *   assets/lib/arm64-v8a/libn3.so    305B
 *   assets/cache/n4.dex              317B  (伪装 dex，前 12B 是 magic+len)
 *   classes10.dex                   2648B  (真 dex，ShardDex.value())
 */
public final class ShardMeta {
    private ShardMeta() {}

    public static final int EPOCH = 1;
    public static final int N = 6;

    /** 物理位置 → 逻辑分片序号的乱序表 */
    public static final int[] ORDER = {3, 0, 5, 2, 4, 1};

    public static final String[] IDS = {
        "ep_https", "ep_http", "api_path", "hs_act", "appid", "appkey",
        "build_id", "epoch", "master", "verify", "pin"
    };

    public enum Loc { ASSET, RAW, DEX }

    public static final Loc[] LOC = {
        Loc.ASSET, Loc.ASSET, Loc.RAW, Loc.ASSET, Loc.ASSET, Loc.DEX
    };

    public static final String[] PATH = {
        "assets/sec/a/n0.dat",
        "assets/fonts/n1.dat",
        "res/IT.dat",
        "assets/lib/arm64-v8a/libn3.so",
        "assets/cache/n4.dex",
        "classes10.dex"
    };

    /**
     * 真 dex 载体里的类，反射取其静态 value() 得到 Base64 容器。
     * 实测字节码：const-string v0,<常量> / const/4 v1,#1 / invoke-virtual substring /
     * move-result-object v0 / return-object v0，即 value() = 常量.substring(1)，
     * 返回 1792 字符纯 Base64，DEFAULT 解码得 1344 字节容器（头 a7 5c 00 0b）。
     */
    public static final String DEX_CLASS = "com.github.avbox.osc.sec.ShardDex";

    /** 伪装 dex 载体的文件名后缀：前 12 字节 magic(8)+len(4) 需剥离 */
    public static final String FAKE_DEX_SUFFIX = "n4.dex";

    /**
     * 本地代理端口。TV APK 自带 NanoHTTPD 占 9978（RemoteServer.kt:391），
     * 故 secv2 代理另起 9979，避免端口冲突；/proxy?do=live 等原有路由仍由 9978 提供。
     */
    public static final int PROXY_PORT = 9979;

    /** 注入后 api_url 的唯一持久化值：不含后台域名 */
    public static final String LOCAL_API_URL = "http://127.0.0.1:" + PROXY_PORT + "/api.json";
}
