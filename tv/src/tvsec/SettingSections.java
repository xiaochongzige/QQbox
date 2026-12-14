package tvsec;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 设置界面改版：五个板块 + 去除自定义输入 + 四卡入口 + 播放参数平铺。
 *
 * 不改 dex 字节码（除注入层自身）、不改二进制 AXML、不改 PHP。通过
 * Application.ActivityLifecycleCallbacks 在设置页 onResume 之后对已加载的
 * View 树做原地重组：把原有条目行 detach 后重新 attach 到新的板块容器，
 * View 对象本身不变，原有 OnClickListener / 开关状态 / 焦点行为全部保留。
 *
 * v1.5：
 *  - 右侧 2x2 入口卡拉到与左侧个人中心大卡同一底边（post 测高后对齐）；
 *  - 四个入口卡只显示板块名并居中，整块可点（去掉进入提示与底部标题条）；
 *  - 播放参数不再作为二级入口：直接进入原生 SettingPlayerActivity，把
 *    弹幕设置 / 聚合搜索两行注入其容器，与原生 9 项功能同级平铺。
 *
 * v1.7（首帧闪旧界面修复）：
 *  - probe 命中即在 draw 之前把原条目容器设为 INVISIBLE 并刷新 decor 背景，
 *    重组完成才恢复 VISIBLE，原生旧界面一帧都不绘制；
 *  - 用「连续两帧子行数稳定」替代固定 300ms postDelayed 等动态条目；
 *  - 播放设置宿主页同样用预隐藏 + 容器就绪判据替代固定 200ms 延时。
 */
public final class SettingSections implements Application.ActivityLifecycleCallbacks {

    private static final String TAG_ROOT = "tvsec_sections_v4";
    private static final String TAG_HOST = "tvsec_player_host_v1";
    private static final String PLAYER_HOST =
            "com.fongmi.android.tv.ui.activity.SettingPlayerActivity";
    private static final String[] NAMES = {
            "个人中心", "订阅管理", "播放设置", "个性设置", "关于软件"
    };

    /** 参考图配色：蓝灰页面 / 深蓝卡片 / 更深标题条 */
    private static final int BG_PAGE = 0xFF3C5069;
    private static final int BG_CARD = 0xFF2F4258;
    private static final int BG_TITLE = 0xFF22303F;
    private static final int TXT_MAIN = 0xFFDCE9FF;
    private static final int TXT_SUB = 0xFFAFC2D8;

    /** 已打开的参数设定窗口，Activity 销毁时统一 dismiss，避免 WindowLeaked */
    private static final List<SectionWindow> WINDOWS = new ArrayList<SectionWindow>();

    /** 已知条目 id → 板块下标；未命中的按文本再判一次，仍不中则归到个性设置 */
    private static final Map<String, Integer> BY_ID = new HashMap<String, Integer>();
    static {
        for (String k : Arrays.asList("vod", "live", "wall", "vodUrl", "liveUrl", "wallUrl",
                "vodHome", "vodHistory", "liveHome", "liveHistory", "wallDefault", "wallRefresh")) {
            BY_ID.put(k, 1);
        }
        for (String k : Arrays.asList("player", "danmaku")) BY_ID.put(k, 2);
        for (String k : Arrays.asList("uiStyle", "classicPersonal", "personal", "incognito",
                "doh", "debugLog", "backupRestore", "restart", "cache")) BY_ID.put(k, 3);
        BY_ID.put("version", 4);
    }

    private static final String[][] BY_TEXT = {
            {"聚合搜索", "2"},
            {"首页模式", "3"}, {"全屏筛选", "3"}, {"桌面图标", "3"},
            {"MDBlist", "3"}, {"MDBList", "3"}, {"MDB", "3"},
            {"经典个性设置", "3"}, {"海报个性设置", "3"}, {"无痕模式", "3"},
            {"DoH", "3"}, {"DOH", "3"}, {"调试日志", "3"}, {"备份恢复", "3"},
            {"强制重启", "3"}, {"缓存", "3"},
            {"版本", "4"}
    };

    public static void install(Application app) {
        app.registerActivityLifecycleCallbacks(new SettingSections());
        SecLog.i("SettingSections", "callbacks installed");
    }

    @Override public void onActivityResumed(final Activity a) {
        // 播放参数原生页被复用为「播放设置」窗口：在它自己的 Activity 里注入另外两行，
        // 9 项原生功能不需要重实现，View 与监听器全由原生代码持有。
        if (PLAYER_HOST.equals(a.getClass().getName())) {
            onPlayerHostResumed(a);
            return;
        }
        try {
            final int vodId = a.getResources().getIdentifier("vod", "id", a.getPackageName());
            if (vodId == 0) return;
            // 真机上设置页是独立 SettingActivity（不是 HomeActivityV2 内的面板），
            // onActivityResumed 时 View 树已加载完，处于首帧 draw 之前。
            final View decor = a.getWindow().getDecorView();
            decor.getViewTreeObserver().addOnGlobalLayoutListener(
                    new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                        @Override public void onGlobalLayout() { probe(a, decor, vodId); }
                    });
            SecLog.i("SettingSections", "layout watcher installed on " + a.getClass().getName());
            // 立即探测一次；listener 只作 View 树晚到 / 动态条目补齐后的兜底。
            // probe 在命中当帧就隐藏原条目容器，所以两条路径都不会画出旧界面。
            probe(a, decor, vodId);
        } catch (Throwable t) {
            SecLog.w("SettingSections", "install: " + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    /** 播放参数原生页：首帧前隐藏 content，等原生 9 行容器就绪再注入并显示 */
    private static void onPlayerHostResumed(final Activity a) {
        final View decor = a.getWindow().getDecorView();
        final ViewGroup content = (ViewGroup) decor.findViewById(android.R.id.content);
        if (content != null) content.setVisibility(View.INVISIBLE);
        decor.setBackgroundColor(BG_PAGE);
        final int[] frames = {0};
        decor.post(new Runnable() {
            @Override public void run() {
                frames[0]++;
                ViewGroup list = findPlayerHostList(decor);
                // 原生 onCreate 的动态 addView 未完成时不注入；最多等 8 帧后按现状处理
                if (list == null && frames[0] < 8) { decor.post(this); return; }
                try { mountPlayerHost(a, decor); }
                catch (Throwable t) {
                    SecLog.e("SettingSections", "mountPlayerHost: " + t.getClass().getSimpleName()
                            + " " + t.getMessage());
                } finally {
                    if (content != null) content.setVisibility(View.VISIBLE);
                    SecLog.i("SettingSections", "player host revealed, wait_frames=" + frames[0]);
                }
            }
        });
    }

    private static void mountPlayerHost(Activity a, View decor) {
        ViewGroup list = findPlayerHostList(decor);
        if (list == null) {
            SecLog.w("SettingSections", "player host list not located");
            return;
        }
        if (TAG_HOST.equals(list.getTag())) return;
        list.setTag(TAG_HOST);
        decor.setBackgroundColor(BG_PAGE);

        // 与其它三个窗口一致的标题，插在原生 9 行之上
        TextView title = new TextView(a);
        title.setText(NAMES[2]);
        title.setTextColor(TXT_MAIN);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        title.setGravity(Gravity.CENTER);
        list.addView(title, 0);                       // 让容器生成自己的默认 LayoutParams
        ViewGroup.MarginLayoutParams tlp = (ViewGroup.MarginLayoutParams) title.getLayoutParams();
        tlp.topMargin = dp(a, 6);
        tlp.bottomMargin = dp(a, 12);
        title.setLayoutParams(tlp);

        SectionWindow w = findWindow(NAMES[2]);
        int injected = w == null ? 0 : w.attachHostRows(a, list, 1);
        SecLog.i("SettingSections", "player host mounted, native_rows=9, injected_rows="
                + injected + ", section=" + NAMES[2]);
    }

    /** ScrollView 下第一个 >=9 个子行的纵向容器，即播放参数原生页的内容根 */
    private static ViewGroup findPlayerHostList(View v) {
        if (!(v instanceof ViewGroup)) return null;
        ViewGroup g = (ViewGroup) v;
        ViewParent p = g.getParent();
        String pn = p == null ? "" : p.getClass().getName();
        if (g.getChildCount() >= 9
                && (pn.endsWith("ScrollView") || pn.endsWith("NestedScrollView"))
                && (g instanceof LinearLayout || g.getClass().getName().endsWith("LinearLayoutCompat"))) {
            return g;
        }
        for (int i = 0; i < g.getChildCount(); i++) {
            ViewGroup r = findPlayerHostList(g.getChildAt(i));
            if (r != null) return r;
        }
        return null;
    }

    private static SectionWindow findWindow(String name) {
        synchronized (WINDOWS) {
            for (SectionWindow w : WINDOWS) {
                if (w != null && name.equals(w.name)) return w;
            }
        }
        return null;
    }

    private static void probe(final Activity a, View decor, int vodId) {
        View vod = decor.findViewById(vodId);
        if (vod == null) return;
        final ViewGroup root = contentRoot(vod);
        if (root == null) {
            SecLog.w("SettingSections", "vod found but content root not located");
            return;
        }
        if (TAG_ROOT.equals(root.getTag())) return;
        root.setTag(TAG_ROOT);

        // 关键：onResume / onGlobalLayout 都在 ViewRootImpl 的 draw 之前，
        // 这里立刻隐藏原生条目容器，系统「Displayed +Xms」那一帧就只会画新版背景色，
        // 不会出现旧网址输入框列表一闪而过的 300ms 空窗。
        root.setVisibility(View.INVISIBLE);
        decor.setBackgroundColor(BG_PAGE);
        SecLog.i("SettingSections", "setting panel detected (hidden), root="
                + root.getClass().getName() + " children=" + root.getChildCount());

        // 用「连续两帧子行数稳定」代替固定 300ms 延时等动态条目
        // （聚合搜索 / 全屏筛选 / 桌面图标）；通常 2 帧 ≈ 33ms 完成重组。
        final int[] last = {-1};
        final int[] frames = {0};
        root.post(new Runnable() {
            @Override public void run() {
                int n = root.getChildCount();
                frames[0]++;
                if ((n < 5 || n != last[0]) && frames[0] < 6) {
                    last[0] = n;
                    root.post(this);
                    return;
                }
                try {
                    rebuild(a, root);
                    root.setVisibility(View.VISIBLE);
                    SecLog.i("SettingSections", "panel revealed, wait_frames=" + frames[0]
                            + ", rows_at_rebuild=" + n);
                } catch (Throwable t) {
                    root.setTag(null);             // 允许下一次布局重试，不静默吞掉失败
                    root.setVisibility(View.VISIBLE);  // 失败也不能留空白页
                    SecLog.e("SettingSections", "rebuild: " + t.getClass().getSimpleName()
                            + " " + t.getMessage());
                }
            }
        });
    }

    /** 从 vod 行向上找到 ScrollView 里的纵向内容容器 */
    private static ViewGroup contentRoot(View v) {
        ViewParent p = v.getParent();
        while (p instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) p;
            // LinearLayoutCompat 继承 ViewGroup（不是 LinearLayout），不能只判 instanceof LinearLayout。
            // 设置页根容器：ScrollView 的直接子、子数 >= 5、LinearLayout 或 LinearLayoutCompat。
            if (g.getChildCount() >= 5
                    && g.getParent() != null
                    && g.getParent().getClass().getName().contains("ScrollView")
                    && (g instanceof LinearLayout
                        || g.getClass().getName().endsWith("LinearLayoutCompat"))) {
                return g;
            }
            p = g.getParent();
        }
        return null;
    }

    private static void rebuild(Activity a, ViewGroup root) {
        // 0 设置页重建时先收掉上一轮的窗口引用，避免 WINDOWS 里堆积失效对象
        synchronized (WINDOWS) {
            for (SectionWindow w : WINDOWS) if (w != null) w.close();
            WINDOWS.clear();
        }

        // 1 快照全部直接子行，再逐个 detach
        List<View> rows = new ArrayList<View>();
        for (int i = 0; i < root.getChildCount(); i++) rows.add(root.getChildAt(i));
        root.removeAllViews();

        // 2 扁平化：把「备份恢复/强制重启」「缓存/版本」这类双条目行容器拆开
        List<View> flat = new ArrayList<View>();
        for (View r : rows) flat.addAll(flatten(a, r));

        // 3 去掉自定义输入：URL 展示框隐藏、整行不可点不可聚焦，右侧历史/主页/刷新图标保留
        for (View r : flat) disableCustomInput(a, r);
        // 订阅管理三行的外层容器也可能挂着「点整行弹输入框」的监听，一并清掉；
        // 子 View（右侧图标）仍独立接收触摸，选择管理功能不受影响。
        List<View> subRows = new ArrayList<View>();
        for (View r : flat) {
            String k = keyOf(a, r);
            if ("vod".equals(k) || "live".equals(k) || "wall".equals(k)) subRows.add(r);
        }
        for (View r : subRows) {
            r.setOnClickListener(null);
            r.setClickable(false);
            r.setFocusable(false);
            r.setFocusableInTouchMode(false);
        }

        // 4 归类
        List<List<View>> groups = new ArrayList<List<View>>();
        for (int i = 0; i < NAMES.length; i++) groups.add(new ArrayList<View>());
        for (View r : flat) groups.get(sectionOf(a, r)).add(r);
        for (int i = 0; i < NAMES.length; i++) {
            StringBuilder sb = new StringBuilder();
            for (View r : groups.get(i)) {
                String s = keyOf(a, r);
                sb.append(s.length() > 26 ? s.substring(0, 26) : s).append('|');
            }
            SecLog.i("SettingSections", "section " + NAMES[i] + " rows="
                    + groups.get(i).size() + " keys=" + sb);
        }

        // 5 参考布局：左侧个人中心大卡不动；右侧 2×2 四卡只放板块名。
        root.setBackgroundColor(BG_PAGE);

        LinearLayout grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.HORIZONTAL);
        grid.setPadding(dp(a, 20), dp(a, 10), dp(a, 20), dp(a, 10));
        root.addView(grid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        SectionWindow[] windows = new SectionWindow[NAMES.length];
        for (int i = 1; i < NAMES.length; i++) {
            // 原条目行已从 root detach，先全部归零 parent，交给窗口按需 attach
            for (View r : groups.get(i)) {
                ViewGroup old = (ViewGroup) r.getParent();
                if (old != null) old.removeView(r);
            }
            windows[i] = new SectionWindow(a, NAMES[i], groups.get(i));
            WINDOWS.add(windows[i]);
        }
        Card[] cards = new Card[NAMES.length];
        for (int i = 0; i < NAMES.length; i++) cards[i] = newCard(a, NAMES[i], windows[i]);

        for (int i = 1; i < NAMES.length; i++) {
            final SectionWindow wi = windows[i];
            cards[i].body.addView(entryView(a, NAMES[i], new View.OnClickListener() {
                @Override public void onClick(View v) { wi.open(); }
            }));
        }
        // 个人中心大卡：头像图形 + 会员信息 + 原有四个功能行（名称与行为不变）
        cards[0].body.addView(avatarView(a));
        cards[0].body.addView(memberInfo(a));
        MemberCenterUi.build(a, cards[0].body);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout r1 = new LinearLayout(a); r1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout r2 = new LinearLayout(a); r2.setOrientation(LinearLayout.HORIZONTAL);
        // 四个卡等高等宽；行高由 col 的 weight 平分，col 高度在 post 里对齐左卡底边
        addToRow(a, r1, cards[1], false);
        addToRow(a, r1, cards[2], true);
        addToRow(a, r2, cards[3], false);
        addToRow(a, r2, cards[4], true);
        col.addView(r1, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout.LayoutParams rowLp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        rowLp2.topMargin = dp(a, 12);
        col.addView(r2, rowLp2);

        // 36:64 对应参考图左大卡与右列宽度比。
        // 左卡按内容测高（WRAP_CONTENT），右列在布局完成后被拉到与左卡同一底边；
        // 只改右列高度，左卡不会被父容器裁掉「退出登录」。
        final LinearLayout left = cards[0].shell;
        final LinearLayout right = col;
        grid.addView(left,
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 36f));
        LinearLayout.LayoutParams colLp =
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 64f);
        colLp.leftMargin = dp(a, 12);
        grid.addView(right, colLp);
        grid.post(new Runnable() {
            @Override public void run() {
                int h = left.getMeasuredHeight();
                if (h <= 0) return;
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) right.getLayoutParams();
                if (lp.height == h) return;
                lp.height = h;
                right.setLayoutParams(lp);
                SecLog.i("SettingSections", "right column aligned to member card, height=" + h);
            }
        });
        SecLog.i("SettingSections", "rebuilt 5 sections, rows=" + flat.size()
                + ", input_disabled=3, member_rows=4, layout=card-align, entry=name-only"
                + ", windows=4, player_host=SettingPlayerActivity, parked_rows="
                + (flat.size() - groups.get(0).size()));
    }

    /**
     * 卡内只保留板块名，横向纵向都居中；TextView 铺满整张卡，
     * 点击范围就是整个版块（TV 端 touch 分发在 TextView 上最稳，
     * ViewGroup 的 clickable 外壳在部分机型收不到 ACTION_UP）。
     */
    private static View entryView(Activity a, String name, View.OnClickListener open) {
        TextView t = new TextView(a);
        t.setText(name);
        t.setTextColor(TXT_MAIN);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        t.setGravity(Gravity.CENTER);
        t.setFocusable(true);
        t.setFocusableInTouchMode(true);
        t.setClickable(true);
        t.setOnClickListener(open);
        t.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        return t;
    }

    /**
     * 参数设定窗口：普通板块是全屏 Dialog；播放设置直接复用原生
     * SettingPlayerActivity 作为宿主，9 项原生播放参数与注入的两行同级平铺。
     * 关闭时把行从窗口容器 detach 回暂存状态，保证可重复进入且不会「View 已有 parent」。
     */
    static final class SectionWindow {
        private final Activity a;
        private final String name;
        private final List<View> rows;
        private final boolean playerHost;
        private Dialog dialog;
        private LinearLayout list;
        private Activity host;
        private ViewGroup hostList;
        private final List<View> mounted = new ArrayList<View>();

        SectionWindow(Activity a, String name, List<View> rows) {
            this.a = a; this.name = name; this.rows = rows;
            this.playerHost = NAMES[2].equals(name);
        }

        void open() {
            if (playerHost) { openPlayerHost(); return; }
            openDialog();
        }

        /** 播放设置：原生页 9 项功能不做任何重实现，只把另外两行注入同一容器 */
        private void openPlayerHost() {
            if (a.isFinishing()) return;
            if (host != null && !host.isFinishing()) {
                SecLog.i("SettingSections", "player host already running, section=" + name);
                return;
            }
            try {
                Class<?> c = Class.forName(PLAYER_HOST);
                a.startActivity(new Intent(a, c));
                SecLog.i("SettingSections", "window opened, section=" + name
                        + ", host=" + PLAYER_HOST + ", native_rows=9");
            } catch (Throwable t) {
                // 上游改名时退化为普通 Dialog，保证弹幕设置/聚合搜索仍可进入
                SecLog.w("SettingSections", "player host unavailable: "
                        + t.getClass().getSimpleName() + ", fallback dialog");
                openDialog();
            }
        }

        private void openDialog() {
            if (dialog != null && dialog.isShowing()) return;
            if (a.isFinishing()) return;
            Dialog d = new Dialog(a);
            d.requestWindowFeature(Window.FEATURE_NO_TITLE);

            LinearLayout outer = new LinearLayout(a);
            outer.setOrientation(LinearLayout.VERTICAL);
            outer.setBackgroundColor(BG_PAGE);
            outer.setPadding(dp(a, 36), dp(a, 24), dp(a, 36), dp(a, 24));
            TextView title = new TextView(a);
            title.setText(name);
            title.setTextColor(TXT_MAIN);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
            title.setGravity(Gravity.CENTER);
            title.setPadding(0, 0, 0, dp(a, 18));
            outer.addView(title, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            ScrollView sv = new ScrollView(a);
            list = new LinearLayout(a);
            list.setOrientation(LinearLayout.VERTICAL);
            sv.addView(list, new ScrollView.LayoutParams(
                    ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
            outer.addView(sv, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

            for (View r : rows) {
                ViewGroup old = (ViewGroup) r.getParent();
                if (old != null) old.removeView(r);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.topMargin = dp(a, 4);
                list.addView(r, lp);
            }
            d.setContentView(outer);
            final Dialog fd = d;
            d.setOnDismissListener(new DialogInterface.OnDismissListener() {
                @Override public void onDismiss(DialogInterface di) {
                    if (list != null) {
                        for (View r : rows) list.removeView(r);
                    }
                    dialog = null;
                    SecLog.i("SettingSections", "window closed, section=" + name
                            + ", rows=" + rows.size());
                }
            });
            Window w = d.getWindow();
            if (w != null) {
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
                w.setBackgroundDrawable(new ColorDrawable(BG_PAGE));
            }
            fd.show();
            dialog = fd;
            SecLog.i("SettingSections", "window opened, section=" + name + ", rows=" + rows.size());
        }

        /** 把弹幕设置 / 聚合搜索注入宿主容器，跳过「播放参数」二级入口行 */
        int attachHostRows(Activity hostAct, ViewGroup container, int index) {
            this.host = hostAct;
            this.hostList = container;
            mounted.clear();
            int i = index;
            for (View r : rows) {
                if ("player".equals(keyOf(a, r))) continue;
                ViewGroup old = (ViewGroup) r.getParent();
                if (old != null) old.removeView(r);
                container.addView(r, i++);   // 由 LinearLayoutCompat 自己生成 LayoutParams
                ViewGroup.MarginLayoutParams lp =
                        (ViewGroup.MarginLayoutParams) r.getLayoutParams();
                lp.topMargin = dp(a, 4);
                r.setLayoutParams(lp);
                mounted.add(r);
            }
            SecLog.i("SettingSections", "host rows attached, section=" + name
                    + ", count=" + mounted.size());
            return mounted.size();
        }

        void detachHostRows() {
            if (hostList != null) {
                for (View r : mounted) hostList.removeView(r);
            }
            mounted.clear();
            hostList = null;
            host = null;
        }

        void close() {
            if (playerHost) {
                if (host != null && !host.isFinishing()) host.finish();
                detachHostRows();
                return;
            }
            if (dialog != null && dialog.isShowing()) dialog.dismiss();
        }
    }

    /** 卡片：圆角外框 + 内容区；入口卡整块可点，个人中心保留底部标题条折叠 */
    static final class Card {
        LinearLayout shell;
        LinearLayout body;
        TextView title;
    }

    private static Card newCard(final Activity a, String name, final SectionWindow w) {
        Card c = new Card();
        c.shell = new LinearLayout(a);
        c.shell.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = roundRect(BG_CARD, dp(a, 12));
        c.shell.setBackgroundDrawable(bg);
        // 入口卡四边不留 padding：名称 TextView 直接铺满整张卡，点击范围=整个版块
        c.shell.setPadding(dp(a, 10), dp(a, 10), dp(a, 10), w != null ? dp(a, 10) : 0);
        if (w != null) c.shell.setPadding(0, 0, 0, 0);

        c.body = new LinearLayout(a);
        c.body.setOrientation(LinearLayout.VERTICAL);
        c.body.setVisibility(View.VISIBLE);
        if (w != null) {
            // 入口卡内容区吃满整块高度，板块名由 TextView 在 MATCH_PARENT 里居中并可点
            c.shell.addView(c.body, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
            c.title = null;
            return c;
        }
        // 个人中心卡按内容测，保持左侧大卡原样
        c.shell.addView(c.body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final TextView t = new TextView(a);
        t.setText(name + "  ▾");
        t.setTextColor(TXT_MAIN);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        t.setGravity(Gravity.CENTER);
        t.setFocusable(true);
        t.setFocusableInTouchMode(true);
        t.setClickable(true);
        float r = dp(a, 12);
        GradientDrawable tb = new GradientDrawable();
        tb.setColor(BG_TITLE);
        tb.setCornerRadii(new float[]{0, 0, 0, 0, r, r, r, r});  // 只圆下方两角
        t.setBackgroundDrawable(tb);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(a, 46));
        tlp.topMargin = dp(a, 8);
        c.shell.addView(t, tlp);
        final LinearLayout body = c.body;
        final String base = name;
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean open = body.getVisibility() == View.VISIBLE;
                body.setVisibility(open ? View.GONE : View.VISIBLE);
                t.setText(base + (open ? "  ▸" : "  ▾"));
            }
        });
        c.title = t;
        return c;
    }

    private static void addToRow(Activity a, LinearLayout row, Card c, boolean gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        if (gap) lp.leftMargin = dp(a, 12);
        row.addView(c.shell, lp);
    }

    private static GradientDrawable roundRect(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    /** 参考图左大卡的头像：纯图形，不引入任何文案 */
    private static View avatarView(Activity a) {
        FrameLayout f = new FrameLayout(a);
        int s = dp(a, 96);
        f.setBackgroundDrawable(oval(0xFFDDE3EA));
        View shoulder = new View(a);
        shoulder.setBackgroundDrawable(oval(0xFFA9B4C0));
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(dp(a, 62), dp(a, 44),
                Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
        sp.bottomMargin = dp(a, 8);
        View head = new View(a);
        head.setBackgroundDrawable(oval(0xFFA9B4C0));
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(dp(a, 34), dp(a, 34),
                Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        hp.topMargin = dp(a, 17);
        f.addView(shoulder, sp);
        f.addView(head, hp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(s, s);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = dp(a, 10);
        lp.bottomMargin = dp(a, 10);
        f.setLayoutParams(lp);
        return f;
    }

    private static GradientDrawable oval(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    private static TextView memberInfo(Activity a) {
        TextView t = new TextView(a);
        t.setText(MemberCenter.summary());       // 真实会员态，不编造展示字段
        t.setTextColor(TXT_SUB);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(a, 8), dp(a, 4), dp(a, 8), dp(a, 10));
        return t;
    }

    private static TextView footerText(Activity a, String s) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextColor(TXT_SUB);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        return t;
    }

    /** 双条目行容器按 id 拆开；其余整体作为一个条目 */
    private static List<View> flatten(Activity a, View r) {
        List<View> out = new ArrayList<View>();
        if (r instanceof ViewGroup && idName(a, r).isEmpty()
                && ((ViewGroup) r).getChildCount() == 2) {
            ViewGroup ll = (ViewGroup) r;
            String k0 = keyOf(a, ll.getChildAt(0)), k1 = keyOf(a, ll.getChildAt(1));
            if (BY_ID.containsKey(k0) && BY_ID.containsKey(k1)) {
                List<View> kids = new ArrayList<View>();
                for (int i = 0; i < ll.getChildCount(); i++) kids.add(ll.getChildAt(i));
                for (View k : kids) ll.removeView(k);
                out.addAll(kids);
                return out;
            }
        }
        out.add(r);
        return out;
    }

    private static void disableCustomInput(Activity a, View r) {
        walk(a, r, new Visitor() {
            @Override public void on(Activity act, View v, String key) {
                if ("vodUrl".equals(key) || "liveUrl".equals(key) || "wallUrl".equals(key)) {
                    v.setVisibility(View.GONE);   // 输入框本体：不再显示、不再可编辑
                } else if ("vod".equals(key) || "live".equals(key) || "wall".equals(key)) {
                    // 去掉「点整行弹自定义输入对话框」的入口；右侧图标是独立 View，不受影响
                    v.setOnClickListener(null);
                    v.setClickable(false);
                    v.setFocusable(false);
                    v.setFocusableInTouchMode(false);
                    if (v instanceof ViewGroup) {
                        ViewGroup g = (ViewGroup) v;
                        if (g.getChildCount() > 0 && g.getChildAt(0) instanceof TextView) {
                            TextView t = (TextView) g.getChildAt(0);
                            String s = t.getText().toString();
                            // 标题恢复上游原文：不追加任何后缀；View 复用时清掉旧版残留
                            int k = s.indexOf(" · 后台下发");
                            if (k >= 0) t.setText(s.substring(0, k));
                        }
                    }
                } else if ("player".equals(key) && v instanceof ViewGroup) {
                    ViewGroup g = (ViewGroup) v;
                    if (g.getChildCount() > 0 && g.getChildAt(0) instanceof TextView) {
                        ((TextView) g.getChildAt(0)).setText("播放参数");
                    }
                } else if ("uiStyle".equals(key) && v instanceof ViewGroup) {
                    // 半宽卡片里「首页模式」原是 weight=1 的 TextView，会被两个模式按钮
                    // 挤到几十像素而竖排折行。只缩小字号与间距、去掉 weight，不改任何文案/点击。
                    ViewGroup g = (ViewGroup) v;
                    for (int i = 0; i < g.getChildCount(); i++) {
                        View c = g.getChildAt(i);
                        if (!(c instanceof TextView)) continue;
                        TextView t = (TextView) c;
                        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                        t.setMaxLines(1);
                        t.setPadding(dp(a, 8), t.getPaddingTop(), dp(a, 8), t.getPaddingBottom());
                        ViewGroup.LayoutParams lp = t.getLayoutParams();
                        if (lp instanceof LinearLayout.LayoutParams) {
                            LinearLayout.LayoutParams ll = (LinearLayout.LayoutParams) lp;
                            if (ll.weight > 0) {
                                ll.weight = 0;
                                ll.width = LinearLayout.LayoutParams.WRAP_CONTENT;
                            }
                            ll.leftMargin = Math.min(ll.leftMargin, dp(a, 4));
                            ll.rightMargin = Math.min(ll.rightMargin, dp(a, 4));
                            t.setLayoutParams(ll);
                        }
                    }
                }
            }
        });
    }

    private static int sectionOf(Activity a, View r) {
        String key = keyOf(a, r);
        Integer n = BY_ID.get(key);
        if (n != null) return n;
        String text = allText(r);
        for (String[] pair : BY_TEXT) {
            if (text.contains(pair[0])) return Integer.parseInt(pair[1]);
        }
        return 3; // 未识别条目兜底进个性设置，不丢功能
    }

    /** 条目标识：优先第一个有 id 的子孙，其次第一个非空文本 */
    private static String keyOf(Activity a, View v) {
        String id = firstId(a, v);
        return id.isEmpty() ? allText(v) : id;
    }

    private static String firstId(Activity a, View v) {
        String s = idName(a, v);
        if (!s.isEmpty()) return s;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                String k = firstId(a, g.getChildAt(i));
                if (!k.isEmpty()) return k;
            }
        }
        return "";
    }

    private static String idName(Activity a, View v) {
        int id = v.getId();
        if (id == View.NO_ID) return "";
        try { return a.getResources().getResourceEntryName(id); }
        catch (Resources.NotFoundException e) { return ""; }
        catch (Throwable t) { return ""; }
    }

    private static String allText(View v) {
        StringBuilder sb = new StringBuilder();
        collectText(v, sb);
        return sb.toString();
    }

    private static void collectText(View v, StringBuilder sb) {
        if (v instanceof TextView) {
            CharSequence c = ((TextView) v).getText();
            if (c != null && c.length() > 0) sb.append(c.toString()).append(' ');
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectText(g.getChildAt(i), sb);
        }
    }

    private interface Visitor { void on(Activity a, View v, String key); }

    private static void walk(Activity a, View v, Visitor f) {
        f.on(a, v, idName(a, v));
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) walk(a, g.getChildAt(i), f);
        }
    }

    static int dp(Context c, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }

    /** 个人中心：注册 / 登录 / 会员状态 / 退出登录，全部走 secv2 后台会员接口 */
    static final class MemberCenterUi {
        static void build(final Activity a, LinearLayout box) {
            addRow(a, box, "登录", new View.OnClickListener() {
                @Override public void onClick(View v) { prompt(a, true); }
            });
            addRow(a, box, "注册", new View.OnClickListener() {
                @Override public void onClick(View v) { prompt(a, false); }
            });
            addRow(a, box, "我的会员", new View.OnClickListener() {
                @Override public void onClick(View v) { showVip(a); }
            });
            addRow(a, box, "退出登录", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    MemberCenter.logout();
                    Toast.makeText(a, MemberCenter.lastMsg(), Toast.LENGTH_SHORT).show();
                }
            });
        }

        private static void addRow(Activity a, LinearLayout box,
                                   String name, View.OnClickListener l) {
            TextView t = new TextView(a);
            t.setText(name);
            t.setTextColor(TXT_MAIN);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(a, 10), dp(a, 12), dp(a, 10), dp(a, 12));
            t.setFocusable(true);
            t.setFocusableInTouchMode(true);
            t.setClickable(true);
            t.setBackgroundDrawable(roundRect(0xFF27384B, dp(a, 8)));
            t.setOnClickListener(l);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(a, 6);
            box.addView(t, lp);
        }

        private static void prompt(final Activity a, final boolean login) {
            LinearLayout form = new LinearLayout(a);
            form.setOrientation(LinearLayout.VERTICAL);
            form.setPadding(dp(a, 24), dp(a, 16), dp(a, 24), dp(a, 8));
            final EditText u = new EditText(a);
            u.setHint("账号");
            u.setInputType(InputType.TYPE_CLASS_TEXT);
            final EditText p = new EditText(a);
            p.setHint("密码（6-18 位）");
            p.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            final EditText n = new EditText(a);
            n.setHint("昵称（可选）");
            n.setInputType(InputType.TYPE_CLASS_TEXT);
            form.addView(u); form.addView(p);
            if (!login) form.addView(n);
            new AlertDialog.Builder(a)
                    .setTitle(login ? "登录" : "注册")
                    .setView(form)
                    .setNegativeButton("取消", null)
                    .setPositiveButton(login ? "登录" : "注册", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) {
                            final String uu = u.getText().toString().trim();
                            final String pp = p.getText().toString().trim();
                            final String nn = n.getText().toString().trim();
                            if (uu.isEmpty() || pp.isEmpty()) {
                                Toast.makeText(a, "账号和密码不能为空", Toast.LENGTH_SHORT).show();
                                return;
                            }
                            Toast.makeText(a, "正在连接后台…", Toast.LENGTH_SHORT).show();
                            new Thread(new Runnable() {
                                @Override public void run() {
                                    if (login) {
                                        JSONObject r = MemberCenter.login(uu, pp);
                                        // 后台登录成功才切本地 tvAuth 权限态，避免 113 时误开 VIP 线路
                                        if (r != null && r.optInt("code", 0) == 200) {
                                            TvAuthFilter.login(uu, pp);
                                        }
                                    } else {
                                        MemberCenter.register(uu, pp, nn);
                                    }
                                    final String msg = MemberCenter.lastMsg();
                                    a.runOnUiThread(new Runnable() {
                                        @Override public void run() {
                                            Toast.makeText(a, msg, Toast.LENGTH_LONG).show();
                                        }
                                    });
                                }
                            }, "tvsec-member").start();
                        }
                    }).show();
        }

        private static void showVip(final Activity a) {
            if (!MemberCenter.loggedIn()) {
                new AlertDialog.Builder(a).setTitle("我的会员")
                        .setMessage(MemberCenter.summary())
                        .setPositiveButton("知道了", null).show();
                return;
            }
            new Thread(new Runnable() {
                @Override public void run() {
                    MemberCenter.checkVip();
                    final String s = MemberCenter.summary();
                    a.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            new AlertDialog.Builder(a).setTitle("我的会员")
                                    .setMessage(s).setPositiveButton("知道了", null).show();
                        }
                    });
                }
            }, "tvsec-vip").start();
        }
    }

    @Override public void onActivityCreated(Activity a, Bundle b) {}
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityPaused(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(Activity a) {
        if (PLAYER_HOST.equals(a.getClass().getName())) {
            // 宿主销毁时把注入的两行 detach 回暂存；设置页还在，WINDOWS 不能清
            SectionWindow w = findWindow(NAMES[2]);
            if (w != null) w.detachHostRows();
            return;
        }
        // 新窗口依附于设置页 Activity，页面销毁时统一关闭，避免 WindowLeaked
        synchronized (WINDOWS) {
            for (SectionWindow w : WINDOWS) {
                if (w != null) w.close();
            }
            WINDOWS.clear();
        }
    }
}
