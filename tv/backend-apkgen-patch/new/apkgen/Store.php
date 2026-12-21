<?php
/**
 * Store.php —— 生成记录、base APK 仓库、限流与去重（JSON 文件 + flock）。
 *
 * 为什么不用 MySQL 新表：用户要「拿改好的源码重新搭建」，若新增表就得改 install
 * SQL 并重新授权；JSON 落盘零依赖、零迁移，重新搭建直接可用。
 * 所有写操作走「临时文件 + rename」原子替换，并加 flock 防并发写坏。
 */
if (!defined('APKGEN_LIB')) define('APKGEN_LIB', 1);

class Store
{
    private $root;
    private $recFile;

    public function __construct($dataDir)
    {
        $this->root = rtrim(str_replace('\\', '/', $dataDir), '/');
        foreach (array('', '/keystore', '/base', '/out') as $sub) {
            $d = $this->root . $sub;
            if (!is_dir($d) && !@mkdir($d, 0755, true) && !is_dir($d)) {
                throw new RuntimeException('数据目录不可创建: ' . $d);
            }
        }
        $this->recFile = $this->root . '/records.json';
        if (!is_file($this->recFile)) {
            $this->writeRecords(array('next' => 1, 'rows' => array()));
        }
        // 禁止 Web 直接读取 keystore / 记录
        $ht = $this->root . '/.htaccess';
        if (!is_file($ht)) {
            @file_put_contents($ht, "Deny from all\nRequire all denied\n");
        }
    }

    public function path($sub)
    {
        return $this->root . '/' . $sub;
    }

    public function outDir()
    {
        return $this->root . '/out';
    }

    public function baseDir()
    {
        return $this->root . '/base';
    }

    private function readRecords()
    {
        $fp = @fopen($this->recFile, 'r');
        if (!$fp) return array('next' => 1, 'rows' => array());
        flock($fp, LOCK_SH);
        $s = stream_get_contents($fp);
        flock($fp, LOCK_UN);
        fclose($fp);
        $d = json_decode($s, true);
        if (!is_array($d) || !isset($d['rows']) || !is_array($d['rows'])) {
            return array('next' => 1, 'rows' => array());
        }
        if (!isset($d['next'])) $d['next'] = 1;
        return $d;
    }

    private function writeRecords($d)
    {
        $tmp = $this->recFile . '.tmp';
        $fp = @fopen($tmp, 'w');
        if (!$fp) throw new RuntimeException('记录文件不可写');
        flock($fp, LOCK_EX);
        fwrite($fp, json_encode($d, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES));
        fflush($fp);
        flock($fp, LOCK_UN);
        fclose($fp);
        @unlink($this->recFile);
        @rename($tmp, $this->recFile);
    }

    /** 简单滑动窗口限流：60 秒内最多 8 次 build */
    public function rateOk($ip, $window, $max)
    {
        $d = $this->readRecords();
        $now = time();
        $n = 0;
        foreach ($d['rows'] as $r) {
            if (isset($r['ip'], $r['ts']) && $r['ip'] === $ip && $now - $r['ts'] < $window) $n++;
        }
        return $n < $max;
    }

    /** 相同参数 + 相同 base 包，60 秒内成功记录直接复用，避免重复签名 */
    public function findRecent($sig, $window)
    {
        $d = $this->readRecords();
        $now = time();
        foreach (array_reverse($d['rows']) as $r) {
            if ($r['status'] === 'ok' && isset($r['sig']) && $r['sig'] === $sig
                && $now - $r['ts'] < $window && is_file($r['out_path'])) {
                return $r;
            }
        }
        return null;
    }

    public function create($fields)
    {
        $d = $this->readRecords();
        $id = (int)$d['next'];
        $d['next'] = $id + 1;
        $row = array_merge(array('id' => $id, 'ts' => time(), 'status' => 'building'), $fields);
        $d['rows'][] = $row;
        $this->writeRecords($d);
        return $id;
    }

    public function finish($id, $fields)
    {
        $d = $this->readRecords();
        foreach ($d['rows'] as &$r) {
            if ((int)$r['id'] === (int)$id) {
                $r = array_merge($r, $fields);
                break;
            }
        }
        unset($r);
        $this->writeRecords($d);
    }

    public function records($limit)
    {
        $d = $this->readRecords();
        $rows = array_reverse($d['rows']);
        return array_slice($rows, 0, $limit);
    }

    public function get($id)
    {
        // readRecords() 返回 array('next'=>, 'rows'=>)；必须只遍历 rows，
        // 否则会把 'next'(int) 当成记录，触发 offset 警告且永远匹配不到 id。
        $d = $this->readRecords();
        foreach ($d['rows'] as $r) {
            if (isset($r['id']) && (int)$r['id'] === (int)$id) return $r;
        }
        return null;
    }

    /** 端类型识别：文件名带 _tv / tv_ 的母包归 TV 版，其余归手机版 */
    public static function flavorOf($name)
    {
        $n = strtolower(basename($name));
        return (strpos($n, '_tv.apk') !== false || strpos($n, 'tv_') === 0) ? 'tv' : 'mobile';
    }

    /** 保存上传的 base APK，返回绝对路径；同名内容去重。$flavor=tv 时强制落 _tv 标记 */
    public function saveBase($tmpFile, $origName, $flavor = 'mobile')
    {
        $sha = hash_file('sha256', $tmpFile);
        $safe = preg_replace('/[^A-Za-z0-9._-]/', '_', basename($origName));
        if ($safe === '' || $safe === '.') $safe = 'base.apk';
        if ($flavor === 'tv' && self::flavorOf($safe) !== 'tv') {
            $safe = preg_replace('/\.apk$/i', '', $safe) . '_tv.apk';
        }
        $dst = $this->baseDir() . '/' . substr($sha, 0, 12) . '_' . $safe;
        if (!is_file($dst)) {
            if (!@move_uploaded_file($tmpFile, $dst) && !@rename($tmpFile, $dst)) {
                throw new RuntimeException('保存 base APK 失败（检查 data/base 写权限）');
            }
        }
        return array('path' => $dst, 'sha256' => $sha, 'name' => $safe,
                     'size' => filesize($dst), 'flavor' => self::flavorOf($safe));
    }

    /**
     * 删除母包：只接受 basename（不接受路径），且必须落在 baseDir 内、扩展名为 .apk。
     * 这样即使接口被跨目录调用，也无法删除 baseDir 之外的任何文件。
     */
    public function deleteBase($name)
    {
        $safe = preg_replace('/[^A-Za-z0-9._-]/', '_', basename((string)$name));
        if ($safe === '' || strtolower(substr($safe, -4)) !== '.apk') {
            throw new RuntimeException('母包文件名非法');
        }
        $path = $this->baseDir() . '/' . $safe;
        if (!is_file($path)) throw new RuntimeException('母包不存在: ' . $safe);
        if (!@unlink($path)) throw new RuntimeException('删除失败（检查 data/base 权限）: ' . $safe);
        return array('name' => $safe, 'deleted' => true);
    }

    /** $flavor 为空返回全部；否则只返回该端母包（Tv|Mobile 分流的关键） */
    public function bases($flavor = '')
    {
        $out = array();
        foreach (glob($this->baseDir() . '/*.apk') as $f) {
            $fl = self::flavorOf($f);
            if ($flavor !== '' && $fl !== $flavor) continue;
            $out[] = array('path' => $f, 'name' => basename($f), 'size' => filesize($f),
                           'mtime' => filemtime($f), 'flavor' => $fl);
        }
        usort($out, function ($a, $b) { return $b['mtime'] - $a['mtime']; });
        return $out;
    }
}
