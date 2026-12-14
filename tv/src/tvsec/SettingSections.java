package tvsec;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 设置界面改版：五个板块 + 去除自定义输入。
 *
 * 不改 dex 字节码、不改二进制 AXML、不改 PHP。通过
 * Application.ActivityLifecycleCallbacks 在设置页 onResume 之后对已加载的
 * View 树做原地重组：把原有条目行 detach 后重新 attach 到新的板块容器，
 * View 对象本身不变，原有 OnClickListener / 开关状态 / 焦点行为全部保留。
 *
 * 板块名一律不带序号：个人中心 / 订阅管理 / 播放设置 / 个性设置 / 关于软件。
 *
 * 时序：设置页动态条目（聚合搜索、全屏筛选、桌面图标等）由代码在 onCreate
 * 里 addView，故重组放在 root.post() 里等一帧，确保拿到完整 View 树。
 */
public final class SettingSections implements Application.ActivityLifecycleCallbacks {

    private static final String TAG_ROOT = "tvsec_sections_v2";
    private static final String[] NAMES = {
            "个人中心", "订阅管理", "播放设置", "个性设置", "关于软件"
    };

    /** 参考图配色：蓝灰页面 / 深蓝卡片 / 更深标题条 */
    private static final int BG_PAGE = 0xFF3C5069;
    private static final int BG_CARD = 0xFF2F4258;
    private static final int BG_TITLE = 0xFF22303F;
    private static final int TXT_MAIN = 0xFFDCE9FF;
    private static final int TXT_SUB = 0xFFAFC2D8;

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
        try {
            final int vodId = a.getResources().getIdentifier("vod", "id", a.getPackageName());
            if (vodId == 0) return;
            // 设置页不是独立 Activity，而是 HomeActivityV2 内切换出来的全屏面板，
            // 不会触发第二次 onActivityResumed。用 DecorView 的全局布局监听捕捉它出现。
            final View decor = a.getWindow().getDecorView();
            decor.getViewTreeObserver().addOnGlobalLayoutListener(
                    new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                        @Override public void onGlobalLayout() { probe(a, decor, vodId); }
                    });
            SecLog.i("SettingSections", "layout watcher installed on " + a.getClass().getName());
            // onResume 时 View 树常常已经布局完毕，之后不会再有 global layout 事件；
            // 立即探测一次，listener 只作动态条目补齐后的兜底。
            probe(a, decor, vodId);
        } catch (Throwable t) {
            SecLog.w("SettingSections", "install: " + t.getClass().getSimpleName() + " " + t.getMessage());
        }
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
        SecLog.i("SettingSections", "setting panel detected, root="
                + root.getClass().getName() + " children=" + root.getChildCount());
        root.postDelayed(new Runnable() {
            @Override public void run() {
                try { rebuild(a, root); }
                catch (Throwable t) {
                    root.setTag(null);   // 允许下一次布局重试，不静默吞掉失败
                    SecLog.e("SettingSections", "rebuild: " + t.getClass().getSimpleName()
                            + " " + t.getMessage());
                }
            }
        }, 300);  // 等动态条目（聚合搜索 / 全屏筛选 / 桌面图标）addView 完成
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

        // 5 参考布局：左侧个人中心大卡 + 右侧 2×2 四卡 + 底部信息栏。
        //   只换容器和配色；板块名、条目名、点击行为、开关状态、焦点顺序全部不变。
        View sample = null;
        for (View r : flat) {
            if (r.getBackground() != null) { sample = r; break; }
        }
        root.setBackgroundColor(BG_PAGE);

        LinearLayout grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.HORIZONTAL);
        grid.setPadding(dp(a, 20), dp(a, 10), dp(a, 20), dp(a, 10));
        root.addView(grid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        Card[] cards = new Card[NAMES.length];
        for (int i = 0; i < NAMES.length; i++) cards[i] = newCard(a, NAMES[i]);

        // 原条目行 detach 后原样 attach，View 对象本身不变，监听器/状态全保留
        for (int i = 0; i < NAMES.length; i++) {
            for (View r : groups.get(i)) {
                ViewGroup old = (ViewGroup) r.getParent();
                if (old != null) old.removeView(r);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.topMargin = dp(a, 2);
                cards[i].body.addView(r, lp);
            }
        }
        // 个人中心大卡：头像图形 + 会员信息 + 原有四个功能行（名称与行为不变）
        cards[0].body.addView(avatarView(a));
        cards[0].body.addView(memberInfo(a));
        MemberCenterUi.build(a, cards[0].body);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout r1 = new LinearLayout(a); r1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout r2 = new LinearLayout(a); r2.setOrientation(LinearLayout.HORIZONTAL);
        addToRow(a, r1, cards[1], false);
        addToRow(a, r1, cards[2], true);
        addToRow(a, r2, cards[3], false);
        addToRow(a, r2, cards[4], true);
        LinearLayout.LayoutParams rowLp1 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        col.addView(r1, rowLp1);
        LinearLayout.LayoutParams rowLp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp2.topMargin = dp(a, 12);
        col.addView(r2, rowLp2);

        // 36:64 对应参考图左大卡与右列宽度比
        grid.addView(cards[0].shell,
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 36f));
        LinearLayout.LayoutParams colLp =
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 64f);
        colLp.leftMargin = dp(a, 12);
        grid.addView(col, colLp);

        // 底部栏：左边用 version 行的原文，右边复用「关于软件」板块名，不新增名称与功能
        LinearLayout footer = new LinearLayout(a);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setPadding(dp(a, 24), dp(a, 10), dp(a, 24), dp(a, 16));
        String vtxt = "";
        for (View r : groups.get(4)) {
            String s = allText(r).trim();
            if (!s.isEmpty()) { vtxt = s; break; }
        }
        TextView vl = footerText(a, vtxt);
        vl.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        TextView vr = footerText(a, NAMES[4]);
        vr.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        footer.addView(vl, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        footer.addView(vr, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(footer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 横向 LinearLayout 且父高 WRAP_CONTENT 时 MATCH_PARENT 子高按内容测，
        // 布局完成后把左卡高度对齐右列，保持参考图左大卡贯通两行的视觉。
        final LinearLayout leftShell = cards[0].shell;
        final LinearLayout rightCol = col;
        root.post(new Runnable() {
            @Override public void run() {
                int h = rightCol.getHeight();
                if (h > 0) {
                    LinearLayout.LayoutParams lp =
                            (LinearLayout.LayoutParams) leftShell.getLayoutParams();
                    if (lp.height != h) { lp.height = h; leftShell.setLayoutParams(lp); }
                }
            }
        });
        SecLog.i("SettingSections", "rebuilt 5 sections, rows=" + flat.size()
                + ", input_disabled=3, member_rows=4, layout=card-grid");
    }

    /** 卡片：圆角外框 + 内容区 + 底部深色标题条（标题条点击可收起，行为与原板块标题一致） */
    static final class Card {
        LinearLayout shell;
        LinearLayout body;
        TextView title;
    }

    private static Card newCard(final Activity a, String name) {
        Card c = new Card();
        c.shell = new LinearLayout(a);
        c.shell.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = roundRect(BG_CARD, dp(a, 12));
        c.shell.setBackgroundDrawable(bg);
        c.shell.setPadding(dp(a, 10), dp(a, 10), dp(a, 10), 0);

        c.body = new LinearLayout(a);
        c.body.setOrientation(LinearLayout.VERTICAL);
        c.body.setVisibility(View.VISIBLE);   // 五个板块默认展开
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
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean open = body.getVisibility() == View.VISIBLE;
                body.setVisibility(open ? View.GONE : View.VISIBLE);
                String s = t.getText().toString();
                int k = s.indexOf(' ');
                String base = k > 0 ? s.substring(0, k) : s;
                t.setText(base + (open ? "  ▸" : "  ▾"));
            }
        });
        c.title = t;
        return c;
    }

    private static void addToRow(Activity a, LinearLayout row, Card c, boolean gap) {
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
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
    @Override public void onActivityDestroyed(Activity a) {}
}
