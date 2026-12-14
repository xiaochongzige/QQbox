package com.github.catvod.spider;

import android.app.Activity;
import android.util.Log;

/**
 * 宿主侧占位（影子）类 —— fix12
 *
 * 后台动态下发的 spider jar 内含同名类 com.github.catvod.spider.DanmakuSearchButton，
 * 它通过 Application.ActivityLifecycleCallbacks 监听播放器页面 onResume，
 * 500ms 后往播放器 decorView 里注入一个自绘圆形搜索按钮（即竖屏视频上的"白圈"），
 * 点击后弹出 DanmakuSearchDialog 半屏弹幕搜索窗口。
 *
 * 宿主 JarLoader 用 DexClassLoader(jar, ..., hostClassLoader) 加载 jar，
 * Android 类加载为双亲委派（parent-first），因此宿主 APK 内置同名类会
 * 屏蔽（shadow）jar 内的实现 —— jar 里所有对该类的引用都会解析到本占位类，
 * 注入与弹窗全部变成空操作，且不会破坏 jar 其余弹幕数据功能（Danmaku 类不动）。
 *
 * 方法签名与 jar 内实现保持一致，避免 NoSuchMethodError。
 */
public final class DanmakuSearchButton {

    private static final String TAG = "DanmakuStub";

    public DanmakuSearchButton(Activity activity) {
        Log.i(TAG, "danmu_search_button_stubbed_fix12");
    }

    /** jar 在 onActivityResumed 回调里调用，原本 500ms 后 inject() 注入白圈按钮 */
    public void startMonitoring() {
        // no-op：不再注入任何 View
    }

    /** jar 的 Danmaku 类在取当前播放标题时调用；返回空串与 jar 内 activity==null 的兜底一致 */
    public static String playingTitle() {
        return "";
    }

    /** 同上，取当前播放集数 */
    public static String playingEpisode() {
        return "";
    }
}
