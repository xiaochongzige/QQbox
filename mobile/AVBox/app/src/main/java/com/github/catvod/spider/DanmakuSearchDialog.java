package com.github.catvod.spider;

import android.app.Activity;
import android.util.Log;

/**
 * 宿主侧占位（影子）类 —— fix12
 *
 * 屏蔽后台动态下发 spider jar 内的同名类 DanmakuSearchDialog
 * （半屏 AlertDialog：彩色"支持平台"文案 + 请输入关键词输入框 + 弹幕搜索按钮）。
 *
 * jar 内三处调用路径全部经由双亲委派解析到本占位类，弹窗成为空操作：
 *  1. DanmakuSearchButton.inject() 注入的白圈按钮 onClick
 *  2. Danmaku.showDanmakuSearchDialog()（本地代理 do=danmaku_search 触发）
 *  3. merge/IIl1llI11I1IlIlIl/llIl11IllIIlII 推送分支
 *
 * 方法签名与 jar 内实现保持一致，避免 NoSuchMethodError。
 */
public final class DanmakuSearchDialog {

    private static final String TAG = "DanmakuStub";

    public DanmakuSearchDialog(Activity activity) {
        Log.i(TAG, "danmu_search_dialog_stubbed_fix12");
    }

    /** jar 内唯一的弹窗入口 show(String) */
    public void show(String keyword) {
        // no-op：不再弹出半屏弹幕搜索窗口
    }
}
