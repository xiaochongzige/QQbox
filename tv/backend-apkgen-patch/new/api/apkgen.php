<?php
/*
* Name:生成APK接口
* Sort:1
* Version:1.0
* Author:AVBox Bridge
*
* 分发：admin/ajax.php?act=app_apkgen_<op>
*   app_apkgen_build     生成并签名
*   app_apkgen_upload    上传 base 母包
*   app_apkgen_records   生成记录
*   app_apkgen_health    环境自检
*   app_apkgen_meta      从应用表取默认 appid/appkey/endpoint
*   app_apkgen_download  下载成品（直接输出二进制）
*   app_apkgen_delete    删除成品文件与记录
*/
if (!isset($islogin)) header("Location: /"); //非法访问

require_once FCPATH . 'extend/adm/app/apkgen/ApkGen.php';
require_once FCPATH . 'extend/adm/app/apkgen/defaults.php';

function apkgen_dir()
{
    return FCPATH . 'extend/adm/app/apkgen/data';
}

function apkgen_obj()
{
    return new ApkGen(apkgen_dir());
}

function apkgen_ip()
{
    return isset($_SERVER['REMOTE_ADDR']) ? $_SERVER['REMOTE_ADDR'] : '0.0.0.0';
}

/* ---------------------------------------------------------------- 元信息 */
if ($act == 'meta') {
    $apps = array();
    try {
        $rows = Db::table('app')->field('id,name,appkey')->select();
        if (is_array($rows)) {
            foreach ($rows as $r) {
                $apps[] = array(
                    'appid'   => isset($r['id']) ? (string)$r['id'] : '',
                    'name'    => isset($r['name']) ? $r['name'] : '',
                    'appkey'  => isset($r['appkey']) ? $r['appkey'] : '',
                );
            }
        }
    } catch (Exception $e) {
        $apps = array();
    }
    $g = apkgen_obj();
    json(200, array(
        'endpoint' => apkgen_current_endpoint(),
        'apps'     => $apps,
        'bases'    => $g->store()->bases(),
        'flavor_counts' => array(
            'mobile' => count($g->store()->bases('mobile')),
            'tv'     => count($g->store()->bases('tv')),
        ),
        'health'   => $g->health(),
    ));
}

/* ---------------------------------------------------------------- 环境自检 */
if ($act == 'health') {
    json(200, apkgen_obj()->health());
}

/* ---------------------------------------------------------------- 上传母包 */
if ($act == 'upload') {
    if (!isset($_FILES['base_apk_file']) || $_FILES['base_apk_file']['error'] != UPLOAD_ERR_OK) {
        $codes = array(
            UPLOAD_ERR_INI_SIZE => '超过 upload_max_filesize', UPLOAD_ERR_FORM_SIZE => '超过表单限制',
            UPLOAD_ERR_PARTIAL => '仅上传了部分文件', UPLOAD_ERR_NO_FILE => '没有选择文件',
        );
        $e = isset($_FILES['base_apk_file']) ? $_FILES['base_apk_file']['error'] : UPLOAD_ERR_NO_FILE;
        json(201, '上传失败: ' . (isset($codes[$e]) ? $codes[$e] : ('错误码 ' . $e))
            . '（可在 php.ini 调大 upload_max_filesize/post_max_size，或改用「服务器路径」）');
    }
    $f = $_FILES['base_apk_file'];
    if (strtolower(substr($f['name'], -4)) != '.apk') json(201, '仅允许 .apk 文件');
    // 快速校验是 zip：读前 4 字节
    $h = @file_get_contents($f['tmp_name'], false, null, 0, 4);
    if ($h === false || substr($h, 0, 2) != 'PK') json(201, '文件不是合法 APK(zip)');
    // 上传时按界面当前「生成端」落标记，母包才会被对应端的下拉框选中
    $flavor = (isset($_POST['flavor']) && strtolower(trim($_POST['flavor'])) === 'tv') ? 'tv' : 'mobile';
    try {
        $r = apkgen_obj()->store()->saveBase($f['tmp_name'], $f['name'], $flavor);
        json(200, $r);
    } catch (Exception $e) {
        json(201, $e->getMessage());
    }
}

/* ---------------------------------------------------------------- 生成 */
if ($act == 'build') {
    try {
        $g = apkgen_obj();
        $p = $g->validate(array(
            'endpoint' => isset($_POST['endpoint']) ? $_POST['endpoint'] : '',
            'appid'    => isset($_POST['appid']) ? $_POST['appid'] : '',
            'appkey'   => isset($_POST['appkey']) ? $_POST['appkey'] : '',
            'app_name' => isset($_POST['app_name']) ? $_POST['app_name'] : '',
            'flavor'   => isset($_POST['flavor']) ? $_POST['flavor'] : 'mobile',
            'base_path'=> isset($_POST['base_path']) ? $_POST['base_path'] : '',
            'base_abs' => isset($_POST['base_abs']) ? $_POST['base_abs'] : '',
        ));
        $p['base_path'] = isset($_POST['base_path']) ? $_POST['base_path'] : '';
        $p['base_abs']  = isset($_POST['base_abs']) ? $_POST['base_abs'] : '';
        $r = $g->build($p, apkgen_ip());
        // secv2：不再返回任何明文对接字段（域名/appid/appkey 已烧进分片，后台也不需要回显）。
        // 回报的是本次构建的密钥指纹与验收结果，便于管理员确认「这个包属于这套后台」。
        json(200, array(
            'id'          => $r['id'],
            'dedup'       => !empty($r['dedup']),
            'status'      => $r['status'],
            'out_size'    => $r['out_size'],
            'out_sha256'  => $r['out_sha256'],
            'build_id'    => isset($r['build_id']) ? $r['build_id'] : '',
            'sig_digest'  => isset($r['sig_digest']) ? $r['sig_digest'] : '',
            'shards'      => isset($r['shards']) ? $r['shards'] : 0,
            'carriers'    => isset($r['carriers']) ? $r['carriers'] : '',
            'dex_patched' => !empty($r['dex_patched']),
            'pt_hits'     => isset($r['pt_hits']) ? $r['pt_hits'] : 0,
            'v2_verified' => !empty($r['v2_verified']),
            'entries'     => $r['entries'],
            'stripped_v1' => isset($r['stripped_v1']) ? $r['stripped_v1'] : 0,
            'cert_sha256' => $r['cert_sha256'],
            'base_name'   => isset($r['base_name']) ? $r['base_name'] : '',
            'download'    => 'ajax.php?act=app_apkgen_download&id=' . $r['id'],
        ));
    } catch (Exception $e) {
        json(201, $e->getMessage());
    }
}

/* ---------------------------------------------------------------- 记录 */
if ($act == 'records') {
    $rows = apkgen_obj()->store()->records(50);
    foreach ($rows as &$r) {
        unset($r['sig'], $r['ip'], $r['out_path']);
        $r['download'] = 'ajax.php?act=app_apkgen_download&id=' . $r['id'];
    }
    unset($r);
    json(200, array('records' => $rows));
}

/* ---------------------------------------------------------------- 下载 */
if ($act == 'download') {
    $id = isset($_GET['id']) ? intval($_GET['id']) : 0;
    $r = apkgen_obj()->store()->get($id);
    if (!$r || $r['status'] != 'ok' || empty($r['out_path']) || !is_file($r['out_path'])) {
        json(404, 'APK 不存在或尚未生成');
    }
    while (ob_get_level() > 0) { ob_end_clean(); } // 清掉任何意外输出，保证 APK 字节干净
    $isTv = isset($r['flavor']) && $r['flavor'] === 'tv';
    $name = ($isTv ? 'CatTV_TV_' : 'AVBox_')
        . preg_replace('/[^A-Za-z0-9_-]/', '_', $r['app_name']) . '_' . $id . '.apk';
    header('Content-Type: application/vnd.android.package-archive');
    header('Content-Disposition: attachment; filename="' . $name . '"');
    header('Content-Length: ' . filesize($r['out_path']));
    header('Cache-Control: no-store');
    readfile($r['out_path']);
    exit;
}

/* ---------------------------------------------------------------- 删除 */
if ($act == 'delete') {
    $id = isset($_POST['id']) ? intval($_POST['id']) : 0;
    $st = apkgen_obj()->store();
    $r = $st->get($id);
    if (!$r) json(201, '记录不存在');
    if (!empty($r['out_path']) && is_file($r['out_path'])) @unlink($r['out_path']);
    $st->finish($id, array('status' => 'deleted', 'out_path' => ''));
    json(200, '已删除');
}

json(201, '未知操作: ' . $act);
