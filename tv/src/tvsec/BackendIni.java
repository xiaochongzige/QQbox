package tvsec;

import org.json.JSONObject;

/**
 * 后台 ini 下发的真实接口地址。
 *
 * secv2 握手成功后调用 act=ini，后台返回解密后的 {"code":200,"msg":{...}}。
 * 与手机端同源的三个字段：
 *   app_json  = 点播配置地址（后台"默认接口"）
 *   app_jsonb = 备用接口地址
 *   app_jsonc = 多仓接口地址（后台"多仓接口"）
 *
 * 这些地址只在运行时从后台取，不写进 APK，也不写死域名。
 * 缓存只在进程内，冷启动重新取一次，后台改配置后重启 App 即生效。
 */
public final class BackendIni {
    private BackendIni() {}

    private static volatile String appJson = "";
    private static volatile String appJsonB = "";
    private static volatile String appJsonC = "";
    private static volatile long fetchedAt = 0;

    public static String appJson() { return appJson; }
    public static String appJsonB() { return appJsonB; }
    public static String appJsonC() { return appJsonC; }
    public static long fetchedAt() { return fetchedAt; }
    public static boolean ready() { return !appJson.isEmpty() || !appJsonC.isEmpty(); }

    /** @return ini 的 msg 对象；失败返回 null，不抛异常拖垮启动链 */
    public static synchronized JSONObject fetch() {
        JSONObject ini = SecureLinkV2.call("ini");
        if (ini == null) return null;
        JSONObject msg = ini.optJSONObject("msg");
        if (msg == null) return null;
        appJson = msg.optString("app_json", "");
        appJsonB = msg.optString("app_jsonb", "");
        appJsonC = msg.optString("app_jsonc", "");
        fetchedAt = System.currentTimeMillis();
        SecLog.i("BackendIni", "ini app_json=" + appJson
                + " app_jsonc=" + appJsonC + " app_jsonb=" + appJsonB);
        return msg;
    }
}
