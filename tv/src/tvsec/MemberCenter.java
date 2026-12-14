package tvsec;

import org.json.JSONObject;

/**
 * 个人中心 → 后台会员通道。
 *
 * 后端 PHP 零改动：复用 secv2 会话与 api.php 的 act 分发。
 *   user_logon  登录，参数 account / password / app
 *   user_reg    注册，参数 user / password / name / app
 *   get_vip     会员校验，参数 token / app
 *   get_info    会员信息，参数 token / app
 *
 * api.php 把解密后的业务参数并回 $_REQUEST/$_GET，extend/api/app.php 用
 * appid 加载 $app_res，因此 extra 里必须带 app=SecureConfig.appid()。
 * out() 在 V2 会话下输出 {"code":200,"msg":...}，由 SecureLinkV2.parseVerified
 * 验签解密后直接返回。
 */
public final class MemberCenter {
    private MemberCenter() {}

    private static volatile String user = "";
    private static volatile String token = "";
    private static volatile String vip = "";
    private static volatile String lastMsg = "未登录";

    public static String user() { return user; }
    public static String token() { return token; }
    public static String vip() { return vip; }
    public static String lastMsg() { return lastMsg; }
    public static boolean loggedIn() { return !token.isEmpty(); }

    /** 线程内跑网络，禁止在 UI 线程直接调用 */
    public static synchronized JSONObject login(String account, String pwd) {
        try {
            JSONObject extra = new JSONObject();
            extra.put("app", SecureConfig.appid());
            extra.put("account", account);
            extra.put("password", pwd);
            extra.put("markcode", SecureConfig.certDigest());
            JSONObject r = SecureLinkV2.call("user_logon", extra);
            lastMsg = describe(r, "登录");
            if (r == null || r.optInt("code", 0) != 200) return r;
            Object msg = r.opt("msg");
            if (msg instanceof JSONObject) {
                JSONObject m = (JSONObject) msg;
                token = m.optString("token", "");
                JSONObject info = m.optJSONObject("info");
                if (info != null) {
                    user = info.optString("user", account);
                    vip = info.optString("vip", "");
                } else {
                    user = account;
                }
            } else {
                user = account;
            }
            lastMsg = "登录成功：" + user;
            SecLog.i("MemberCenter", lastMsg);
            return r;
        } catch (Exception e) {
            lastMsg = "登录失败：" + e.getMessage();
            SecLog.w("MemberCenter", lastMsg);
            return null;
        }
    }

    public static synchronized JSONObject register(String account, String pwd, String name) {
        try {
            JSONObject extra = new JSONObject();
            extra.put("app", SecureConfig.appid());
            extra.put("user", account);
            extra.put("password", pwd);
            extra.put("name", name.isEmpty() ? account : name);
            extra.put("markcode", SecureConfig.certDigest());
            JSONObject r = SecureLinkV2.call("user_reg", extra);
            lastMsg = describe(r, "注册");
            SecLog.i("MemberCenter", lastMsg);
            return r;
        } catch (Exception e) {
            lastMsg = "注册失败：" + e.getMessage();
            SecLog.w("MemberCenter", lastMsg);
            return null;
        }
    }

    /** 用登录 token 校验会员状态；无 token 时返回 null，不发请求 */
    public static synchronized JSONObject checkVip() {
        if (token.isEmpty()) { lastMsg = "请先登录"; return null; }
        try {
            JSONObject extra = new JSONObject();
            extra.put("app", SecureConfig.appid());
            extra.put("token", token);
            JSONObject r = SecureLinkV2.call("get_vip", extra);
            lastMsg = describe(r, "会员校验");
            return r;
        } catch (Exception e) {
            lastMsg = "会员校验失败：" + e.getMessage();
            return null;
        }
    }

    public static synchronized String summary() {
        if (token.isEmpty()) return "未登录 · 登录后可用后台会员权限";
        String v = vip.isEmpty() ? "" : (" · 会员到期 " + vip);
        return "账号 " + user + v + "\n" + lastMsg;
    }

    public static synchronized void logout() {
        user = ""; token = ""; vip = ""; lastMsg = "已退出登录";
        // tvAuth 权限过滤同时回落匿名态，避免会员退出后仍看到 VIP 线路
        TvAuthFilter.logout();
    }

    /**
     * sl_out_v2 对非 200 统一回 'request rejected'（include/secure_link.php:168），
     * 真实原因只在 code 里。这里按后台 include/lang/lang_msg.php 把 code 还原成中文，
     * 不泄露密钥、域名与会话号。
     */
    private static String codeText(int code) {
        switch (code) {
            case 200: return "成功";
            case 201: return "失败";
            case 100: return "请绑定应用ID";
            case 101: return "应用不存在";
            case 102: return "应用已关闭";
            case 103: return "已关闭登录/注册";
            case 104: return "签名为空";
            case 105: return "数据过期";
            case 106: return "签名有误";
            case 107: return "数据为空";
            case 110: return "请填写账号";
            case 111: return "请填写密码";
            case 112: return "请填写机器码";
            case 113: return "账号密码不正确";
            case 114: return "账号已被禁用";
            case 115: return "账号已存在";
            case 116: return "账号不合法";
            case 117: return "注册频率过快";
            case 118: return "邀请人不存在";
            case 119: return "密码不合法（6-18 位）";
            case 125: return "TOKEN为空";
            case 127: return "TOKEN不存在或已失效";
            case 163: return "该应用不允许此种登录方式";
            case 164: return "该应用不允许当前操作";
            default:  return "";
        }
    }

    /** 把后台 code/msg 转成 UI 可读文案，不泄露密钥、域名与会话号 */
    private static String describe(JSONObject r, String action) {
        if (r == null) return action + "失败：后台不可达或验签未通过";
        int code = r.optInt("code", 0);
        Object m = r.opt("msg");
        String s = (m instanceof String) ? (String) m : (m == null ? "" : m.toString());
        if (s.length() > 120) s = s.substring(0, 120);
        // 非 200 统一文案无信息量，用后台错误码表覆盖
        String text = codeText(code);
        if (code != 200 && !text.isEmpty()) s = text;
        if (s.isEmpty()) s = text;
        return action + (code == 200 ? "成功" : "失败(" + code + ")") + (s.isEmpty() ? "" : "：" + s);
    }
}
