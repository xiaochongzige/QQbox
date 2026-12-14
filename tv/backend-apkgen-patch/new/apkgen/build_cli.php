<?php
/**
 * build_cli.php —— secv2 离线加密出包 CLI（可在服务器命令行直接跑，也可用于排查）。
 *
 * 用法：
 *   php build_cli.php --base /path/base.apk --out /path/out.apk \
 *        --endpoint http://your.domain --appid 10000 --appkey 你的key \
 *        [--appname avbox] [--flavor mobile|tv] [--data-dir /path/to/apkgen/data] [--builds-file /path/secure_link.builds.json]
 *
 * 与后台界面共用 ApkGen / SecVault / SecDex / ZipEdit / Cert / V2Signer，产物一致。
 * 出包流程：生成该构建专属 master/verify/build_id -> 66 分片三层加密 ->
 *   6 载体替换注入 -> v2 重签 -> 回读验收（明文 0 命中 + v2 核验）-> 注册握手白名单。
 * 退出码 0=成功，1=失败；成功时最后一行输出 JSON 摘要（不含任何密钥）。
 */
if (PHP_SAPI !== 'cli') {
    exit('仅限 CLI');
}
require_once dirname(__FILE__) . '/ApkGen.php';

$opt = array(
    'base' => '', 'out' => '', 'endpoint' => '',
    'appid' => '', 'appkey' => '', 'appname' => 'avbox', 'flavor' => 'mobile',
    'data-dir' => dirname(__FILE__) . '/data',
    'builds-file' => '',
);
foreach ($argv as $i => $a) {
    if ($i === 0 || substr($a, 0, 2) !== '--') continue;
    $k = substr($a, 2);
    $v = isset($argv[$i + 1]) && substr($argv[$i + 1], 0, 2) !== '--' ? $argv[$i + 1] : '1';
    $opt[$k] = $v;
}
if ($opt['base'] === '' || $opt['out'] === '' || $opt['endpoint'] === '') {
    fwrite(STDERR, "缺少 --base / --out / --endpoint\n");
    exit(1);
}

try {
    $g = new ApkGen($opt['data-dir'], $opt['builds-file'] !== '' ? $opt['builds-file'] : null);
    $p = $g->validate(array(
        'endpoint' => $opt['endpoint'],
        'appid'    => $opt['appid'],
        'appkey'   => $opt['appkey'],
        'app_name' => $opt['appname'],
        'flavor'   => $opt['flavor'],
    ));
    $p['base_abs'] = $opt['base'];
    $r = $g->build($p, 'cli');
    if (!empty($r['dedup'])) {
        fwrite(STDERR, "命中去重，复用已有成品 id=" . $r['id'] . "\n");
    }
    $dir = dirname($opt['out']);
    if (!is_dir($dir) && !@mkdir($dir, 0755, true) && !is_dir($dir)) {
        throw new RuntimeException('无法创建输出目录: ' . $dir);
    }
    if (!@copy($r['out_path'], $opt['out'])) {
        throw new RuntimeException('复制成品失败');
    }
    echo json_encode(array(
        'ok' => 1, 'id' => $r['id'], 'out' => $opt['out'],
        'size' => filesize($opt['out']),
        'sha256' => hash_file('sha256', $opt['out']),
        'entries' => $r['entries'], 'added' => $r['added'],
        'inject_mode' => $r['inject_mode'],
        'stripped_v1' => $r['stripped_v1'],
        'block_size' => $r['block_size'],
        'cert_sha256' => $r['cert_sha256'],
        'build_id' => $r['build_id'],
        'sig_digest' => $r['sig_digest'],
        'shards' => $r['shards'],
        'carriers' => $r['carriers'],
        'dex_patched' => $r['dex_patched'],
        'pt_hits' => $r['pt_hits'],
        'v2_verified' => $r['v2_verified'],
    ), JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES) . "\n";
    exit(0);
} catch (Exception $e) {
    fwrite(STDERR, 'FAILED: ' . get_class($e) . ': ' . $e->getMessage() . "\n");
    exit(1);
}
