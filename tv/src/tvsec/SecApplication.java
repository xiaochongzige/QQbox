package tvsec;

import android.content.Context;

import com.fongmi.android.tv.App;

/**
 * TV APK 的启动挂载点。
 *
 * AndroidManifest.xml 的 &lt;application android:name&gt; 原本是 com.fongmi.android.tv.App；
 * 构建时由 build_tv.py 调 axml_app.Axml.set_app_name 改指向本类。
 *
 * 原 App 经 R8 优化后 onCreate()/attachBaseContext() 都是 final（真机 LinkageError 实测），
 * 构建阶段由 dex_unfinal.py 清掉这两个方法的 ACC_FINAL 位（uleb 字节 0x11→0x1，
 * 并重算 dex SHA1 signature 与 adler32 checksum），因此这里可以安全覆盖两个生命周期方法。
 *
 * 竞态实测：原 App.onCreate 会在约 160ms 内异步发起 Config.url 请求，
 * 而 secv2 握手需约 400ms。若代理在握手之后才起，原生请求会 ECONNREFUSED 并提示
 * "配置取得失败"。所以代理必须在 attachBaseContext（Application 最早可插入点）就监听。
 */
public final class SecApplication extends App {

    @Override
    protected void attachBaseContext(Context base) {
        // 只依赖 JDK 网络类，不需要 Context 初始化完成；先监听再交给父类
        SecProxy.start();
        // 关键：TV 原生在 App.onCreate 后约 160ms 就把 Config.url 读进内存单例，
        // 之后改数据库/偏好都不会反映到设置页。所以必须在 super.attachBaseContext
        // 之前同步跑完「分片重组 → secv2 握手 → ini → 写后台地址」，全程约 600ms。
        SecBootstrap.initEarly(base);
        super.attachBaseContext(base);
    }

    @Override
    public void onCreate() {
        super.onCreate();              // 原 App 初始化：Room / 网络栈 / 二开层
        SecBootstrap.initAsync(this);  // 证书绑定 → 注入订阅地址 → 握手 → 预热配置
        // 设置页五板块重组：注册生命周期回调，在设置页 onResume 后原地改 View 树
        SettingSections.install(this);
    }
}
