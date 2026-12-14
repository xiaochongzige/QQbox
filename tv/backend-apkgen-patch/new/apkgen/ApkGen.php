<?php
/**
 * ApkGen.php —— secv2 编排层（v2.0 远程加密出包）。
 *
 * 与旧版「注入明文 admin_defaults.json」彻底不同：
 *   填自定义域名 -> 本类实时生成该构建专属 master/verify/build_id
 *   -> 11 条对接明文各拆 6 片（共 66 片，三层加密）
 *   -> 6 个物理载体（assets 多目录 / res 原始资源 / 伪装 dex / 真 ShardDex dex）
 *   -> 替换进基线母包 -> 剥离旧签名 -> 服务器持久证书 v2 重签
 *   -> 回读验收（载体齐备 + dex 已补丁 + 全条目明文 0 命中 + v2 签名核验）
 *   -> 构建密钥注册进 include/secure_link.builds.json（握手按 build_id 查找）。
 *
 * 产出的 APK 启动后直接从分片解密出域名并握手，换证书重签即解不开分片。
 * 后台 ajax 接口与 build_cli.php 共用本类，保证两条路径产物一致。
 */
if (!defined('APKGEN_LIB')) define('APKGEN_LIB', 1);

require_once dirname(__FILE__) . '/ZipEdit.php';
require_once dirname(__FILE__) . '/Cert.php';
require_once dirname(__FILE__) . '/V2Signer.php';
require_once dirname(__FILE__) . '/defaults.php';
require_once dirname(__FILE__) . '/Store.php';
require_once dirname(__FILE__) . '/sec/crypto.php';
require_once dirname(__FILE__) . '/sec/SecVault.php';
require_once dirname(__FILE__) . '/sec/SecDex.php';

class ApkGen
{
    private $store;
    private $dataDir;
    private $buildsFile;
    private $secDir;

    public function __construct($dataDir, $buildsFile = null)
    {
        $this->dataDir = $dataDir;
        $this->store = new Store($dataDir);
        $this->secDir = dirname(__FILE__) . '/sec';
        if ($buildsFile === null) {
            $env = getenv('APKGEN_BUILDS_FILE');
            if ($env) {
                $buildsFile = $env;
            } elseif (defined('FCPATH')) {
                $buildsFile = FCPATH . 'include/secure_link.builds.php';
            } else {
                // extend/adm/app/apkgen -> 后端根
                $buildsFile = dirname(dirname(dirname(dirname(dirname(__FILE__))))) . '/include/secure_link.builds.php';
            }
        }
        $this->buildsFile = str_replace('\\', '/', $buildsFile);
    }

    public function store()
    {
        return $this->store;
    }

    public function buildsFile()
    {
        return $this->buildsFile;
    }

    /** 环境自检：给界面「说明页」用 */
    public function health()
    {
        // 异步出包需要的 CLI PHP 与 exec 能力探测（HTTP 大包会撞 FPM 超时）
        $cliCandidates = array('/www/server/php/74/bin/php', '/usr/bin/php',
            '/usr/local/bin/php', '/www/server/php/74/bin/php-cli');
        $cli = '';
        foreach ($cliCandidates as $c) { if (is_file($c)) { $cli = $c; break; } }
        $out = array(); $rc = 1;
        if (function_exists('exec')) @exec('echo QQBOX_EXEC_OK', $out, $rc);
        $cliOut = array(); @exec('command -v php 2>/dev/null', $cliOut, $cliRc);
        $dirOut = array(); @exec('ls /www/server/php/ 2>/dev/null | head -20', $dirOut, $dirRc);
        return array(
            'php'            => PHP_VERSION,
            'openssl'        => extension_loaded('openssl'),
            'hash_sha256'    => in_array('sha256', hash_algos()),
            'zip_deflate'    => function_exists('gzdeflate'),
            'pack_P_uint64'  => (PHP_INT_SIZE >= 8),
            'pack_J_bigend'  => (bin2hex(pack('J', 1)) === '0000000000000001'),
            'data_writable'  => is_writable($this->dataDir),
            'out_writable'   => is_writable($this->store->outDir()),
            'base_writable'  => is_writable($this->store->baseDir()),
            'inc_writable'   => is_writable(dirname($this->buildsFile)),
            'sec_template'   => is_file($this->secDir . '/shard_dex_template.dex'),
            'sec_meta'       => is_file($this->secDir . '/shard_dex_meta.json'),
            'upload_max'     => ini_get('upload_max_filesize'),
            'post_max'       => ini_get('post_max_size'),
            'memory_limit'   => ini_get('memory_limit'),
            'base_count'     => count($this->store->bases()),
            'tv_base_count'  => count($this->store->bases('tv')),
            'mobile_base_count' => count($this->store->bases('mobile')),
            'max_execution_time' => ini_get('max_execution_time'),
            'fastcgi_finish_request' => function_exists('fastcgi_finish_request'),
            'disable_functions' => ini_get('disable_functions'),
            'cli_php' => $cli,
            'exec_probe' => ($rc === 0 && in_array('QQBOX_EXEC_OK', $out)) ? 'ok' : 'fail',
            'cli_exec' => implode('|', $cliOut), 'php_dirs' => implode('|', $dirOut),
        );
    }

    /** 参数校验；返回净化后的字段 */
    public function validate($p)
    {
        $endpoint = isset($p['endpoint']) ? trim($p['endpoint']) : '';
        $appid = isset($p['appid']) ? trim($p['appid']) : '';
        $appkey = isset($p['appkey']) ? trim($p['appkey']) : '';
        $appname = isset($p['app_name']) ? trim($p['app_name']) : '';
        // 端类型白名单：缺省 mobile，保证旧调用（界面/CLI/第三方）行为完全不变
        $flavor = isset($p['flavor']) ? strtolower(trim($p['flavor'])) : 'mobile';
        if ($flavor !== 'tv' && $flavor !== 'mobile') $flavor = 'mobile';
        if ($endpoint === '') throw new RuntimeException('后台域名(endpoint)不能为空');
        if (!preg_match('#^https?://[A-Za-z0-9._:\-]+(/.*)?$#', $endpoint)) {
            throw new RuntimeException('后台域名格式不正确，需 http:// 或 https:// 开头');
        }
        $host = preg_replace('#^https?://#', '', $endpoint);
        $host = preg_replace('#/.*$#', '', $host);
        if (strlen($host) > 64) throw new RuntimeException('域名过长（>64 字符），超出分片容量');
        if ($appid === '' || !preg_match('/^\d+$/', $appid)) {
            throw new RuntimeException('APPID 必须是数字');
        }
        if ($appkey === '' || strlen($appkey) > 128) throw new RuntimeException('APPKEY 不能为空或过长');
        if (strlen($appname) > 64) throw new RuntimeException('应用名过长');
        return array(
            'endpoint' => rtrim($endpoint, '/'),
            'appid'    => $appid,
            'appkey'   => $appkey,
            'app_name' => $appname !== '' ? $appname : 'avbox',
            'flavor'   => $flavor,
        );
    }

    /** 解析 base APK（同旧版语义） */
    public function resolveBase($p)
    {
        $path = '';
        $explicit = !empty($p['base_path']) || !empty($p['base_abs']);
        if (!empty($p['base_path'])) {
            $cand = $this->store->baseDir() . '/' . basename($p['base_path']);
            if (is_file($cand)) $path = $cand;
        }
        if ($path === '' && !empty($p['base_abs'])) {
            $abs = $p['base_abs'];
            if (is_file($abs) && strtolower(substr($abs, -4)) === '.apk') $path = $abs;
        }
        if ($explicit && $path === '') {
            throw new RuntimeException('指定的 base APK 不存在或不是 .apk 文件，请检查路径');
        }
        if ($path === '') {
            // 只在同端母包里选最新一份，TV 版绝不误用手机版母包（反之亦然）
            $bases = $this->store->bases(isset($p['flavor']) ? $p['flavor'] : '');
            if (count($bases) > 0) $path = $bases[0]['path'];
        }
        if ($path === '' || !is_file($path)) {
            $tip = (isset($p['flavor']) && $p['flavor'] === 'tv') ? 'TV 版' : '手机版';
            throw new RuntimeException('未找到 ' . $tip . ' base APK，请先上传该端母包或填写服务器路径');
        }
        $h = @file_get_contents($path, false, null, 0, 4);
        if ($h === false || substr($h, 0, 2) !== 'PK') {
            throw new RuntimeException('base APK 不是合法 ZIP 文件: ' . basename($path));
        }
        return array('path' => $path, 'name' => basename($path),
                     'sha256' => hash_file('sha256', $path), 'size' => filesize($path));
    }

    /**
     * 校验基线母包必须是 secv2 母版（含 6 分片载体骨架）。
     * 返回定位结果：rawName(AAPT2 短化的 res 资源名) / dexName(ShardDex 所在 dex)
     *
     * 注：第 6 载体仍是 dex，但自 v2.2 起使用「'~' 前缀单字符串」模板，
     * 字符串池恒有序，ART 不再拒载（详见 SecDex.php 与 sec/README）。
     */
    public function inspectBase($basePath)
    {
        $buf = file_get_contents($basePath);
        if ($buf === false) throw new RuntimeException('base APK 读取失败');
        $need = array('assets/sec/a/n0.dat', 'assets/fonts/n1.dat',
                      'assets/lib/arm64-v8a/libn3.so', 'assets/cache/n4.dex');
        $names = array();
        foreach (ZipEdit::parse($buf)['cd_records'] as $r) $names[$r['name']] = true;
        foreach ($need as $n) {
            if (!isset($names[$n])) throw new RuntimeException('母包缺少分片载体 ' . $n . '，请使用 1.3.0-secv2 母版');
        }
        // res 原始资源：AAPT2 会短化路径（res/raw/sec_n2.dat -> res/IT.dat），
        // 按容器魔数 A7 5C 定位，不能用名字硬编码
        $rawName = ZipEdit::findEntryByData($buf, function ($name, $data) {
            return strpos($name, 'res/') === 0 && substr($data, 0, 2) === "\xA7\x5C";
        });
        if ($rawName === null) throw new RuntimeException('母包缺少 res 原始资源分片，请使用 1.3.0-secv2 母版');
        // 真分片 dex：必须用「斜杠类型描述符」+ 小体积双条件定位。主 dex 里 ShardMeta
        // 的 DEX_CLASS 常量含点号形式 "com.github.avbox.osc.sec.ShardDex"（10MB 级），
        // 用子串 'ShardDex' 会误中主 dex —— 误替换等于抹掉整包类，安装即闪退。
        $dexName = null;
        foreach (ZipEdit::parse($buf)['cd_records'] as $r) {
            if (!preg_match('#^classes\d+\.dex$#', $r['name'])) continue;
            $dd = ZipEdit::readEntry($buf, $r['name']);
            if ($dd !== null && strlen($dd) < 65536
                && strpos($dd, 'com/github/avbox/osc/sec/ShardDex') !== false) {
                if ($dexName !== null) {
                    throw new RuntimeException('存在多个 ShardDex 分片 dex，母包异常');
                }
                $dexName = $r['name'];
            }
        }
        if ($dexName === null) throw new RuntimeException('母包缺少 ShardDex 分片 dex，请使用 1.3.0-secv2 母版');
        unset($buf);
        return array('raw_name' => $rawName, 'dex_name' => $dexName);
    }

    /**
     * secv2 生成。$p 已通过 validate()。
     * 返回记录数组（含下载 id）。
     */
    public function build($p, $ip, $window = 60, $maxRate = 8)
    {
        if (!$this->store->rateOk($ip, $window, $maxRate)) {
            throw new RuntimeException('生成过于频繁，请稍后再试');
        }
        $base = $this->resolveBase($p);
        $sig = hash('sha256', implode('|', array(
            $p['endpoint'], $p['appid'], $p['appkey'], $p['app_name'],
            isset($p['flavor']) ? $p['flavor'] : 'mobile', $base['sha256'],
        )));
        $recent = $this->store->findRecent($sig, $window);
        if ($recent) {
            return array_merge($recent, array('dedup' => true));
        }

        $id = $this->store->create(array(
            'endpoint'      => $p['endpoint'],
            'appid'         => $p['appid'],
            'appkey_masked' => apkgen_mask($p['appkey']),
            'app_name'      => $p['app_name'],
            'flavor'        => isset($p['flavor']) ? $p['flavor'] : 'mobile',
            'base_name'     => $base['name'],
            'base_sha256'   => $base['sha256'],
            'sig'           => $sig,
            'ip'            => $ip,
        ));

        try {
            $mark = $this->inspectBase($base['path']);
            $cert = new Cert($this->dataDir);

            // 1) 本构建专属密钥 + 66 分片 + 6 容器（内部逐条自检）
            $v = SecVault::build($p, $cert->certDer());

            // 2) 真分片 dex：模板原位补丁（新模板单字符串 + '~' 前缀，恒有序）
            $dexBytes = SecDex::patch(
                $v['containers'][5],
                $this->secDir . '/shard_dex_template.dex',
                $this->secDir . '/shard_dex_meta.json'
            );

            // 3) 6 载体替换注入（n4 需要 dex 伪装头）
            $n4 = "dex\n035\x00" . pack('N', strlen($v['containers'][4])) . $v['containers'][4];
            $map = array(
                'assets/sec/a/n0.dat'           => $v['containers'][0],
                'assets/fonts/n1.dat'           => $v['containers'][1],
                $mark['raw_name']               => $v['containers'][2],
                'assets/lib/arm64-v8a/libn3.so' => $v['containers'][3],
                'assets/cache/n4.dex'           => $n4,
                $mark['dex_name']               => $dexBytes,
            );
            $zip = ZipEdit::injectMulti($base['path'], $map);
            $r = V2Signer::build($zip, $cert);

            $out = $this->store->outDir() . '/build_' . $id . '.apk';
            $tmp = $out . '.tmp';
            if (@file_put_contents($tmp, $r['apk']) !== strlen($r['apk'])) {
                throw new RuntimeException('写出 APK 失败（检查 data/out 写权限）');
            }
            @unlink($out);
            @rename($tmp, $out);
            unset($r['apk']); // 尽早释放大内存

            // 4) 回读验收：载体 / dex 补丁 / 明文 0 命中 / v2 签名核验
            $check = self::readbackSecv2($out, $cert, array(
                'raw_name' => $mark['raw_name'],
                'dex_name' => $mark['dex_name'],
                'dex_size' => strlen($dexBytes),
                'needles'  => array(
                    $p['endpoint'],
                    preg_replace('#^https?://#', '', $p['endpoint']),
                    $p['appkey'], $v['master'], $v['verify'], $v['build_id'],
                ),
            ));
            if (!$check['ok']) {
                throw new RuntimeException('签名后回读校验失败: ' . $check['error']);
            }

            // 5) 注册构建密钥到握手白名单
            SecVault::registerBuild($this->buildsFile, array(
                'master' => $v['master'], 'verify' => $v['verify'],
                'sig_digest' => $v['sig_digest'], 'epoch' => $v['epoch'],
                'appkey' => $p['appkey'], 'appid' => $p['appid'],
                'ep_https' => $v['vault']['ep_https'], 'ep_http' => $v['vault']['ep_http'],
                'build_id' => $v['build_id'],
            ));

            $fields = array(
                'status'      => 'ok',
                'out_path'    => $out,
                'out_size'    => filesize($out),
                'out_sha256'  => hash_file('sha256', $out),
                'inject_mode' => $zip['mode'],
                'entries'     => $zip['count'],
                'added'       => $zip['added'],
                'stripped_v1' => isset($zip['stripped_v1']) ? $zip['stripped_v1'] : 0,
                'block_size'  => $r['block_size'],
                'cert_sha256' => $r['cert_sha256'],
                'cert_subject'=> $r['cert_subject'],
                'build_id'    => $v['build_id'],
                'sig_digest'  => $v['sig_digest'],
                'shards'      => count($v['ids']) * AGSEC_N,
                'carriers'    => '6/6',
                'dex_patched' => $check['dex_patched'],
                'pt_hits'     => $check['pt_hits'],
                'v2_verified' => $check['v2_verified'],
                'verified'    => 1,
            );
            $this->store->finish($id, $fields);
            return array_merge($this->store->get($id), array('dedup' => false));
        } catch (Exception $e) {
            $this->store->finish($id, array(
                'status' => 'fail', 'error' => get_class($e) . ': ' . $e->getMessage(),
            ));
            throw $e;
        }
    }

    /**
     * secv2 回读验收（不依赖任何扩展，纯二进制解析 + openssl 验签）：
     *   a) 6 个载体条目齐备且以容器魔数 A7 5C 开头（dex 载体除外）
     *   b) ShardDex dex 已补丁：模板占位段消失、ShardDex 类名仍在
     *   c) 全条目明文扫描：域名/appkey/master/verify/build_id 0 命中
     *   d) v2 签名核验：重算内容摘要 + openssl_verify（证书公钥）
     */
    public static function readbackSecv2($apk, Cert $cert, $opts)
    {
        if (!is_file($apk)) return array('ok' => false, 'error' => 'APK 不存在');
        $buf = @file_get_contents($apk);
        if ($buf === false) return array('ok' => false, 'error' => 'APK 读取失败');
        try {
            $meta = json_decode(file_get_contents(
                dirname(__FILE__) . '/sec/shard_dex_meta.json'), true);
            $seg0 = $meta['segments'][0];

            $p = ZipEdit::parse($buf);
            $names = array();
            foreach ($p['cd_records'] as $r) $names[$r['name']] = true;

            // a) 载体齐备
            $carriers = array('assets/sec/a/n0.dat', 'assets/fonts/n1.dat',
                $opts['raw_name'], 'assets/lib/arm64-v8a/libn3.so', 'assets/cache/n4.dex');
            foreach ($carriers as $c) {
                if (!isset($names[$c])) return array('ok' => false, 'error' => '载体缺失: ' . $c);
                $d = ZipEdit::readEntry($buf, $c);
                if ($c === 'assets/cache/n4.dex') $d = substr($d, 12); // 剥 dex 伪装头
                if (substr($d, 0, 2) !== "\xA7\x5C") {
                    return array('ok' => false, 'error' => '载体魔数异常: ' . $c);
                }
            }
            if (!isset($names[$opts['dex_name']])) {
                return array('ok' => false, 'error' => 'ShardDex dex 缺失');
            }

            // b) dex 已补丁：占位段不再出现 + 类名仍在 + 体积等于补丁后模板 +
            //    '~' 前缀仍在（保证 string_ids 有序，ART 才会加载这个 dex）
            $dexData = ZipEdit::readEntry($buf, $opts['dex_name']);
            $dexPatched = (strpos($dexData, $seg0) === false)
                && (strpos($dexData, 'com/github/avbox/osc/sec/ShardDex') !== false)
                && isset($opts['dex_size']) && strlen($dexData) === (int)$opts['dex_size']
                && strpos($dexData, '~') !== false;
            if (!$dexPatched) return array('ok' => false, 'error' => 'ShardDex dex 补丁未生效');

            // c) 明文 0 命中
            $hits = 0;
            foreach ($p['cd_records'] as $r) {
                $data = ZipEdit::readEntry($buf, $r['name']);
                if ($data === null) continue;
                foreach ($opts['needles'] as $nd) {
                    if ($nd !== '' && strpos($data, $nd) !== false) $hits++;
                }
            }
            if ($hits > 0) return array('ok' => false, 'error' => '明文泄漏命中 x' . $hits);

            // d) v2 签名核验
            if (!self::verifyV2($buf, $cert)) {
                return array('ok' => false, 'error' => 'v2 签名核验失败');
            }

            return array('ok' => true, 'dex_patched' => true, 'pt_hits' => 0, 'v2_verified' => true);        } catch (Exception $e) {
            return array('ok' => false, 'error' => $e->getMessage());
        }
    }

    /**
     * 核验 APK Signing Block v2：
     *   1) 按规范解析出 signedData / signature / publicKey
     *   2) openssl_verify(signedData, sig, pubkey, SHA256)
     *   3) signedData 里的内容摘要与重算值比对（防字节级篡改）
     */
    public static function verifyV2($buf, Cert $cert)
    {
        $e = ZipEdit::findEocd($buf);
        // EOCD: sig4 disk2 cddisk2 diskcnt2 total2 cd_size4(+12) cd_off4(+16) commentlen2
        $v = unpack('Vcd_size/Vcd_off', substr($buf, $e + 12, 8));
        $cdOff = $v['cd_off'];
        if ($cdOff < 24 || substr($buf, $cdOff - 16, 16) !== ZipEdit::BLOCK_MAGIC) return false;
        $size = unpack('P', substr($buf, $cdOff - 24, 8))[1]; // P = uint64 小端（APK 规范）
        $blockStart = $cdOff - 8 - $size;
        if ($blockStart < 0) return false;

        $o = $blockStart + 8;
        $pairLen = unpack('P', substr($buf, $o, 8))[1];
        $pairId = unpack('V', substr($buf, $o + 8, 4))[1];
        if ($pairId !== V2Signer::ID_V2) return false;
        $val = substr($buf, $o + 12, $pairLen - 4);

        // v2 value: lp(signers_seq); signers_seq body = lp(signer)
        $o = 0;
        $outer = unpack('V', substr($val, $o, 4))[1]; $o += 4;
        if ($outer !== strlen($val) - 4) return false;
        $sl = unpack('V', substr($val, $o, 4))[1]; $o += 4;
        $signer = substr($val, $o, $sl);
        $o = 0;
        $l = unpack('V', substr($signer, $o, 4))[1]; $o += 4;
        $signedData = substr($signer, $o, $l); $o += $l;
        $l = unpack('V', substr($signer, $o, 4))[1]; $o += 4;
        $signaturesSeq = substr($signer, $o, $l); $o += $l;
        $l = unpack('V', substr($signer, $o, 4))[1]; $o += 4;
        $pubKeyDer = substr($signer, $o, $l);

        // signaturesSeq body = lp(rec); rec = algo(4) + lp(sig)
        $l = unpack('V', substr($signaturesSeq, 0, 4))[1];
        $rec = substr($signaturesSeq, 4, $l);
        $algo = unpack('V', substr($rec, 0, 4))[1];
        if ($algo !== V2Signer::ALGO) return false;
        $sl2 = unpack('V', substr($rec, 4, 4))[1];
        $signature = substr($rec, 8, $sl2);

        $pubPem = "-----BEGIN PUBLIC KEY-----\n"
            . chunk_split(base64_encode($pubKeyDer), 64, "\n")
            . "-----END PUBLIC KEY-----\n";
        $pub = openssl_pkey_get_public($pubPem);
        if ($pub === false) return false;
        if (openssl_verify($signedData, $signature, $pub, OPENSSL_ALGO_SHA256) !== 1) return false;

        // signedData: lp(digests_seq) + lp(certs_seq) + lp(attrs_seq)
        $l = unpack('V', substr($signedData, 0, 4))[1];
        $digestsSeq = substr($signedData, 4, $l);
        $l = unpack('V', substr($digestsSeq, 0, 4))[1];
        $drec = substr($digestsSeq, 4, $l);
        $dalgo = unpack('V', substr($drec, 0, 4))[1];
        if ($dalgo !== V2Signer::ALGO) return false;
        $dl = unpack('V', substr($drec, 4, 4))[1];
        $digestIn = substr($drec, 8, $dl);

        // 重算内容摘要：entries / CD / EOCD(cd_off 替换为 block 起始偏移)
        $entries = substr($buf, 0, $blockStart);
        $cd = substr($buf, $cdOff, $v['cd_size']);
        // EOCD: 从 $e 到文件尾（含注释）
        $eocdReal = substr($buf, $e);
        $digestCalc = ZipEdit::contentDigest($entries, $cd, $eocdReal, $blockStart);
        return hash_equals($digestIn, $digestCalc);
    }
}
