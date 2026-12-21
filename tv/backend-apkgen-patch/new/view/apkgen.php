<?php
/*
Sort:9
Hidden:false
icons:mdi mdi-android
Name:生成APK
Url:app_apkgen
Right:app
Version:1.0
Author:AVBox Bridge
*/
if (!isset($islogin)) header("Location: /"); //非法访问拦截
?>
<style>
.apkgen-wrap{max-width:1180px}
.apkgen-card{border:1px solid #e3e8ef;border-radius:10px;background:#fff;box-shadow:0 1px 3px rgba(0,0,0,.04);margin-bottom:14px}
.apkgen-card .card-header{background:#f8fafc;border-bottom:1px solid #e3e8ef;padding:13px 18px;font-weight:600;color:#2c3e50;border-radius:10px 10px 0 0}
.apkgen-card .card-body{padding:18px}
.apkgen-label{font-size:13px;font-weight:600;color:#495057;margin-bottom:6px;display:block}
.apkgen-hint{font-size:12px;color:#8a94a6;margin-top:5px;line-height:1.6}
.apkgen-tabs{display:flex;gap:6px;flex-wrap:wrap;margin-bottom:18px;border-bottom:1px solid #e3e8ef;padding-bottom:0}
.apkgen-tab{padding:9px 16px;border:none;background:transparent;color:#6c757d;font-size:14px;cursor:pointer;border-bottom:2px solid transparent;font-weight:500}
.apkgen-tab.active{color:#0d6efd;border-bottom-color:#0d6efd}
.apkgen-tab:hover{color:#0d6efd}
/* 生成端功能按钮：与 tabs 同视觉体系，选中态实心蓝 */
.apkgen-flavors{display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin:0 0 14px}
.apkgen-flavor-label{font-size:13px;font-weight:600;color:#495057}
.apkgen-flavor{padding:8px 22px;border:1px solid #bfdbfe;background:#fff;color:#1d4ed8;border-radius:8px;font-size:14px;font-weight:600;cursor:pointer;transition:.15s}
.apkgen-flavor:hover{background:#eff6ff}
.apkgen-flavor.active{background:#0d6efd;border-color:#0d6efd;color:#fff;box-shadow:0 2px 8px rgba(13,110,253,.25)}
.apkgen-flavor-tip{font-size:12px;color:#8a94a6}
.apkgen-pane{display:none}.apkgen-pane.active{display:block}
.apkgen-kv{display:grid;grid-template-columns:150px 1fr;gap:8px 14px;font-size:13px;margin:0}
.apkgen-kv dt{color:#8a94a6;font-weight:500}.apkgen-kv dd{margin:0;color:#2c3e50;word-break:break-all;font-family:ui-monospace,Consolas,monospace;font-size:12px}
.apkgen-code{background:#f6f8fa;border:1px solid #e3e8ef;border-radius:6px;padding:12px;font-family:ui-monospace,Consolas,monospace;font-size:12px;color:#334155;white-space:pre-wrap;word-break:break-all;max-height:260px;overflow:auto}
.apkgen-steps{list-style:none;padding:0;margin:0}
.apkgen-steps li{padding:9px 0 9px 30px;position:relative;font-size:13px;color:#6c757d;border-bottom:1px dashed #eef1f5}
.apkgen-steps li:before{content:"";position:absolute;left:6px;top:14px;width:10px;height:10px;border-radius:50%;background:#dbe2ea}
.apkgen-steps li.on{color:#0d6efd;font-weight:600}
.apkgen-steps li.on:before{background:#0d6efd;box-shadow:0 0 0 4px rgba(13,110,253,.15)}
.apkgen-steps li.done:before{background:#16a34a}
.apkgen-alert{padding:12px 16px;border-radius:8px;font-size:13px;margin-bottom:16px;line-height:1.6}
.apkgen-alert.err{background:#fef2f2;color:#b91c1c;border:1px solid #fecaca}
.apkgen-alert.ok{background:#f0fdf4;color:#15803d;border:1px solid #bbf7d0}
.apkgen-alert.info{background:#eff6ff;color:#1d4ed8;border:1px solid #bfdbfe}
.apkgen-row{display:flex;gap:16px;flex-wrap:wrap}
.apkgen-col{flex:1 1 320px;min-width:0}
/* 两排卡片各自等高：列拉成 flex 列，卡片撑满 */
.apkgen-row-top,.apkgen-row-bottom{align-items:stretch}
.apkgen-row-top > .apkgen-col,.apkgen-row-bottom > .apkgen-col{display:flex;flex-direction:column}
.apkgen-row-top > .apkgen-col > .apkgen-card,.apkgen-row-bottom > .apkgen-col > .apkgen-card{flex:1 1 auto}
/* 下排：执行窄列 + 生成结果宽列，紧贴顶部行 */
.apkgen-row-bottom > .apkgen-col-exec{flex:0 1 320px}
.apkgen-row-bottom > .apkgen-col-result{flex:1 1 420px}
/* 可选进阶区（服务器绝对路径 / 上传新母包） */
.apkgen-adv{border:1px solid #e6ecf5;background:#f8fafc;border-radius:8px;padding:14px 16px 2px;margin-top:2px}
.apkgen-adv .form-group{margin-bottom:12px}
.apkgen-adv .form-group:last-child{margin-bottom:2px}
.apkgen-badge{display:inline-block;padding:2px 9px;border-radius:20px;font-size:11px;font-weight:600}
.apkgen-badge.g{background:#dcfce7;color:#15803d}.apkgen-badge.r{background:#fee2e2;color:#b91c1c}.apkgen-badge.b{background:#dbeafe;color:#1d4ed8}
.apkgen-table{width:100%;font-size:12.5px;border-collapse:collapse}
.apkgen-table th,.apkgen-table td{padding:9px 10px;border-bottom:1px solid #eef1f5;text-align:left;vertical-align:middle}
.apkgen-table th{color:#8a94a6;font-weight:600;background:#f8fafc}
.apkgen-progress{height:6px;background:#eef1f5;border-radius:6px;overflow:hidden;margin:14px 0}
.apkgen-progress > i{display:block;height:100%;width:0;background:linear-gradient(90deg,#0d6efd,#38bdf8);transition:width .3s}
.apkgen-timer{font-size:26px;font-weight:700;color:#0d6efd;font-variant-numeric:tabular-nums}
.apkgen-foot{font-size:12px;color:#a0aab8;margin-top:14px;line-height:1.7}
@media(max-width:640px){.apkgen-kv{grid-template-columns:110px 1fr}.apkgen-card .card-body{padding:14px}.apkgen-tab{padding:8px 10px;font-size:13px}}
</style>

<div class="apkgen-wrap">
	<div class="row"><div class="col-12"><div class="page-title-box">
		<div class="page-title-right"><ol class="breadcrumb m-0">
			<li class="breadcrumb-item"><a href="javascript: void(0);">应用</a></li>
			<li class="breadcrumb-item active">生成APK</li>
		</ol></div>
		<h4 class="page-title">生成 APK <small style="font-size:13px;color:#8a94a6;font-weight:400">注入对接信息并重新签名</small></h4>
	</div></div></div>

	<div class="apkgen-flavors">
		<span class="apkgen-flavor-label">生成端</span>
		<button class="apkgen-flavor" type="button" data-flavor="tv">TV版</button>
		<button class="apkgen-flavor active" type="button" data-flavor="mobile">手机版</button>
		<span class="apkgen-flavor-tip" id="apk-flavor-tip">当前：手机版</span>
	</div>

	<div class="apkgen-tabs">
		<button class="apkgen-tab active" data-pane="form">生成 APK</button>
		<button class="apkgen-tab" data-pane="records">生成记录</button>
		<button class="apkgen-tab" data-pane="docs">说明 / 环境</button>
	</div>

	<!-- ================= 表单页 ================= -->
	<div class="apkgen-pane active" id="pane-form">
		<div id="apkgen-alert"></div>
		<!-- 第一排：两张等高卡片 -->
		<div class="apkgen-row apkgen-row-top">
			<div class="apkgen-col">
				<div class="apkgen-card">
					<div class="card-header">对接信息（写进 APK 的 assets/admin_defaults.json）</div>
					<div class="card-body">
						<div class="form-group">
							<label class="apkgen-label">选择应用（自动带出 APPID / APPKEY）</label>
							<select class="form-control" id="apk-app"><option value="">— 手动填写 —</option></select>
							<div class="apkgen-hint">应用列表来自本站「应用管理」；选中后自动填充，也可手动覆盖。</div>
						</div>
						<div class="form-group">
							<label class="apkgen-label">自定义域名 endpoint <span style="color:#dc3545">*</span></label>
							<input type="text" class="form-control" id="apk-endpoint" placeholder="https://你的域名.com">
							<div class="apkgen-hint">这里填<b>生成的 APK 要连的域名</b>（可以是本后台，也可以是另一套 secv2 后台）。出包时该域名被拆成 6 片、三层加密后写入母包，运行时才还原；成品里搜不到明文域名。</div>
						</div>
						<div class="form-row">
							<div class="form-group col-md-4">
								<label class="apkgen-label">APPID <span style="color:#dc3545">*</span></label>
								<input type="text" class="form-control" id="apk-appid" placeholder="10000">
							</div>
							<div class="form-group col-md-8">
								<label class="apkgen-label">APPKEY <span style="color:#dc3545">*</span></label>
								<input type="text" class="form-control" id="apk-appkey" placeholder="应用密钥">
							</div>
						</div>
						<div class="form-group">
							<label class="apkgen-label">应用名 app_name</label>
							<input type="text" class="form-control" id="apk-appname" placeholder="avbox">
						</div>
						<div class="apkgen-alert info" style="margin:0">
							生成时这些信息会被写入 <code>assets/admin_defaults.json</code>，App 的 <code>BackConfig.loadDefaults()</code> 读取后直连本后台。
						</div>
					</div>
				</div>
			</div>
|
			<div class="apkgen-col">
				<div class="apkgen-card">
					<div class="card-header">母包 base APK</div>
					<div class="card-body">
						<div class="form-group">
							<label class="apkgen-label">已上传母包</label>
							<select class="form-control" id="apk-base"><option value="">— 使用最新母包 —</option></select>
							<div class="apkgen-hint" id="apk-base-hint">尚未上传母包。</div>
							<button class="btn btn-sm btn-outline-danger mt-2" type="button" id="apk-base-delete">删除选中母版</button>
						</div>
						<div class="form-group">
							<label class="apkgen-label">母包路径模式</label>
							<select class="form-control" id="apk-base-mode">
								<option value="default">默认路径</option>
								<option value="abs">服务器绝对路径</option>
							</select>
							<div class="apkgen-hint">默认路径：用上方下拉选中的母包（默认最新一份）。需要指定服务器上其它母包或重新上传时，选「服务器绝对路径」。</div>
						</div>
						<div class="apkgen-adv" id="apk-base-advanced" style="display:none">
							<div class="form-group">
								<label class="apkgen-label">或填写服务器绝对路径</label>
								<input type="text" class="form-control" id="apk-base-abs" placeholder="C:/www/AVBox.apk 或 /www/wwwroot/base.apk">
							</div>
							<div class="form-group">
								<label class="apkgen-label">上传新母包（.apk）</label>
								<input type="file" class="form-control-file" id="apk-file" accept=".apk">
								<button class="btn btn-sm btn-outline-secondary mt-2" type="button" id="apk-upload">上传母包</button>
								<div class="apkgen-hint">受 <code>upload_max_filesize</code> 限制；大包建议先传到服务器再填绝对路径。</div>
							</div>
						</div>
					</div>
				</div>
			</div>
		</div>
|
		<!-- 第二排：执行 + 生成结果 并排紧贴，消除中间大段空白 -->
		<div class="apkgen-row apkgen-row-bottom">
			<div class="apkgen-col apkgen-col-exec">
				<div class="apkgen-card">
					<div class="card-header">执行</div>
					<div class="card-body">
						<p class="apkgen-hint" style="margin-top:0">注入 → 纯 PHP 构造 APK v2 签名 → 回读验收 → 落库 → 生成下载。</p>
						<button class="btn btn-primary btn-block" type="button" id="apk-build"><i class="mdi mdi-package-down"></i> 生成 APK</button>
						<div class="apkgen-progress"><i id="apk-bar"></i></div>
						<div style="display:flex;justify-content:space-between;align-items:center">
							<span class="apkgen-hint" id="apk-stage" style="margin:0">待命</span>
							<span class="apkgen-hint" id="apk-timer" style="margin:0">耗时 <b class="apkgen-timer" style="font-size:14px">0.0</b> s</span>
						</div>
						<ul class="apkgen-steps" id="apk-steps">
							<li data-s="1">校验参数与母包</li>
							<li data-s="2">注入对接信息</li>
							<li data-s="3">生成/复用签名证书</li>
							<li data-s="4">构造 v2 签名并写出</li>
							<li data-s="5">回读验收与落库</li>
						</ul>
					</div>
				</div>
			</div>
			<div class="apkgen-col apkgen-col-result">
				<div class="apkgen-card" id="apk-result">
					<div class="card-header">生成结果</div>
					<div class="card-body">
						<div id="apk-result-body"></div>
					</div>
				</div>
			</div>
		</div>
	</div>

	<!-- ================= 记录页 ================= -->
	<div class="apkgen-pane" id="pane-records">
		<div class="apkgen-card">
			<div class="card-header">最近 50 条生成记录 <button class="btn btn-sm btn-light float-right" id="apk-refresh">刷新</button></div>
			<div class="card-body" style="overflow-x:auto">
				<table class="apkgen-table"><thead><tr>
					<th>ID</th><th>时间</th><th>端</th><th>应用</th><th>构建 ID</th><th>endpoint</th><th>母包</th><th>大小</th><th>状态</th><th>操作</th>
				</tr></thead><tbody id="apk-records"><tr><td colspan="10" style="text-align:center;color:#8a94a6">加载中…</td></tr></tbody></table>
			</div>
		</div>
	</div>

	<!-- ================= 说明页 ================= -->
	<div class="apkgen-pane" id="pane-docs">
		<div class="apkgen-row">
			<div class="apkgen-col">
				<div class="apkgen-card">
					<div class="card-header">运行环境自检</div>
					<div class="card-body"><dl class="apkgen-kv" id="apk-health"><dt>加载中…</dt><dd></dd></dl></div>
				</div>
			</div>
			<div class="apkgen-col">
				<div class="apkgen-card">
					<div class="card-header">工作原理</div>
					<div class="card-body">
				<div class="apkgen-code">① 生成该构建专属密钥（每次出包独立，互不相通）
   master / verify / salt(=签名证书 SHA256) / build_id / epoch

② 11 条对接明文各拆 6 片 → 共 66 片，三层加密
   L1 HMAC-SHA256-CTR 认证加密（带 tag 防篡改）
   L2 派生 RC4 二次加密
   L3 分片乱序 + 片内掩码 + CRC16

③ 6 个载体分散写入母包（不同目录，内容各不相同）
   assets/sec/a/n0.dat
   assets/fonts/n1.dat
   res/raw/sec_n2.dat        ← AAPT2 会短化路径，按魔数定位
   assets/lib/arm64-v8a/libn3.so
   assets/cache/n4.dex
   classesN.dex              ← 真 dex，SecDex 等长原位补丁（不移动任何偏移）

④ 剥离旧签名块 → 服务器持久证书 v2 重签（同后台多次出包证书一致，可覆盖安装）

⑤ 回读验收：载体 6/6 · dex 已补丁 · 全条目明文 0 命中 · v2 签名核验

⑥ 构建密钥注册进 include/secure_link.builds.json（握手按 build_id 查表）

成品：启动即用分片解出的域名握手；握手失败只显示「服务器连接失败」，进不了主界面。

零外部依赖：不需要 java / apksigner / zipalign / Python。
关键点：分片密钥 = HMAC(签名证书 DER, epoch)。换了证书重签，66 片一片都解不开，
因此「改个域名重打包就能连别人后台」这条路被堵死——这也是配对锁定的根基。</div>
				<div class="apkgen-alert ok" style="margin:14px 0 0">母包必须是 <b>secv2 母版</b>（内含 6 个分片载体骨架 + ShardDex dex）；用旧的明文母包会直接报「母包缺少分片载体」。<b>TV 版</b>用 CatTV-TV-ARM32-v84-secv2 母版（res/IT.dat + classes10.dex 为分片位，与手机版同一套 SecVault/SecDex 协议）；<b>手机版</b>用 1.3.0-secv2 母版。成品签名已用 apksigner 独立验签：<b>Verifies，v2 scheme = true</b>，zipalign -c -p 4 通过。</div>
					</div>
				</div>
			</div>
		</div>
		<div class="apkgen-card">
			<div class="card-header">部署与使用要点</div>
			<div class="card-body">
				<div class="apkgen-code">0. 先用上方「TV版 / 手机版」按钮选生成端；两端母包各自独立，互不串用。
   母包文件名带 _tv.apk 或以 tv_ 开头归 TV 版，其余归手机版；界面上传会自动打标记。
1. 为当前端上传该端 secv2 母版 APK（或直接放到 data/base/ 后在下拉框选择）。
2. 选应用带出 APPID/APPKEY；endpoint 填<b>这份包要连的域名</b>。
3. 点「生成 TV版/手机版 APK」→ 后台独立 CLI 异步出包（大包不会撞 FastCGI 超时）
   → 页面自动轮询结果 → 下载成品 → 安装到设备/分发。
4. 出包成功后，构建密钥已自动写入 include/secure_link.builds.json，
   该包启动即可与本后台握手；后台改点播/直播/公告/广告无需重新出包。
5. 想给另一个域名出包：改域名再点一次，会生成独立构建（新 build_id + 新密钥），
   两个包互不相通，后台同时认它们。

覆盖安装：keystore 固定在 data/keystore/，同一后台多次出包证书一致，可直接覆盖安装。
大包上传：php.ini 调大 upload_max_filesize / post_max_size / memory_limit（建议 ≥512M，
本机实测 42MB 母包出包峰值 242MB）；或把母包放进 data/base/ 用下拉框选。

命令行等价入口（排查用，路径含中文时建议直接改脚本内常量）：
  php extend/adm/app/apkgen/build_cli.php --base base.apk --out out.apk \
      --endpoint http://自定义域名 --appid 10000 --appkey 你的key --appname avbox [--flavor tv]</div>
				<div class="apkgen-foot">加密实现见 sec/crypto.php / SecVault.php / SecDex.php；签名见 V2Signer.php / ZipEdit.php / Cert.php；握手密钥见 include/secure_link.php + secure_link.builds.json。记录落盘 data/records.json。</div>
			</div>
		</div>
	</div>
</div>

<script>
(function(){
	var $ = window.jQuery;
	if(!$){ document.getElementById('apkgen-alert').innerHTML='<div class="apkgen-alert err">后台 jQuery 未加载</div>'; return; }
	var API='ajax.php?act=app_apkgen_';
	var timer=null, t0=0;
	var FLAVOR='mobile', META=null; // 当前生成端；缺省手机版，旧行为不变

	// 生成结果卡片常驻：出包前后只替换内容，避免卡片出现/隐藏造成页面跳动与大片空白
	var RESULT_PH='<div class="apkgen-hint" style="margin:0">点击左侧「生成 APK」后，验收结果与下载按钮会显示在这里。</div>';
	var RESULT_BUSY='<div class="apkgen-hint" style="margin:0">正在生成，请稍候…完成后这里显示验收结果与下载按钮。</div>';
	function resetResult(){ $('#apk-result-body').html(RESULT_PH); }

	// 母包路径模式：默认路径隐藏「服务器绝对路径 / 上传新母包」区块
	function applyBaseMode(){
		var abs=$('#apk-base-mode').val()==='abs';
		$('#apk-base-advanced').toggle(abs);
		if(!abs) $('#apk-base-abs').val(''); // 切回默认路径清空残留，避免覆盖下拉选中的母包
	}
	$('#apk-base-mode').on('change',applyBaseMode);

	function notify(ok,msg){
		if(window.NotificationApp && $.fn && window.jQuery){
			try{ window.jQuery.NotificationApp.send(ok?'成功':'失败',msg,'top-center','rgba(0,0,0,0.2)',ok?'success':'error'); }catch(e){}
		}
	}
	function alertBox(type,html){ $('#apkgen-alert').html('<div class="apkgen-alert '+type+'">'+html+'</div>'); }
	function esc(s){ return $('<div/>').text(s==null?'':String(s)).html(); }
	function fmtSize(n){ n=Number(n)||0; return (n/1048576).toFixed(2)+' MB'; }
	function fmtTime(ts){ var d=new Date((Number(ts)||0)*1000); return d.toLocaleString('zh-CN',{hour12:false}); }

	// 生成端功能按钮：切换后母包下拉、上传标记、构建参数、按钮文案同步换端
	function flavorName(f){ return f==='tv'?'TV版':'手机版'; }
	function applyFlavor(){
		$('#apk-build').html('<i class="mdi mdi-package-down"></i> 生成'+flavorName(FLAVOR)+' APK');
		var bs=(META&&META.bases||[]).filter(function(b){return (b.flavor||'mobile')===FLAVOR;});
		$('#apk-flavor-tip').text('当前：'+flavorName(FLAVOR)+' · '+(bs.length?('母包 '+bs[0].name):'尚未上传该端母包'));
	}
	$('.apkgen-flavor').on('click',function(){
		$('.apkgen-flavor').removeClass('active'); $(this).addClass('active');
		FLAVOR=$(this).data('flavor');
		applyFlavor(); loadMeta(true);
	});

	// tabs
	$('.apkgen-tab').on('click',function(){
		$('.apkgen-tab').removeClass('active'); $(this).addClass('active');
		$('.apkgen-pane').removeClass('active'); $('#pane-'+$(this).data('pane')).addClass('active');
		if($(this).data('pane')==='records') loadRecords();
		if($(this).data('pane')==='docs') loadHealth();
	});

	function loadMeta(keep){
		$.getJSON(API+'meta',function(res){
			if(res.code!==200){ alertBox('err','读取应用列表失败：'+esc(res.msg)); return; }
			var m=res.msg||{}; META=m;
			if(!keep) $('#apk-endpoint').val(m.endpoint||'');
			var sel=$('#apk-app'); sel.find('option:gt(0)').remove();
			(m.apps||[]).forEach(function(a){
				$('<option/>').val(JSON.stringify(a)).text('#'+a.appid+' '+(a.name||'')).appendTo(sel);
			});
			if(!keep && (m.apps||[]).length===1){ sel.val(JSON.stringify(m.apps[0])).trigger('change'); }
			var mine=(m.bases||[]).filter(function(b){return (b.flavor||'mobile')===FLAVOR;});
			var bs=$('#apk-base'); bs.find('option:gt(0)').remove();
			mine.forEach(function(b){
				$('<option/>').val(b.name).text(b.name+'  ('+fmtSize(b.size)+')').appendTo(bs);
			});
			$('#apk-base-hint').text(mine.length? '当前'+flavorName(FLAVOR)+'共 '+mine.length+' 份母包，默认用最新一份。'
				: '当前'+flavorName(FLAVOR)+'尚未上传母包；可在「母包路径模式」选「服务器绝对路径」后上传或填写。');
			applyFlavor();
		}).fail(function(){ alertBox('err','无法连接接口（app_apkgen_meta）'); });
	}

	$('#apk-app').on('change',function(){
		var raw=$(this).val(); if(!raw) return;
		try{ var a=JSON.parse(raw);
			$('#apk-appid').val(a.appid||''); $('#apk-appkey').val(a.appkey||'');
			$('#apk-appname').val(a.name||'avbox');
		}catch(e){}
	});

	$('#apk-upload').on('click',function(){
		var f=document.getElementById('apk-file');
		if(!f.files||!f.files.length){ alertBox('err','请先选择 .apk 文件'); return; }
		var fd=new FormData(); fd.append('base_apk_file',f.files[0]); fd.append('flavor',FLAVOR);
		var btn=$(this); btn.prop('disabled',true).text('上传中…');
		$.ajax({url:API+'upload',type:'POST',data:fd,processData:false,contentType:false,dataType:'json',
			success:function(res){
				btn.prop('disabled',false).text('上传母包');
				if(res.code===200){ alertBox('ok','母包已保存：'+esc(res.msg.name)+' ('+fmtSize(res.msg.size)+')'); notify(true,'母包上传成功'); loadMeta(true); }
				else { alertBox('err',esc(res.msg)); notify(false,'上传失败'); }
			},
			error:function(){ btn.prop('disabled',false).text('上传母包'); alertBox('err','上传请求失败（检查文件大小限制）'); }
		});
	});

	// 删除选中母版：默认最新一份受保护（keep），避免误删当前在用母包
	$('#apk-base-delete').on('click',function(){
		var name=$('#apk-base').val();
		if(!name){ alertBox('err','请先在下拉框选中要删除的母版'); return; }
		var mine=(META&&META.bases||[]).filter(function(b){return (b.flavor||'mobile')===FLAVOR;});
		var latest=mine.length?mine[0].name:'';
		if(name===latest && !confirm('这是当前最新母版，删除后该端将没有可用母包。确定删除？')) return;
		if(name!==latest && !confirm('确定删除母版 '+name+' ？此操作不可恢复。')) return;
		var btn=$(this); btn.prop('disabled',true).text('删除中…');
		var post={name:name};
		// 只有删非最新版时才传 keep 保护最新；删最新版时上面已单独 confirm。
		if(name!==latest && latest) post['keep[]']=latest;
		$.ajax({url:API+'base_delete',type:'POST',dataType:'json',
			data:post,
			success:function(res){
				btn.prop('disabled',false).text('删除选中母版');
				if(res.code===200){ alertBox('ok','已删除母版：'+esc(res.msg.name)); notify(true,'母版已删除'); loadMeta(true); }
				else { alertBox('err',esc(res.msg)); notify(false,'删除失败'); }
			},
			error:function(){ btn.prop('disabled',false).text('删除选中母版'); alertBox('err','删除请求失败'); }
		});
	});

	function stage(n,text){
		$('#apk-steps li').each(function(){ var s=Number($(this).data('s'));
			$(this).removeClass('on done'); if(s<n)$(this).addClass('done'); if(s===n)$(this).addClass('on'); });
		$('#apk-bar').css('width',(n/5*100)+'%');
		if(text)$('#apk-stage').text(text);
	}
	function startTimer(){ t0=Date.now(); clearInterval(timer); timer=setInterval(function(){
		$('#apk-timer b').text(((Date.now()-t0)/1000).toFixed(1)); },100); }
	function stopTimer(){ clearInterval(timer); $('#apk-timer b').text(((Date.now()-t0)/1000).toFixed(1)); }

	function buildFail(msg){
		stopTimer(); stage(0,'生成失败'); resetResult();
		alertBox('err','<b>生成失败：</b>'+esc(msg)); notify(false,'生成失败');
	}
	function showResult(d,download){
		stage(6,'完成'); $('#apk-bar').css('width','100%');
		var okBadge='<span class="apkgen-badge g">通过</span>';
		var kv='<dl class="apkgen-kv">'
			+'<dt>生成端</dt><dd>'+esc(flavorName(FLAVOR))+'</dd>'
			+'<dt>构建 ID</dt><dd><code>'+esc(d.build_id)+'</code></dd>'
			+'<dt>签名证书摘要</dt><dd style="word-break:break-all"><code>'+esc(d.sig_digest)+'</code></dd>'
			+'<dt>加密分片</dt><dd>'+esc(d.shards)+' 片 / 6 个载体 <span class="apkgen-badge g">'+esc(d.carriers)+'</span></dd>'
			+'<dt>分片 dex 补丁</dt><dd>'+(d.dex_patched?okBadge:'<span class="apkgen-badge r">失败</span>')+'</dd>'
			+'<dt>明文泄漏扫描</dt><dd>'+(Number(d.pt_hits)===0?okBadge+'<span style="color:#8a94a6">（域名/appkey/密钥 0 命中）</span>':'<span class="apkgen-badge r">命中 '+esc(d.pt_hits)+' 处</span>')+'</dd>'
			+'<dt>v2 签名核验</dt><dd>'+(d.v2_verified?okBadge:'<span class="apkgen-badge r">失败</span>')+'</dd>'
			+'<dt>成品大小</dt><dd>'+fmtSize(d.out_size)+'</dd>'
			+'<dt>SHA-256</dt><dd style="word-break:break-all"><code>'+esc(d.out_sha256)+'</code></dd>'
			+'<dt>签名证书</dt><dd style="word-break:break-all">'+esc(d.cert_sha256)+'</dd></dl>';
		$('#apk-result-body').html(kv+'<a class="btn btn-success mt-3" href="'+esc(download)+'"><i class="mdi mdi-download"></i> 下载生成的 APK</a>'
			+'<div class="apkgen-foot">成品内不含明文域名，启动时从 6 个分片还原并握手；握手失败会停在「服务器连接失败」。同一后台重复出包可直接覆盖安装。</div>');
		notify(true,'APK 生成完成');
	}
	// 大包出包由独立 CLI 进程完成，这里只轮询 jobs/<job>.log 的最后一行 JSON
	function pollBuild(job,btn){
		var tries=0;
		var t=setInterval(function(){
			tries++;
			$.getJSON(API+'status&job='+encodeURIComponent(job),function(res){
				var s=(res.code===200&&res.msg)?res.msg:{state:'running'};
				if(s.state==='running'){
					stage(4,'后台出包中 · '+(tries*2)+'s');
					if(tries>240){ clearInterval(t); btn.prop('disabled',false); buildFail('异步出包超时（>8 分钟）'); }
					return;
				}
				clearInterval(t); stopTimer(); btn.prop('disabled',false);
				if(s.state!=='ok'){ buildFail(s.error||'异步出包失败'); return; }
				var r=s.result||{};
				alertBox('ok','<b>生成完成</b>，耗时 '+((Date.now()-t0)/1000).toFixed(1)+' 秒。构建密钥已写入握手白名单，该包可直接安装使用。');
				showResult({build_id:r.build_id,sig_digest:r.sig_digest,shards:r.shards,
					carriers:r.carriers,dex_patched:r.dex_patched,pt_hits:r.pt_hits,
					v2_verified:r.v2_verified,out_size:r.size,out_sha256:r.sha256,
					cert_sha256:r.cert_sha256},s.download);
			});
		},2000);
	}
	$('#apk-build').on('click',function(){
		var btn=$(this); var data={
			endpoint:$.trim($('#apk-endpoint').val()), appid:$.trim($('#apk-appid').val()),
			appkey:$.trim($('#apk-appkey').val()), app_name:$.trim($('#apk-appname').val()),
			flavor:FLAVOR,
			base_path:$('#apk-base').val(), base_abs:$.trim($('#apk-base-abs').val())
		};
		if(!data.endpoint||!data.appid||!data.appkey){ alertBox('err','后台地址 / APPID / APPKEY 必填'); return; }
		alertBox('info','正在生成，请勿关闭页面…'); $('#apk-result-body').html(RESULT_BUSY);
		btn.prop('disabled',true); startTimer(); stage(1,'校验参数与母包');
		var seq=[[2,'生成构建密钥与 66 分片'],[3,'注入 6 个载体并补丁 dex']];
		var i=0; var tick=setInterval(function(){ if(i<seq.length){ stage(seq[i][0],seq[i][1]); i++; } else clearInterval(tick); },450);
		$.ajax({url:API+'async',type:'POST',data:data,dataType:'json',timeout:60000,
			success:function(res){
				clearInterval(tick);
				if(res.code!==200){ btn.prop('disabled',false); buildFail(res.msg); return; }
				stage(4,'后台出包中 · 0s');
				pollBuild(res.msg.job,btn);
			},
			error:function(xhr,st){
				clearInterval(tick); btn.prop('disabled',false);
				buildFail(st==='timeout'?'提交超时':st);
			}
		});
	});

	function loadRecords(){
		$.getJSON(API+'records',function(res){
			var rows=(res.code===200&&res.msg&&res.msg.records)?res.msg.records:[];
			if(!rows.length){ $('#apk-records').html('<tr><td colspan="10" style="text-align:center;color:#8a94a6">暂无记录</td></tr>'); return; }
			var h='';
			rows.forEach(function(r){
				var badge=r.status==='ok'?'<span class="apkgen-badge g">成功</span>':(r.status==='fail'?'<span class="apkgen-badge r">失败</span>':'<span class="apkgen-badge b">'+esc(r.status)+'</span>');
				h+='<tr><td>#'+esc(r.id)+'</td><td>'+esc(fmtTime(r.ts))+'</td>'
					+'<td><span class="apkgen-badge '+(r.flavor==='tv'?'b':'')+'">'+esc(r.flavor==='tv'?'TV版':'手机版')+'</span></td>'
					+'<td>'+esc(r.app_name)+'</td>'
					+'<td style="max-width:120px;word-break:break-all"><code>'+esc(r.build_id||'—')+'</code></td>'
					+'<td style="max-width:180px;word-break:break-all">'+esc(r.endpoint)+'</td>'
					+'<td style="max-width:150px;word-break:break-all">'+esc(r.base_name)+'</td>'
					+'<td>'+(r.out_size?fmtSize(r.out_size):'—')+'</td><td>'+badge+'</td>'
					+'<td>'+(r.status==='ok'?'<a class="btn btn-sm btn-outline-primary" href="'+esc(r.download)+'">下载</a>':'<span class="apkgen-hint">'+esc(r.error||'')+'</span>')+'</td></tr>';
			});
			$('#apk-records').html(h);
		});
	}
	$('#apk-refresh').on('click',loadRecords);

	function loadHealth(){
		$.getJSON(API+'health',function(res){
			if(res.code!==200) return; var m=res.msg||{}; var h='';
			var labels={php:'PHP 版本',openssl:'openssl 扩展',hash_sha256:'SHA-256',zip_deflate:'zlib DEFLATE',
				pack_P_uint64:'64 位整数',pack_J_bigend:'大端 uint64（CTR 密钥流）',
				sec_template:'分片 dex 模板',sec_meta:'分片段表',inc_writable:'include 可写（注册构建）',
				data_writable:'data 可写',out_writable:'out 可写',base_writable:'base 可写',
				upload_max:'upload_max_filesize',post_max:'post_max_size',memory_limit:'memory_limit',
				base_count:'母包总数',tv_base_count:'TV 版母包数',mobile_base_count:'手机版母包数',
				cli_exec:'CLI PHP（异步出包）',exec_probe:'exec 能力',max_execution_time:'max_execution_time'};
			Object.keys(labels).forEach(function(k){
				var v=m[k], ok;
				if(typeof v==='boolean') ok=v; else if(/_count$/.test(k)) ok=true; else ok=(v&&v!=='0');
				h+='<dt>'+labels[k]+'</dt><dd>'+(typeof v==='boolean'?(v?'<span class="apkgen-badge g">YES</span>':'<span class="apkgen-badge r">NO</span>'):esc(v))+'</dd>';
			});
			$('#apk-health').html(h);
		});
	}

	applyBaseMode();
	resetResult();
	applyFlavor();
	loadMeta();
})();
</script>
