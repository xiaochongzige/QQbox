package tvsec;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 把 TV 端的订阅地址指向 secv2 本地代理，且不写任何后台域名明文。
 *
 * 实测（classes.dex 反汇编）：
 *   com.fongmi.android.tv.db.AppDatabase.n(App) 里 const-string v0, "tv"
 *   → Room 数据库名是 "tv"，不带 .db 后缀，落盘为 databases/tv。
 *   AppDatabase_Impl 的 RoomOpenHelper.Delegate.b() 里给出完整建表语句，
 *   identity_hash = 17e4d4f38d0233ffe7acd996e577ef8b。
 *   DAO 取配置用 SELECT * FROM Config WHERE type = ? ORDER BY time DESC LIMIT 1，
 *   Config.url 为 null 时 okhttp3.Request.Builder.url(null) 抛 NPE → 首页空。
 *
 * 策略：不依赖混淆后的 DAO 类名，直接扫 databases 目录所有文件，
 * 以 SQLite 方式探测 Config 表并写 url；库不存在时按 Room 原 schema 兜底建库。
 *
 * 复杂度：databases 目录文件数 O(k)，每个库 2~3 次轻量 query，只在冷启动执行 1~2 次。
 */
public final class SecConfigInject {
    private SecConfigInject() {}

    private static final String URL = ShardMeta.LOCAL_API_URL;
    private static final String ROOM_DB = "tv";
    private static final String ROOM_HASH = "17e4d4f38d0233ffe7acd996e577ef8b";
    /** 上一版注入的本地代理地址，拿到后台 ini 后必须清掉，否则设置页仍显示 127.0.0.1 */
    private static final String STALE_PREFIX = "http://127.0.0.1:";

    /** 与 AppDatabase_Impl 的 RoomOpenHelper.Delegate.b() 逐字一致，兜底建库不能缺表 */
    private static final String[] SCHEMA = {
        "CREATE TABLE IF NOT EXISTS `Keep` (`key` TEXT NOT NULL, `siteName` TEXT, `vodName` TEXT, `vodPic` TEXT, `vodRemarks` TEXT, `createTime` INTEGER NOT NULL, `type` INTEGER NOT NULL, `cid` INTEGER NOT NULL, PRIMARY KEY(`key`))",
        "CREATE TABLE IF NOT EXISTS `Site` (`key` TEXT NOT NULL, `searchable` INTEGER, `changeable` INTEGER, PRIMARY KEY(`key`))",
        "CREATE TABLE IF NOT EXISTS `Live` (`name` TEXT NOT NULL, `keep` TEXT, `boot` INTEGER NOT NULL, `pass` INTEGER NOT NULL, PRIMARY KEY(`name`))",
        "CREATE TABLE IF NOT EXISTS `Track` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `type` INTEGER NOT NULL, `key` TEXT, `name` TEXT, `format` TEXT, `selected` INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_Track_key_type` ON `Track` (`key`, `type`)",
        "CREATE TABLE IF NOT EXISTS `Config` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `type` INTEGER NOT NULL, `time` INTEGER NOT NULL, `url` TEXT, `json` TEXT, `name` TEXT, `logo` TEXT, `home` TEXT, `parse` TEXT)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_Config_url_type` ON `Config` (`url`, `type`)",
        "CREATE TABLE IF NOT EXISTS `Device` (`id` INTEGER PRIMARY KEY AUTOINCREMENT, `uuid` TEXT, `name` TEXT, `ip` TEXT, `type` INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_Device_uuid_name` ON `Device` (`uuid`, `name`)",
        "CREATE TABLE IF NOT EXISTS `History` (`key` TEXT NOT NULL, `vodPic` TEXT, `vodName` TEXT, `vodFlag` TEXT, `vodRemarks` TEXT, `vodSiteRemarks` TEXT, `episodeUrl` TEXT, `revSort` INTEGER NOT NULL, `revPlay` INTEGER NOT NULL, `createTime` INTEGER NOT NULL, `opening` INTEGER NOT NULL, `ending` INTEGER NOT NULL, `position` INTEGER NOT NULL, `duration` INTEGER NOT NULL, `speed` REAL NOT NULL, `scale` INTEGER NOT NULL, `cid` INTEGER NOT NULL, PRIMARY KEY(`key`))",
        "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
        "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '" + ROOM_HASH + "')"
    };

    /** @return 实际写入的数据库文件名；null 表示没找到也没建出 Config 表 */
    public static String inject(Context ctx) {
        writePrefs(ctx);
        File dir = new File(ctx.getApplicationInfo().dataDir, "databases");
        List<File> files = listCandidates(dir);
        SecLog.i("SecConfigInject", "scan " + dir.getAbsolutePath() + " files=" + describe(files));

        for (File f : files) {
            String n = f.getName();
            SQLiteDatabase db = null;
            try {
                db = SQLiteDatabase.openDatabase(f.getAbsolutePath(), null,
                        SQLiteDatabase.OPEN_READWRITE);
                if (!applyUrl(db)) continue;
                SecLog.i("SecConfigInject", "config -> " + URL + " via " + n);
                return n;
            } catch (Throwable t) {
                SecLog.w("SecConfigInject", n + ": " + t.getClass().getSimpleName()
                        + " " + t.getMessage());
            } finally {
                if (db != null) try { db.close(); } catch (Throwable ignored) {}
            }
        }
        return createRoomDb(dir);
    }

    /**
     * 把后台 ini 下发的真实接口地址写进 TV 原生配置。
     *
     * 反汇编实证：
     *   Config.find(I)      -> SELECT * FROM Config WHERE type=? ORDER BY time DESC LIMIT 1
     *   Config.update()     -> Prefers.put(getUrl(), "config_" + getType())
     *   VodConfig(混淆 nk1).i(Config) -> 配置 JSON 含 "urls" 数组时按 Depot 展开多仓
     * 所以：type=0 最新一条是「点播」当前地址；type=1 是「直播」；
     *       多仓地址作为 type=0 的另一条历史记录写入，TV 加载器会展开 duo.txt 的 urls。
     *
     * @param vodUrl   ini.app_json  (点播配置)
     * @param liveUrl  ini.app_json 或 ini.app_jsonb (直播配置，空则用 vodUrl)
     * @param depotUrl ini.app_jsonc (多仓地址)
     * @return 写入描述，null 表示没找到也没建出库
     */
    public static String injectBackend(Context ctx, String vodUrl, String liveUrl,
                                       String depotUrl) {
        if (vodUrl == null || vodUrl.isEmpty()) return null;
        String live = (liveUrl == null || liveUrl.isEmpty()) ? vodUrl : liveUrl;
        File dir = new File(ctx.getApplicationInfo().dataDir, "databases");
        List<File> files = listCandidates(dir);
        for (File f : files) {
            SQLiteDatabase db = null;
            try {
                db = SQLiteDatabase.openDatabase(f.getAbsolutePath(), null,
                        SQLiteDatabase.OPEN_READWRITE);
                if (!hasTable(db, "Config")) continue;
                String r = applyBackend(db, vodUrl, live, depotUrl);
                SecLog.i("SecConfigInject", "backend config -> " + r + " via " + f.getName());
                writeBackendPrefs(ctx, vodUrl, live);
                int n = injectDepotEntries(ctx, f, depotUrl);
                return r + " via " + f.getName() + " depot_entries=" + n;
            } catch (Throwable t) {
                SecLog.w("SecConfigInject", "injectBackend " + f.getName() + ": "
                        + t.getClass().getSimpleName() + " " + t.getMessage());
            } finally {
                if (db != null) try { db.close(); } catch (Throwable ignored) {}
            }
        }
        // 库还没建出来：按 Room 官方 schema 建库后再写
        if (createRoomDb(dir) == null) return null;
        SQLiteDatabase db = null;
        try {
            db = SQLiteDatabase.openOrCreateDatabase(
                    new File(dir, ROOM_DB).getAbsolutePath(), null);
            String r = applyBackend(db, vodUrl, live, depotUrl);
            writeBackendPrefs(ctx, vodUrl, live);
            int n = injectDepotEntries(ctx, new File(dir, ROOM_DB), depotUrl);
            return r + " via created " + ROOM_DB + " depot_entries=" + n;
        } catch (Throwable t) {
            SecLog.w("SecConfigInject", "injectBackend create: " + t.getMessage());
            return null;
        } finally {
            if (db != null) try { db.close(); } catch (Throwable ignored) {}
        }
    }

    /** 复杂度 O(记录数)：只操作 Config 表 3~5 行，冷启动执行一次 */
    private static String applyBackend(SQLiteDatabase db, String vod, String live,
                                       String depot) {
        if (!hasTable(db, "room_master_table")) {
            try { db.execSQL(SCHEMA[SCHEMA.length - 2]); } catch (Throwable ignored) {}
        }
        try {
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, ?)",
                    new Object[]{ROOM_HASH});
        } catch (Throwable ignored) {}
        // 清掉早期防竞态写入的本地代理地址，设置页不能再出现 127.0.0.1
        db.execSQL("DELETE FROM `Config` WHERE `url` LIKE ?",
                new Object[]{STALE_PREFIX + "%"});
        long now = System.currentTimeMillis();
        // time 决定 ORDER BY time DESC LIMIT 1 的选中项：点播/直播最大，多仓稍旧
        // name 留空：设置页在 name 为空时显示 url，用户要看到后台下发的真实地址
        upsert(db, 0, vod, "", now + 2);
        upsert(db, 1, live, "", now + 2);
        // 不把多仓地址本身写成 Config 记录：TV 的 VodConfig(混淆 nk1).i(Config)
        // 一旦发现 url 指向的 JSON 含 urls 数组，就会展开 Depot 并把第一条线路
        // 设为当前配置（真机实测「点播」框被改成「🚀番茄主」，覆盖了后台点播地址）。
        // 改为由 injectDepotEntries 把 urls 展开成历史记录，当前选中仍是 vod。
        return "vod=" + vod + ", live=" + live
                + (depot == null || depot.isEmpty() ? "" : ", depot=" + depot);
    }

    private static volatile boolean depotDone = false;

    /**
     * 读取后台「多仓接口」(ini.app_jsonc) 指向的 urls 数组，展开成 Config 历史记录。
     * 只写历史项，time 全部小于当前选中的点播地址，不触发 VodConfig 的 Depot 展开逻辑。
     * @return 写入的线路条数
     */
    private static int injectDepotEntries(Context ctx, File dbFile, String depotUrl) {
        if (depotDone || depotUrl == null || depotUrl.isEmpty()) return 0;
        depotDone = true;   // 无论成败只试一次，避免守卫线程反复联网
        try {
            String body = httpGet(depotUrl);
            if (body == null) return 0;
            // duo.txt 首行是 // 注释，直接剔除所有 // 开头行再解析
            StringBuilder sb = new StringBuilder();
            for (String line : body.split("\\r?\\n")) {
                if (line.trim().startsWith("//")) continue;
                sb.append(line).append('\n');
            }
            org.json.JSONObject j = new org.json.JSONObject(sb.toString());
            org.json.JSONArray urls = j.optJSONArray("urls");
            if (urls == null) return 0;
            SQLiteDatabase db = SQLiteDatabase.openDatabase(
                    dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
            int n = 0;
            try {
                long base = System.currentTimeMillis();
                for (int i = 0; i < urls.length(); i++) {
                    org.json.JSONObject o = urls.optJSONObject(i);
                    if (o == null) continue;
                    String u = o.optString("url", "");
                    String name = o.optString("name", "");
                    if (u.isEmpty() || name.isEmpty()) continue;
                    // time 递减且远小于 injectBackend 的 now+2，当前选中不受影响
                    upsert(db, 0, u, name, base - 1000L - i);
                    n++;
                }
            } finally {
                try { db.close(); } catch (Throwable ignored) {}
            }
            SecLog.i("SecConfigInject", "depot entries " + n + " from " + depotUrl);
            return n;
        } catch (Throwable t) {
            SecLog.w("SecConfigInject", "injectDepotEntries: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
            return 0;
        }
    }

    /** 纯 JDK HTTP GET；调用方保证在子线程执行，避免 NetworkOnMainThreadException */
    private static String httpGet(String url) throws Exception {
        java.net.HttpURLConnection c =
                (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 CatTV-TV");
        try {
            if (c.getResponseCode() != 200) return null;
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            java.io.InputStream in = c.getInputStream();
            byte[] buf = new byte[8192];
            int k;
            while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
            in.close();
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private static void upsert(SQLiteDatabase db, int type, String url,
                               String name, long time) {
        try {
            db.execSQL("INSERT OR REPLACE INTO `Config` (`type`,`time`,`url`,`name`) "
                            + "VALUES (?,?,?,?)",
                    new Object[]{type, time, url, name});
        } catch (Throwable t) {
            // 老库可能没有 name 列时退化为只写三列
            db.execSQL("INSERT OR REPLACE INTO `Config` (`type`,`time`,`url`) VALUES (?,?,?)",
                    new Object[]{type, time, url});
        }
    }

    /** config_<type> 是 Config.update() 用的键；同步写一次，避免原生读到旧值 */
    private static void writeBackendPrefs(Context ctx, String vod, String live) {
        String[] names = {
            ctx.getPackageName() + "_preferences",
            "cattv_sec", "cattv_features", "CatTVKeys"
        };
        for (String n : names) {
            try {
                SharedPreferences sp = ctx.getSharedPreferences(n, Context.MODE_PRIVATE);
                SharedPreferences.Editor e = sp.edit();
                e.putString("config_0", vod);
                e.putString("config_1", live);
                e.putString("api_url", vod);
                e.apply();
            } catch (Throwable ignored) {}
        }
    }

    /** 所有常规文件都试一遍：Room 库名 "tv" 没有 .db 后缀，只扫 *.db 会全漏 */
    private static List<File> listCandidates(File dir) {
        List<File> out = new ArrayList<File>();
        File[] fs = dir.listFiles();
        if (fs == null) return out;
        for (File f : fs) {
            String n = f.getName();
            if (!f.isFile() || f.length() == 0) continue;
            if (n.endsWith("-wal") || n.endsWith("-shm") || n.endsWith("-journal")) continue;
            if (n.endsWith(".so") || n.endsWith(".dex") || n.endsWith(".jar")
                    || n.endsWith(".zip") || n.endsWith(".png")) continue;
            out.add(f);
        }
        // 名字正好是 Room 库名的排最前，减少无效 open
        Collections.sort(out, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                int pa = ROOM_DB.equals(a.getName()) ? 0 : 1;
                int pb = ROOM_DB.equals(b.getName()) ? 0 : 1;
                return pa != pb ? pa - pb : a.getName().compareTo(b.getName());
            }
        });
        return out;
    }

    private static String describe(List<File> files) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < files.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(files.get(i).getName()).append(":").append(files.get(i).length());
        }
        return sb.append("]").toString();
    }

    /** 写 Config.url；同时保证 room_master_table 的 identity_hash 与 AppDatabase_Impl 一致，
     *  否则 Room 打开时会判定 schema 变化并 drop 全部表，刚写入的配置会被抹掉。 */
    private static boolean applyUrl(SQLiteDatabase db) {
        if (!hasTable(db, "Config")) return false;
        if (!hasTable(db, "room_master_table")) {
            try {
                db.execSQL(SCHEMA[SCHEMA.length - 2]);
            } catch (Throwable ignored) {}
        }
        try {
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, ?)",
                    new Object[]{ROOM_HASH});
        } catch (Throwable t) {
            SecLog.w("SecConfigInject", "room_master_table: " + t.getMessage());
        }
        long now = System.currentTimeMillis();
        // type=0 是点播订阅；只改 url/time，不动 name/json/logo/home/parse
        db.execSQL("UPDATE `Config` SET `url`=?, `time`=? WHERE `type`=0",
                new Object[]{URL, now});
        Cursor c = db.rawQuery("SELECT `id` FROM `Config` WHERE `type`=0 LIMIT 1", null);
        boolean exists = c.moveToFirst();
        c.close();
        if (!exists) {
            db.execSQL("INSERT INTO `Config` (`type`,`time`,`url`) VALUES (0,?,?)",
                    new Object[]{now, URL});
        }
        return true;
    }

    private static boolean hasTable(SQLiteDatabase db, String name) {
        Cursor c = db.rawQuery(
                "SELECT `name` FROM `sqlite_master` WHERE `type`='table' AND `name`=?",
                new String[]{name});
        try {
            return c.moveToFirst();
        } finally {
            c.close();
        }
    }

    /** Room 库尚未创建（首次冷启动竞态）时按官方 schema 建库，Room 打开后直接读到配置 */
    private static String createRoomDb(File dir) {
        if (!dir.exists() && !dir.mkdirs()) return null;
        File f = new File(dir, ROOM_DB);
        if (f.exists() && f.length() > 0) return null;  // 已存在但结构不认识，不破坏原库
        SQLiteDatabase db = null;
        try {
            db = SQLiteDatabase.openOrCreateDatabase(f.getAbsolutePath(), null);
            for (String sql : SCHEMA) db.execSQL(sql);
            if (!applyUrl(db)) return null;
            SecLog.i("SecConfigInject", "config -> " + URL + " via created " + ROOM_DB);
            return ROOM_DB;
        } catch (Throwable t) {
            SecLog.w("SecConfigInject", "createRoomDb: " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
            return null;
        } finally {
            if (db != null) try { db.close(); } catch (Throwable ignored) {}
        }
    }

    /** 兼容二开层的 api_url 偏好键（dex 字符串池实测存在 api_url / danmaku_api_url）。 */
    private static void writePrefs(Context ctx) {
        String[] names = {
            "cattv_sec",
            ctx.getPackageName() + "_preferences",  // PreferenceManager 默认文件名
            "cattv_features",
            "CatTVKeys"
        };
        for (String n : names) {
            try {
                SharedPreferences sp = ctx.getSharedPreferences(n, Context.MODE_PRIVATE);
                sp.edit().putString("api_url", URL).apply();
            } catch (Throwable ignored) {}
        }
    }
}
