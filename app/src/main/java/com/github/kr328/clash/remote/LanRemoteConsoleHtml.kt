package com.github.kr328.clash.remote

internal object LanRemoteConsoleHtml {
    const val HTML: String = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>Clash Meta TV 手机遥控面板</title>
<style>
:root {
  --bg: #f1f5f9;
  --card: #ffffff;
  --text: #0f172a;
  --muted: #64748b;
  --border: #e2e8f0;
  --primary: #0284c7;
  --primary-soft: #e0f2fe;
  --danger: #dc2626;
  --danger-soft: #fee2e2;
  --success: #16a34a;
  --success-bg: #dcfce7;
  --success-text: #166534;
  --warn: #d97706;
  --err-bg: #fee2e2;
  --err-text: #991b1b;
  --input-bg: #f8fafc;
}
@media (prefers-color-scheme: dark) {
  :root {
    --bg: #0b1120;
    --card: #151f32;
    --text: #f1f5f9;
    --muted: #94a3b8;
    --border: #25344d;
    --primary: #38bdf8;
    --primary-soft: rgba(56,189,248,.16);
    --danger: #f87171;
    --danger-soft: rgba(248,113,113,.16);
    --success: #4ade80;
    --success-bg: #064e3b;
    --success-text: #a7f3d0;
    --warn: #fbbf24;
    --err-bg: #7f1d1d;
    --err-text: #fecaca;
    --input-bg: #0f172a;
  }
}
* { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
body {
  margin: 0;
  padding: 14px 12px 48px;
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", "Microsoft YaHei", sans-serif;
  background: var(--bg);
  color: var(--text);
  line-height: 1.48;
}
.wrap { max-width: 620px; margin: 0 auto; }
.header {
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 16px;
  padding: 14px 16px;
  margin-bottom: 12px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.header h1 { margin: 0; font-size: 18px; font-weight: 700; }
.badge-line { margin-top: 4px; font-size: 12px; color: var(--muted); display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.dot { width: 8px; height: 8px; border-radius: 50%; background: #94a3b8; display: inline-block; }
.dot.on { background: #22c55e; box-shadow: 0 0 0 3px rgba(34,197,94,.22); }
.tabs {
  display: flex;
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 12px;
  padding: 4px;
  margin-bottom: 12px;
  gap: 3px;
  overflow-x: auto;
}
.tab {
  flex: 1;
  min-width: 66px;
  border: none;
  background: transparent;
  color: var(--muted);
  font-size: 13px;
  font-weight: 600;
  padding: 9px 6px;
  border-radius: 9px;
  cursor: pointer;
  white-space: nowrap;
}
.tab.active { background: var(--primary); color: #fff; }
@media (prefers-color-scheme: dark) { .tab.active { color: #082f49; } }
.card {
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 16px;
  padding: 16px;
  margin-bottom: 12px;
}
.card-title { font-size: 15px; font-weight: 700; margin: 0 0 10px; display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.hero {
  border-radius: 14px;
  padding: 16px;
  background: var(--input-bg);
  border: 1px solid var(--border);
  margin-bottom: 12px;
}
.hero.on { border-color: var(--primary); background: var(--primary-soft); }
.hero-top { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.hero-state { font-size: 20px; font-weight: 800; }
.hero-meta { font-size: 13px; color: var(--muted); margin-top: 6px; word-break: break-all; }
.row { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; }
.row > * { flex: 1; }
.seg { display: flex; gap: 6px; }
.seg button {
  flex: 1;
  padding: 9px 8px;
  border-radius: 10px;
  border: 1px solid var(--border);
  background: var(--input-bg);
  color: var(--text);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}
.seg button.active { background: var(--primary); color: #fff; border-color: var(--primary); }
@media (prefers-color-scheme: dark) { .seg button.active { color: #082f49; } }
.field { margin-bottom: 12px; }
.field label { display: block; font-size: 13px; font-weight: 600; margin-bottom: 5px; }
.field input[type="text"],
.field input[type="url"],
.field input[type="number"],
.field input[type="search"],
.field select,
.field textarea {
  width: 100%;
  padding: 10px 12px;
  border-radius: 10px;
  border: 1px solid var(--border);
  background: var(--input-bg);
  color: var(--text);
  font-size: 14px;
  outline: none;
}
.field textarea { min-height: 110px; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 13px; resize: vertical; }
.field input:focus, .field select:focus, .field textarea:focus { border-color: var(--primary); }
.hint { font-size: 12px; color: var(--muted); margin-top: 4px; }
.file-drop {
  border: 2px dashed var(--border);
  border-radius: 12px;
  padding: 18px 14px;
  text-align: center;
  background: var(--input-bg);
  cursor: pointer;
}
.file-drop strong { display: block; font-size: 15px; margin-bottom: 4px; color: var(--primary); }
.sub-mode { display: flex; gap: 6px; margin-bottom: 10px; flex-wrap: wrap; }
.chip {
  padding: 6px 11px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--input-bg);
  color: var(--muted);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}
.chip.active { border-color: var(--primary); background: var(--primary-soft); color: var(--primary); }
.check-row { display: flex; align-items: center; gap: 8px; margin: 10px 0; font-size: 14px; cursor: pointer; }
.check-row input { width: 18px; height: 18px; flex-shrink: 0; }
.btn {
  width: 100%;
  border: none;
  border-radius: 12px;
  padding: 12px 14px;
  font-size: 15px;
  font-weight: 700;
  background: var(--primary);
  color: #fff;
  cursor: pointer;
}
@media (prefers-color-scheme: dark) { .btn { color: #082f49; } }
.btn.danger { background: var(--danger); color: #fff; }
.btn.secondary { background: var(--input-bg); color: var(--text); border: 1px solid var(--border); }
.btn:disabled { opacity: 0.55; cursor: not-allowed; }
.mini-btn {
  padding: 6px 11px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--input-bg);
  color: var(--text);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}
.mini-btn.primary { background: var(--primary); color: #fff; border-color: var(--primary); }
@media (prefers-color-scheme: dark) { .mini-btn.primary { color: #082f49; } }
.alert {
  border-radius: 12px;
  padding: 11px 13px;
  margin-bottom: 12px;
  font-size: 13px;
  display: none;
  word-break: break-word;
}
.alert.ok { display: block; background: var(--success-bg); color: var(--success-text); }
.alert.err { display: block; background: var(--err-bg); color: var(--err-text); }
.toggle-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 0;
  border-bottom: 1px solid var(--border);
}
.toggle-item:last-child { border-bottom: none; padding-bottom: 0; }
.toggle-title { font-size: 14px; font-weight: 600; }
.toggle-desc { font-size: 12px; color: var(--muted); margin-top: 2px; }
.group-pills { display: flex; gap: 6px; overflow-x: auto; padding-bottom: 6px; margin-bottom: 10px; }
.proxy-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }
@media (max-width: 360px) { .proxy-grid { grid-template-columns: 1fr; } }
.proxy-card {
  border: 1px solid var(--border);
  background: var(--input-bg);
  border-radius: 11px;
  padding: 10px 11px;
  cursor: pointer;
  text-align: left;
  min-width: 0;
  transition: border-color .15s, background .15s;
}
.proxy-card.sel { border-color: var(--primary); background: var(--primary-soft); }
.proxy-name { font-size: 13px; font-weight: 700; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.proxy-foot { display: flex; justify-content: space-between; align-items: center; margin-top: 5px; font-size: 11px; color: var(--muted); gap: 6px; }
.delay-fast { color: var(--success); font-weight: 700; }
.delay-mid { color: var(--warn); font-weight: 700; }
.delay-bad { color: var(--danger); font-weight: 700; }
.app-list { max-height: 55vh; overflow-y: auto; border-top: 1px solid var(--border); margin-top: 8px; }
.app-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 2px;
  border-bottom: 1px solid var(--border);
  cursor: pointer;
}
.app-row input { width: 18px; height: 18px; flex-shrink: 0; }
.app-meta { min-width: 0; flex: 1; }
.app-name { font-size: 14px; font-weight: 600; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.app-pkg { font-size: 11px; color: var(--muted); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.tag { font-size: 10px; padding: 2px 6px; border-radius: 6px; border: 1px solid var(--border); color: var(--muted); white-space: nowrap; }
.tag.act { background: var(--primary); color: #fff; border-color: var(--primary); }
@media (prefers-color-scheme: dark) { .tag.act { color: #082f49; } }
.prof-item { display: flex; align-items: center; justify-content: space-between; padding: 11px 0; border-bottom: 1px solid var(--border); gap: 10px; }
.prof-item:last-child { border-bottom: none; padding-bottom: 0; }
.prof-meta { min-width: 0; flex: 1; }
.prof-name { font-weight: 600; font-size: 14px; display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.prof-src { font-size: 12px; color: var(--muted); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; margin-top: 2px; }
.hidden { display: none !important; }
</style>
</head>
<body>
<div class="wrap">
  <div class="header">
    <div>
      <h1 id="pageTitle">Clash Meta TV 手机遥控</h1>
      <div class="badge-line">
        <span class="dot" id="connDot"></span>
        <span id="deviceLabel">正在连接电视端…</span>
      </div>
    </div>
    <button type="button" class="mini-btn" onclick="refreshAll()">刷新</button>
  </div>

  <div id="statusBanner" class="alert"></div>

  <div id="tabsBar" class="tabs">
    <button type="button" class="tab" data-tab="control" id="tabControlBtn" onclick="switchTab('control')">遥控</button>
    <button type="button" class="tab" data-tab="proxies" id="tabProxiesBtn" onclick="switchTab('proxies')">节点测速</button>
    <button type="button" class="tab" data-tab="nodes" id="tabNodesBtn" onclick="switchTab('nodes')">单节点/链式</button>
    <button type="button" class="tab" data-tab="apps" id="tabAppsBtn" onclick="switchTab('apps')">分应用</button>
    <button type="button" class="tab" data-tab="url" id="tabUrlBtn" onclick="switchTab('url')">订阅</button>
    <button type="button" class="tab" data-tab="file" id="tabFileBtn" onclick="switchTab('file')">文件</button>
    <button type="button" class="tab" data-tab="list" id="tabListBtn" onclick="switchTab('list')">配置</button>
  </div>

  <!-- 1. 遥控闭环控制面板 -->
  <div id="panelControl" class="hidden">
    <div class="card">
      <div id="heroBox" class="hero">
        <div class="hero-top">
          <div>
            <div class="hero-state" id="runStateText">已停止</div>
            <div class="hero-meta" id="runMetaText">等待启动代理核心</div>
          </div>
          <span class="tag" id="runModeTag">VPN</span>
        </div>
        <div class="hero-meta" id="pureProxyHint"></div>
      </div>

      <div class="row" style="margin-bottom:10px">
        <button type="button" class="btn" id="btnToggleService" onclick="toggleService(false)">启动代理</button>
        <button type="button" class="btn secondary" id="btnPureProxyStart" onclick="toggleService(true)">纯代理监听启动</button>
      </div>

      <div class="field" style="margin-bottom:0">
        <label>出站代理模式</label>
        <div class="seg">
          <button type="button" id="modeRule" onclick="setTunnelMode('Rule')">规则 (Rule)</button>
          <button type="button" id="modeGlobal" onclick="setTunnelMode('Global')">全局 (Global)</button>
          <button type="button" id="modeDirect" onclick="setTunnelMode('Direct')">直连 (Direct)</button>
        </div>
      </div>
    </div>

    <div class="card">
      <div class="card-title">
        <span>MetaCubeXD 面板联动</span>
        <span class="tag" id="ecStatusTag">未开启</span>
      </div>
      <div class="hint" id="ecDesc" style="margin-bottom:10px">自动在电视端开启 External Controller (0.0.0.0:9090) 并配置 CORS，手机浏览器可一键直连 MetaCubeXD 管理全部规则与连接。</div>
      <div class="row">
        <button type="button" class="btn secondary" id="btnToggleEc" onclick="toggleExternalController()">开启外部控制 (9090)</button>
        <button type="button" class="btn hidden" id="btnOpenMcxd" onclick="openMetaCubeXD()">打开 MetaCubeXD</button>
      </div>
    </div>

    <div class="card">
      <div class="card-title"><span>电视端专项优化开关</span></div>
      <div class="toggle-item">
        <div>
          <div class="toggle-title">低内存预设 (1GB–2GB 电视防杀后台)</div>
          <div class="toggle-desc" id="lowMemDesc">自动覆写 geodata-loader: memconservative、find-process-mode: off 并调低 Go GOMEMLIMIT</div>
        </div>
        <input type="checkbox" id="chkLowMem" onchange="saveTvSettings()">
      </div>
      <div class="toggle-item">
        <div>
          <div class="toggle-title">开机自启 (RestartReceiver)</div>
          <div class="toggle-desc">电视通电重启后自动恢复运行代理服务</div>
        </div>
        <input type="checkbox" id="chkAutoRestart" onchange="saveTvSettings()">
      </div>
      <div class="toggle-item">
        <div>
          <div class="toggle-title">无 VPN 纯代理监听模式</div>
          <div class="toggle-desc">适用于精简了系统 VPN 授权弹窗的国产电视固件，仅暴露混合端口 7890 与 allow-lan</div>
        </div>
        <input type="checkbox" id="chkPureProxyMode" onchange="saveTvSettings()">
      </div>
    </div>

    <div class="card">
      <div class="card-title">
        <span>版本更新与 GitHub</span>
        <span class="tag" id="currentTagBadge">-</span>
      </div>
      <div class="hint" id="updateStatusHint" style="margin-bottom:10px">支持从 GitHub Releases 检查最新 TV 版并在电视端应用内下载安装。</div>
      <div class="row">
        <button type="button" class="btn secondary" id="btnCheckUpdate" onclick="checkUpdateFromPhone()">检查新版本</button>
        <button type="button" class="btn secondary" onclick="openGithubRepo()">GitHub 主页</button>
      </div>
      <div id="updateActionRow" class="row hidden" style="margin-top:8px">
        <button type="button" class="btn" onclick="triggerTvUpdate()">在电视端下载安装</button>
        <button type="button" class="btn secondary" id="btnDownloadApkPhone" onclick="openReleaseUrl()">查看发布页</button>
      </div>
    </div>
  </div>

  <!-- 2. 节点切换与测速面板 -->
  <div id="panelProxies" class="card hidden">
    <div class="card-title">
      <span>策略组与节点选择</span>
      <div style="display:flex;gap:6px">
        <button type="button" class="mini-btn primary" id="btnTestGroup" onclick="testCurrentGroup()">一键测速</button>
        <button type="button" class="mini-btn" onclick="loadProxies(true)">刷新</button>
      </div>
    </div>
    <div id="proxyStoppedHint" class="hint hidden" style="padding:12px 0;text-align:center">代理核心当前未运行，请先到【遥控】页启动代理后再切换节点。</div>
    <div id="proxyContentWrap">
      <div id="groupPills" class="group-pills"></div>
      <div class="field">
        <input type="search" id="proxySearchInput" placeholder="搜索节点名称（如 香港 / 日本 / 狮城 / IEPL）…" oninput="renderActiveGroup()">
      </div>
      <div id="proxyGroupMeta" class="hint" style="margin-bottom:8px"></div>
      <div id="proxyGrid" class="proxy-grid"></div>
    </div>
  </div>

  <!-- 2.5 单节点推送与前置/落地链式代理面板 -->
  <div id="panelNodes" class="hidden">
    <div class="card">
      <div class="card-title">
        <span>添加单个节点到电视</span>
        <button type="button" class="mini-btn" onclick="loadTopology()">刷新</button>
      </div>
      <div class="field">
        <label for="singleNodeInput">节点分享链接 / 快捷格式 / YAML 片段</label>
        <textarea id="singleNodeInput" rows="3" placeholder="支持 vless:// vmess:// ss:// trojan:// hy2:// tuic:// socks5:// wg:// 或 ip:端口:账号:密码"></textarea>
        <div class="hint">添加后自动注入电视当前订阅策略组（订阅更新不会覆盖）；若电视尚无订阅，将自动创建自建配置。</div>
      </div>
      <div class="field">
        <label for="singleNodeName">自定义节点名称（可选）</label>
        <input type="text" id="singleNodeName" placeholder="例如：美国原生家宽Socks5">
      </div>
      <button type="button" class="btn" id="btnAddSingleNode" onclick="submitSingleNode()">推送单节点到电视</button>
      <div id="customNodesListBox" style="margin-top:12px"></div>
    </div>

    <div class="card">
      <div class="card-title"><span>链式代理（前置中转 ➔ 落地出口）</span></div>
      <div class="hint" style="margin-bottom:10px">流量先经由「前置节点」中转过墙，再从「落地节点」作为最终 IP 访问目标（基于 Mihomo dialer-proxy）。</div>
      <div class="field">
        <label for="chainFrontSelect">① 前置节点（第一跳中转）</label>
        <select id="chainFrontSelect"></select>
      </div>
      <div class="field">
        <label for="chainLandingSelect">② 落地节点（第二跳最终出口 IP）</label>
        <select id="chainLandingSelect"></select>
      </div>
      <div class="field">
        <label for="chainNameInput">链式节点名称（可选，留空自动生成）</label>
        <input type="text" id="chainNameInput" placeholder="例如：⛓️ 香港IEPL ➔ 美国家宽">
      </div>
      <label class="check-row">
        <input type="checkbox" id="chainAutoSelect" checked>
        <span>创建后立即在电视主策略组切换使用该链式节点</span>
      </label>
      <button type="button" class="btn" id="btnCreateChain" onclick="submitChainProxy()">生成并启用链式代理</button>
      <div id="chainsListBox" style="margin-top:12px"></div>
    </div>
  </div>

  <!-- 3. 远程分应用代理勾选 -->
  <div id="panelApps" class="card hidden">
    <div class="card-title">
      <span>电视已装应用（分应用代理）</span>
      <button type="button" class="mini-btn primary" id="btnSaveApps" onclick="saveApps()">保存并应用</button>
    </div>
    <div class="field">
      <label for="acModeSelect">分应用代理模式</label>
      <select id="acModeSelect">
        <option value="AcceptAll">允许所有应用（默认全局走代理）</option>
        <option value="AcceptSelected">仅允许已选应用走代理（白名单）</option>
        <option value="DenySelected">不允许已选应用走代理（黑名单绕过）</option>
      </select>
    </div>
    <div class="field">
      <input type="search" id="appSearchInput" placeholder="输入应用名或包名搜索（如 YouTube / Netflix / Kodi）…" oninput="renderApps()">
    </div>
    <div class="sub-mode">
      <button type="button" class="chip active" data-appfilter="tv_user" onclick="setAppFilter('tv_user')">常用/TV应用</button>
      <button type="button" class="chip" data-appfilter="all" onclick="setAppFilter('all')">全部应用(含系统)</button>
      <button type="button" class="chip" data-appfilter="system" onclick="setAppFilter('system')">仅系统组件</button>
      <button type="button" class="chip" data-appfilter="selected" onclick="setAppFilter('selected')">已勾选</button>
    </div>
    <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;margin-bottom:6px">
      <span class="hint" id="appCountHint">正在读取电视应用列表…</span>
      <div style="display:flex;gap:6px">
        <button type="button" class="mini-btn" onclick="selectVisibleApps(true)">全选当前</button>
        <button type="button" class="mini-btn" onclick="selectVisibleApps(false)">取消当前</button>
      </div>
    </div>
    <div id="appListBox" class="app-list"></div>
  </div>

  <!-- 4. 订阅地址面板 -->
  <div id="panelUrl" class="card hidden">
    <div class="field" id="urlReplaceWrap">
      <label for="urlReplaceSelect">导入方式</label>
      <select id="urlReplaceSelect" onchange="onUrlReplaceChange()">
        <option value="">➕ 新建订阅配置</option>
      </select>
    </div>

    <div class="field">
      <label for="urlInput">订阅地址（支持 http/https 或 clash:// 一键导入链接）</label>
      <textarea id="urlInput" rows="3" placeholder="长按此处粘贴 https://... 订阅链接" oninput="onUrlInputChanged()"></textarea>
      <div class="hint">支持直接粘贴机场订阅 URL 或 clash://install-config?url=... 链接，自动提取地址与名称。</div>
    </div>

    <div class="field">
      <label for="urlName">配置名称（可选，留空自动识别）</label>
      <input type="text" id="urlName" placeholder="例如：主力机场订阅">
    </div>

    <div class="field">
      <label for="urlIntervalPreset">自动更新间隔（分钟，0 为不自动更新）</label>
      <select id="urlIntervalPreset" onchange="applyIntervalPreset()">
        <option value="1440">每 24 小时（1440 分钟）</option>
        <option value="720">每 12 小时（720 分钟）</option>
        <option value="360">每 6 小时（360 分钟）</option>
        <option value="60">每 1 小时（60 分钟）</option>
        <option value="0">关闭自动更新</option>
        <option value="custom">自定义分钟数…</option>
      </select>
      <input type="number" id="urlIntervalCustom" class="hidden" style="margin-top:8px" min="15" placeholder="至少 15 分钟">
    </div>

    <div class="field">
      <label for="urlAgeKey">Age 解密密钥（可选，无加密请留空）</label>
      <input type="text" id="urlAgeKey" placeholder="AGE-SECRET-KEY-1...">
    </div>

    <label class="check-row" id="urlAutoActivateRow">
      <input type="checkbox" id="urlAutoActivate" checked>
      <span>导入验证成功后立即在电视端设为激活配置</span>
    </label>

    <label class="check-row hidden" id="urlAutoCommitRow">
      <input type="checkbox" id="urlAutoCommit" checked>
      <span>填入后立即在电视端保存并拉取验证</span>
    </label>

    <button type="button" class="btn" id="btnSubmitUrl" onclick="submitUrl()">推送订阅到电视</button>
  </div>

  <!-- 5. 配置文件面板 -->
  <div id="panelFile" class="card hidden">
    <div class="sub-mode">
      <button type="button" class="chip active" id="chipUpload" onclick="setFileSubMode('upload')">选择本地文件</button>
      <button type="button" class="chip" id="chipPaste" onclick="setFileSubMode('paste')">粘贴 YAML 文本</button>
    </div>

    <div class="field" id="fileReplaceWrap">
      <label for="fileReplaceSelect">导入目标</label>
      <select id="fileReplaceSelect" onchange="onFileReplaceChange()">
        <option value="">➕ 新建本地文件配置</option>
      </select>
    </div>

    <div id="uploadBoxWrap" class="field">
      <input type="file" id="fileInput" class="hidden" accept=".yaml,.yml,.txt,.conf,.json,*/*" onchange="onFileChosen()">
      <div class="file-drop" onclick="document.getElementById('fileInput').click()">
        <strong id="chosenFileTitle">点击选择手机上的 YAML 配置文件</strong>
        <span class="hint" id="chosenFileMeta">支持 .yaml / .yml / 规则提供者文件（最大 32MB）</span>
      </div>
    </div>

    <div id="pasteBoxWrap" class="field hidden">
      <label for="yamlTextarea">直接粘贴 Clash Meta YAML 配置全文</label>
      <textarea id="yamlTextarea" rows="8" placeholder="mixed-port: 7890&#10;proxies:&#10;  - ..."></textarea>
    </div>

    <div class="field" id="fileNameWrap">
      <label for="fileProfileName">配置显示名称（可选）</label>
      <input type="text" id="fileProfileName" placeholder="留空默认使用文件名">
    </div>

    <div class="field hidden" id="docFileNameWrap">
      <label for="docTargetName">保存文件名</label>
      <input type="text" id="docTargetName" placeholder="config.yaml">
    </div>

    <label class="check-row" id="fileAutoActivateRow">
      <input type="checkbox" id="fileAutoActivate" checked>
      <span>上传验证成功后立即在电视端设为激活配置</span>
    </label>

    <label class="check-row hidden" id="fileAutoCommitRow">
      <input type="checkbox" id="fileAutoCommit" checked>
      <span>上传后立即在电视端保存并验证</span>
    </label>

    <button type="button" class="btn" id="btnSubmitFile" onclick="submitFile()">上传配置文件到电视</button>
  </div>

  <!-- 6. 已有配置列表面板 -->
  <div id="panelList" class="card hidden">
    <div id="profilesContainer">正在加载电视端已有配置…</div>
  </div>
</div>

<script>
const __SESSION_TOKEN = new URLSearchParams(location.search).get('token') || '';
const __ORIG_FETCH = window.fetch.bind(window);
window.fetch = function(input, init) {
  const opts = Object.assign({}, init);
  const hdrs = new Headers(opts.headers || {});
  if (__SESSION_TOKEN) hdrs.set('X-Session-Token', __SESSION_TOKEN);
  opts.headers = hdrs;
  return __ORIG_FETCH(input, opts);
};
let serverMode = 'console';
let currentTab = '';
let fileSubMode = 'upload';
let cachedInfo = {};
let cachedProfiles = [];
let cachedGroups = [];
let activeGroupName = '';
let cachedApps = [];
let selectedAppSet = new Set();
let appFilter = 'tv_user';
let appsLoaded = false;

function showBanner(msg, isOk) {
  const el = document.getElementById('statusBanner');
  el.className = 'alert ' + (isOk ? 'ok' : 'err');
  el.textContent = msg;
  window.scrollTo({ top: 0, behavior: 'smooth' });
}

function clearBanner() {
  const el = document.getElementById('statusBanner');
  el.className = 'alert';
  el.textContent = '';
}

function switchTab(tab) {
  currentTab = tab;
  clearBanner();
  document.querySelectorAll('.tab').forEach(b => {
    b.classList.toggle('active', b.dataset.tab === tab);
  });
  const panels = {
    control: 'panelControl',
    proxies: 'panelProxies',
    nodes: 'panelNodes',
    apps: 'panelApps',
    url: 'panelUrl',
    file: 'panelFile',
    list: 'panelList'
  };
  Object.keys(panels).forEach(k => {
    document.getElementById(panels[k]).classList.toggle('hidden', k !== tab);
  });
  if (tab === 'proxies') loadProxies(false);
  if (tab === 'nodes') loadTopology();
  if (tab === 'apps' && !appsLoaded) loadApps();
}

function setFileSubMode(m) {
  fileSubMode = m;
  document.getElementById('chipUpload').classList.toggle('active', m === 'upload');
  document.getElementById('chipPaste').classList.toggle('active', m === 'paste');
  document.getElementById('uploadBoxWrap').classList.toggle('hidden', m !== 'upload');
  document.getElementById('pasteBoxWrap').classList.toggle('hidden', m !== 'paste');
}

function applyIntervalPreset() {
  const sel = document.getElementById('urlIntervalPreset').value;
  document.getElementById('urlIntervalCustom').classList.toggle('hidden', sel !== 'custom');
}

function getIntervalMinutes() {
  const sel = document.getElementById('urlIntervalPreset').value;
  if (sel === 'custom') {
    const v = parseInt(document.getElementById('urlIntervalCustom').value || '0', 10);
    return isNaN(v) ? 0 : v;
  }
  return parseInt(sel, 10) || 0;
}

function setIntervalUI(mins) {
  const presets = ['0', '60', '360', '720', '1440'];
  const s = String(mins || 0);
  if (presets.includes(s)) {
    document.getElementById('urlIntervalPreset').value = s;
    document.getElementById('urlIntervalCustom').classList.add('hidden');
  } else {
    document.getElementById('urlIntervalPreset').value = 'custom';
    document.getElementById('urlIntervalCustom').value = s;
    document.getElementById('urlIntervalCustom').classList.remove('hidden');
  }
}

function onUrlInputChanged() {
  const raw = document.getElementById('urlInput').value.trim();
  if (/^clash(meta)?:\/\//i.test(raw)) {
    try {
      const qIndex = raw.indexOf('?');
      if (qIndex > 0) {
        const params = new URLSearchParams(raw.substring(qIndex + 1));
        const innerUrl = params.get('url');
        const innerName = params.get('name');
        if (innerUrl) document.getElementById('urlInput').value = innerUrl;
        if (innerName && !document.getElementById('urlName').value.trim()) {
          document.getElementById('urlName').value = innerName;
        }
      }
    } catch (_) {}
  }
}

function onUrlReplaceChange() {
  const uuid = document.getElementById('urlReplaceSelect').value;
  const found = cachedProfiles.find(p => p.uuid === uuid);
  if (found) {
    document.getElementById('urlName').value = found.name || '';
    document.getElementById('urlInput').value = found.source || '';
    setIntervalUI(found.intervalMinutes || 0);
    const ageInput = document.getElementById('urlAgeKey');
    ageInput.value = found.ageSecretKey || '';
    if (found.hasAgeSecretKey) ageInput.placeholder = '已保存 AGE 私钥（留空保持原密钥不变）';
  }
}

function onFileReplaceChange() {
  const uuid = document.getElementById('fileReplaceSelect').value;
  const found = cachedProfiles.find(p => p.uuid === uuid);
  if (found && !document.getElementById('fileProfileName').value.trim()) {
    document.getElementById('fileProfileName').value = found.name || '';
  }
}

function onFileChosen() {
  const input = document.getElementById('fileInput');
  const file = input.files && input.files[0];
  if (!file) return;
  document.getElementById('chosenFileTitle').textContent = '已选择：' + file.name;
  document.getElementById('chosenFileMeta').textContent = (file.size / 1024).toFixed(1) + ' KB · 点击可重新选择';
  if (!document.getElementById('fileProfileName').value.trim()) {
    document.getElementById('fileProfileName').value = file.name.replace(/\.[^.]+$/, '');
  }
  if (!document.getElementById('docTargetName').value.trim()) {
    document.getElementById('docTargetName').value = file.name;
  }
}

function blobToBase64(blob) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      const res = String(reader.result || '');
      const comma = res.indexOf(',');
      resolve(comma >= 0 ? res.substring(comma + 1) : res);
    };
    reader.onerror = () => reject(new Error('读取文件失败'));
    reader.readAsDataURL(blob);
  });
}

function renderControlPanel(info) {
  const running = !!info.running;
  const vpnEnabled = info.vpnEnabled !== false;
  const port = info.pureProxyPort || 7890;
  const ip = info.lanIp || window.location.hostname;

  document.getElementById('connDot').className = 'dot' + (running ? ' on' : '');
  document.getElementById('heroBox').className = 'hero' + (running ? ' on' : '');
  document.getElementById('runStateText').textContent = running ? '运行中' : '已停止';
  document.getElementById('runModeTag').textContent = vpnEnabled ? 'VPN TUN 模式' : ('纯代理 :' + port);

  const metaParts = [];
  if (info.activeProfileName) metaParts.push('配置：' + info.activeProfileName);
  if (running && info.trafficTotal) metaParts.push('已转发：' + info.trafficTotal);
  if (info.totalRamMb > 0) metaParts.push('设备内存：' + info.totalRamMb + ' MB');
  document.getElementById('runMetaText').textContent = metaParts.join(' · ') || '尚未选择激活配置';

  const pureHint = document.getElementById('pureProxyHint');
  if (!vpnEnabled) {
    pureHint.textContent = '混合代理地址：http://' + ip + ':' + port + ' / socks5://' + ip + ':' + port + '（本机 127.0.0.1:' + port + '）';
  } else {
    pureHint.textContent = '';
  }

  const toggleBtn = document.getElementById('btnToggleService');
  toggleBtn.textContent = running ? '停止代理' : '启动代理';
  toggleBtn.className = running ? 'btn danger' : 'btn';

  document.getElementById('btnPureProxyStart').classList.toggle('hidden', running && !vpnEnabled);

  const tm = (info.tunnelMode || 'Rule');
  ['Rule', 'Global', 'Direct'].forEach(m => {
    const b = document.getElementById('mode' + m);
    if (b) b.classList.toggle('active', tm.toLowerCase() === m.toLowerCase());
  });

  const ec = (info.externalController || '').trim();
  const ecTag = document.getElementById('ecStatusTag');
  const btnEc = document.getElementById('btnToggleEc');
  const btnMcxd = document.getElementById('btnOpenMcxd');
  if (ec) {
    ecTag.textContent = ec;
    ecTag.className = 'tag act';
    btnEc.textContent = '关闭外部控制';
    btnMcxd.classList.remove('hidden');
  } else {
    ecTag.textContent = '未开启';
    ecTag.className = 'tag';
    btnEc.textContent = '开启外部控制 (9090)';
    btnMcxd.classList.add('hidden');
  }

  document.getElementById('chkLowMem').checked = !!info.lowMemoryMode;
  document.getElementById('chkAutoRestart').checked = !!info.autoRestart;
  document.getElementById('chkPureProxyMode').checked = !vpnEnabled;
  if (info.currentTag) {
    document.getElementById('currentTagBadge').textContent = info.currentTag;
  }
}

let lastReleaseHtmlUrl = '';

function openGithubRepo() {
  const url = cachedInfo.githubUrl || 'https://github.com/clusflah/ClashMetaForAndroid';
  window.open(url, '_blank');
}

function openReleaseUrl() {
  const url = lastReleaseHtmlUrl || ((cachedInfo.githubUrl || 'https://github.com/clusflah/ClashMetaForAndroid') + '/releases');
  window.open(url, '_blank');
}

async function checkUpdateFromPhone() {
  clearBanner();
  const btn = document.getElementById('btnCheckUpdate');
  btn.disabled = true;
  btn.textContent = '检查中…';
  try {
    const resp = await fetch('/api/check-update', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner('检查更新失败：' + (data.error || '请确认电视网络或先开启代理'), false);
      return;
    }
    lastReleaseHtmlUrl = data.htmlUrl || '';
    const hint = document.getElementById('updateStatusHint');
    if (data.hasUpdate) {
      hint.textContent = '发现新版本 ' + data.latestTag + '（当前 ' + data.currentTag + '）' + (data.assetName ? ' · ' + data.assetName : '');
      document.getElementById('updateActionRow').classList.remove('hidden');
      showBanner('✅ 发现新版本：' + data.latestTag, true);
    } else {
      hint.textContent = '当前已是最新版本（当前 ' + data.currentTag + '，GitHub 最新 ' + data.latestTag + '）';
      document.getElementById('updateActionRow').classList.remove('hidden');
      showBanner('✅ 当前已是最新版本：' + data.currentTag, true);
    }
  } catch (e) {
    showBanner('请求失败：' + e.message, false);
  } finally {
    btn.disabled = false;
    btn.textContent = '检查新版本';
  }
}

async function triggerTvUpdate() {
  clearBanner();
  try {
    const resp = await fetch('/api/trigger-tv-update', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' });
    const data = await resp.json();
    if (resp.ok && data.ok) {
      showBanner('✅ ' + (data.message || '已在电视端发起更新'), true);
    } else {
      showBanner(data.error || '触发失败', false);
    }
  } catch (e) {
    showBanner('请求失败：' + e.message, false);
  }
}

async function toggleService(forcePureProxy) {
  clearBanner();
  const btn = document.getElementById('btnToggleService');
  btn.disabled = true;
  try {
    const action = forcePureProxy ? 'start' : (cachedInfo.running ? 'stop' : 'start');
    const resp = await fetch('/api/service/toggle', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ action, pureProxy: !!forcePureProxy })
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner(data.error || '操作失败', false);
    } else {
      showBanner('✅ ' + (data.message || '状态已更新'), true);
    }
    setTimeout(() => loadInfo(false), 600);
    setTimeout(() => loadInfo(false), 1800);
  } catch (e) {
    showBanner('请求失败：' + e.message, false);
  } finally {
    btn.disabled = false;
  }
}

async function setTunnelMode(mode) {
  clearBanner();
  try {
    const resp = await fetch('/api/mode', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ mode })
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner(data.error || '切换模式失败', false);
    } else {
      showBanner('✅ 已切换为 ' + mode + ' 模式', true);
      await loadInfo(false);
    }
  } catch (e) {
    showBanner('请求失败：' + e.message, false);
  }
}

async function toggleExternalController() {
  clearBanner();
  const currentlyOn = !!(cachedInfo.externalController || '').trim();
  try {
    const resp = await fetch('/api/external-controller', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ enable: !currentlyOn, port: 9090, secret: cachedInfo.externalSecret || '' })
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner(data.error || '设置失败', false);
    } else {
      showBanner('✅ ' + (data.message || '外部控制已更新'), true);
      await loadInfo(false);
    }
  } catch (e) {
    showBanner('请求失败：' + e.message, false);
  }
}

function openMetaCubeXD() {
  const ec = (cachedInfo.externalController || '').trim();
  const host = cachedInfo.lanIp || window.location.hostname;
  let port = '9090';
  const colon = ec.lastIndexOf(':');
  if (colon >= 0 && colon + 1 < ec.length) {
    port = ec.substring(colon + 1);
  }
  const secret = encodeURIComponent(cachedInfo.externalSecret || '');
  const url = 'https://metacubex.github.io/metacubexd/#/setup?hostname=' + encodeURIComponent(host) + '&port=' + encodeURIComponent(port) + (secret ? '&secret=' + secret : '');
  window.open(url, '_blank');
}

async function saveTvSettings() {
  clearBanner();
  try {
    const payload = {
      lowMemoryMode: document.getElementById('chkLowMem').checked,
      autoRestart: document.getElementById('chkAutoRestart').checked,
      enableVpn: !document.getElementById('chkPureProxyMode').checked
    };
    const resp = await fetch('/api/tv-settings', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner(data.error || '保存设置失败', false);
    } else {
      showBanner('✅ ' + (data.message || '电视设置已保存'), true);
      await loadInfo(false);
    }
  } catch (e) {
    showBanner('请求失败：' + e.message, false);
  }
}

async function loadProxies(showFeedback) {
  try {
    const resp = await fetch('/api/proxies');
    const data = await resp.json();
    if (!data.ok) {
      if (showFeedback) showBanner(data.error || '加载节点失败', false);
      return;
    }
    const stoppedHint = document.getElementById('proxyStoppedHint');
    const wrap = document.getElementById('proxyContentWrap');
    if (!data.running) {
      stoppedHint.classList.remove('hidden');
      wrap.classList.add('hidden');
      return;
    }
    stoppedHint.classList.add('hidden');
    wrap.classList.remove('hidden');
    cachedGroups = data.groups || [];
    if (!cachedGroups.some(g => g.name === activeGroupName)) {
      activeGroupName = cachedGroups.length > 0 ? cachedGroups[0].name : '';
    }
    renderGroupPills();
    renderActiveGroup();
    if (showFeedback) showBanner('✅ 节点列表已刷新', true);
  } catch (e) {
    if (showFeedback) showBanner('加载节点失败：' + e.message, false);
  }
}

function renderGroupPills() {
  const box = document.getElementById('groupPills');
  box.innerHTML = '';
  cachedGroups.forEach(g => {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'chip' + (g.name === activeGroupName ? ' active' : '');
    btn.textContent = g.name + (g.now ? ' (' + g.now + ')' : '');
    btn.onclick = () => {
      activeGroupName = g.name;
      renderGroupPills();
      renderActiveGroup();
    };
    box.appendChild(btn);
  });
}

function renderActiveGroup() {
  const grid = document.getElementById('proxyGrid');
  const meta = document.getElementById('proxyGroupMeta');
  const g = cachedGroups.find(x => x.name === activeGroupName);
  if (!g) {
    meta.textContent = '当前无可显示策略组（若为直连模式请先切换为规则/全局模式）';
    grid.innerHTML = '';
    return;
  }
  const kw = (document.getElementById('proxySearchInput').value || '').trim().toLowerCase();
  const list = (g.proxies || []).filter(p => !kw || (p.title || p.name).toLowerCase().includes(kw) || (p.subtitle || '').toLowerCase().includes(kw));
  meta.textContent = '策略组类型：' + g.type + ' · 当前节点：' + (g.now || '-') + ' · 共 ' + list.length + ' 项' + (g.selectable ? '（点击切换）' : '（自动选择组）');
  grid.innerHTML = '';
  list.forEach(p => {
    const card = document.createElement('button');
    card.type = 'button';
    card.className = 'proxy-card' + (p.name === g.now ? ' sel' : '');
    const title = document.createElement('div');
    title.className = 'proxy-name';
    title.textContent = p.title || p.name;
    const foot = document.createElement('div');
    foot.className = 'proxy-foot';
    const sub = document.createElement('span');
    sub.textContent = p.subtitle || p.type || '';
    const d = document.createElement('span');
    if (p.delay > 0 && p.delay < 65535) {
      d.textContent = p.delay + ' ms';
      d.className = p.delay < 180 ? 'delay-fast' : (p.delay < 450 ? 'delay-mid' : 'delay-bad');
    } else if (p.delay >= 65535) {
      d.textContent = '超时';
      d.className = 'delay-bad';
    } else {
      d.textContent = '-';
    }
    foot.appendChild(sub);
    foot.appendChild(d);
    card.appendChild(title);
    card.appendChild(foot);
    if (g.selectable) {
      card.onclick = () => selectProxy(g.name, p.name);
    } else {
      card.disabled = true;
      card.style.opacity = '0.88';
    }
    grid.appendChild(card);
  });
}

async function selectProxy(group, name) {
  clearBanner();
  try {
    const resp = await fetch('/api/proxies/select', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ group, name })
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner(data.error || '切换节点失败', false);
    } else {
      const g = cachedGroups.find(x => x.name === group);
      if (g) g.now = name;
      renderGroupPills();
      renderActiveGroup();
      showBanner('✅ 已切换 [' + group + '] → ' + name, true);
    }
  } catch (e) {
    showBanner('切换失败：' + e.message, false);
  }
}

async function testCurrentGroup() {
  if (!activeGroupName) return;
  clearBanner();
  const btn = document.getElementById('btnTestGroup');
  btn.disabled = true;
  btn.textContent = '测速中…';
  try {
    const resp = await fetch('/api/proxies/test', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ group: activeGroupName })
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner(data.error || '测速失败', false);
    } else {
      await loadProxies(false);
      showBanner('✅ [' + activeGroupName + '] 延迟测速完成', true);
    }
  } catch (e) {
    showBanner('测速请求失败：' + e.message, false);
  } finally {
    btn.disabled = false;
    btn.textContent = '一键测速';
  }
}

async function loadApps() {
  const box = document.getElementById('appListBox');
  document.getElementById('appCountHint').textContent = '正在读取电视已装应用…';
  try {
    const resp = await fetch('/api/apps');
    const data = await resp.json();
    if (!data.ok) {
      document.getElementById('appCountHint').textContent = data.error || '读取失败';
      return;
    }
    appsLoaded = true;
    cachedApps = data.apps || [];
    selectedAppSet = new Set(cachedApps.filter(a => a.selected).map(a => a.packageName));
    document.getElementById('acModeSelect').value = data.mode || 'AcceptAll';
    renderApps();
  } catch (e) {
    document.getElementById('appCountHint').textContent = '读取失败：' + e.message;
  }
}

function setAppFilter(f) {
  appFilter = f;
  document.querySelectorAll('[data-appfilter]').forEach(el => {
    el.classList.toggle('active', el.dataset.appfilter === f);
  });
  renderApps();
}

function getFilteredApps() {
  const kw = (document.getElementById('appSearchInput').value || '').trim().toLowerCase();
  return cachedApps.filter(a => {
    if (appFilter === 'tv_user' && a.isSystem && !a.isTvApp) return false;
    if (appFilter === 'system' && !a.isSystem) return false;
    if (appFilter === 'selected' && !selectedAppSet.has(a.packageName)) return false;
    if (kw) {
      return (a.label || '').toLowerCase().includes(kw) || a.packageName.toLowerCase().includes(kw);
    }
    return true;
  });
}

function renderApps() {
  const box = document.getElementById('appListBox');
  const list = getFilteredApps();
  document.getElementById('appCountHint').textContent = '显示 ' + list.length + ' / 共 ' + cachedApps.length + ' 个应用 · 已勾选 ' + selectedAppSet.size + ' 个';
  box.innerHTML = '';
  const frag = document.createDocumentFragment();
  list.slice(0, 400).forEach(a => {
    const row = document.createElement('label');
    row.className = 'app-row';
    const cb = document.createElement('input');
    cb.type = 'checkbox';
    cb.checked = selectedAppSet.has(a.packageName);
    cb.onchange = () => {
      if (cb.checked) selectedAppSet.add(a.packageName);
      else selectedAppSet.delete(a.packageName);
      document.getElementById('appCountHint').textContent = '显示 ' + list.length + ' / 共 ' + cachedApps.length + ' 个应用 · 已勾选 ' + selectedAppSet.size + ' 个';
    };
    const meta = document.createElement('div');
    meta.className = 'app-meta';
    const nm = document.createElement('div');
    nm.className = 'app-name';
    nm.textContent = a.label || a.packageName;
    const pk = document.createElement('div');
    pk.className = 'app-pkg';
    pk.textContent = a.packageName;
    meta.appendChild(nm);
    meta.appendChild(pk);
    row.appendChild(cb);
    row.appendChild(meta);
    if (a.isTvApp) {
      const t = document.createElement('span');
      t.className = 'tag act';
      t.textContent = 'TV';
      row.appendChild(t);
    } else if (a.isSystem) {
      const t = document.createElement('span');
      t.className = 'tag';
      t.textContent = '系统';
      row.appendChild(t);
    }
    frag.appendChild(row);
  });
  box.appendChild(frag);
}

function selectVisibleApps(check) {
  getFilteredApps().forEach(a => {
    if (check) selectedAppSet.add(a.packageName);
    else selectedAppSet.delete(a.packageName);
  });
  renderApps();
}

async function saveApps() {
  clearBanner();
  const btn = document.getElementById('btnSaveApps');
  btn.disabled = true;
  btn.textContent = '保存中…';
  try {
    const mode = document.getElementById('acModeSelect').value;
    const packages = Array.from(selectedAppSet);
    const resp = await fetch('/api/apps', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ mode, packages })
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner(data.error || '保存分应用代理失败', false);
    } else {
      showBanner('✅ ' + (data.message || '分应用代理设置已生效'), true);
    }
  } catch (e) {
    showBanner('保存失败：' + e.message, false);
  } finally {
    btn.disabled = false;
    btn.textContent = '保存并应用';
  }
}

async function submitUrl() {
  clearBanner();
  const url = document.getElementById('urlInput').value.trim();
  if (!url) {
    showBanner('请先粘贴或输入订阅地址', false);
    return;
  }
  const btn = document.getElementById('btnSubmitUrl');
  const origText = btn.textContent;
  btn.disabled = true;
  btn.textContent = '电视端正在拉取并验证配置，请稍候…';
  try {
    const payload = {
      name: document.getElementById('urlName').value.trim(),
      url: url,
      intervalMinutes: getIntervalMinutes(),
      ageSecretKey: document.getElementById('urlAgeKey').value.trim(),
      autoActivate: document.getElementById('urlAutoActivate').checked,
      autoCommit: document.getElementById('urlAutoCommit').checked,
      replaceUuid: document.getElementById('urlReplaceSelect').value
    };
    const resp = await fetch('/api/import-url', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner((data.error || '导入失败') + '（提示：若电视尚未翻墙导致拉取订阅超时，可先在手机下载订阅文件后切换到【文件】标签直接上传）', false);
    } else {
      showBanner('✅ ' + (data.message || '订阅已推送到电视！'), true);
      await loadInfo(false);
    }
  } catch (e) {
    showBanner('网络请求失败：' + e.message, false);
  } finally {
    btn.disabled = false;
    btn.textContent = origText;
  }
}

async function submitFile() {
  clearBanner();
  let blob = null;
  let fileName = 'config.yaml';

  if (fileSubMode === 'upload') {
    const input = document.getElementById('fileInput');
    const file = input.files && input.files[0];
    if (!file) {
      showBanner('请先点击选择要上传的配置文件', false);
      return;
    }
    blob = file;
    fileName = file.name || 'config.yaml';
  } else {
    const text = document.getElementById('yamlTextarea').value;
    if (!text.trim()) {
      showBanner('请先粘贴 YAML 配置内容', false);
      return;
    }
    blob = new Blob([text], { type: 'text/yaml;charset=utf-8' });
    fileName = 'config.yaml';
  }

  if (serverMode === 'document') {
    const customDoc = document.getElementById('docTargetName').value.trim();
    if (customDoc) fileName = customDoc;
  }

  const btn = document.getElementById('btnSubmitFile');
  const origText = btn.textContent;
  btn.disabled = true;
  btn.textContent = '正在上传并在电视端验证配置…';
  try {
    const base64 = await blobToBase64(blob);
    const payload = {
      name: document.getElementById('fileProfileName').value.trim(),
      fileName: fileName,
      contentBase64: base64,
      ageSecretKey: '',
      autoActivate: document.getElementById('fileAutoActivate').checked,
      autoCommit: document.getElementById('fileAutoCommit').checked,
      replaceUuid: document.getElementById('fileReplaceSelect').value
    };
    const resp = await fetch('/api/import-file', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner(data.error || '文件导入失败', false);
    } else {
      showBanner('✅ ' + (data.message || '配置文件已导入电视！'), true);
      await loadInfo(false);
    }
  } catch (e) {
    showBanner('上传失败：' + e.message, false);
  } finally {
    btn.disabled = false;
    btn.textContent = origText;
  }
}

async function activateProfile(uuid) {
  clearBanner();
  try {
    const resp = await fetch('/api/activate', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ uuid })
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner(data.error || '切换失败', false);
    } else {
      showBanner('✅ ' + (data.message || '已切换激活配置'), true);
      await loadInfo(false);
    }
  } catch (e) {
    showBanner('请求失败：' + e.message, false);
  }
}

function renderProfiles(list) {
  const box = document.getElementById('profilesContainer');
  if (!list || list.length === 0) {
    box.innerHTML = '<div class="hint" style="text-align:center;padding:16px 0">电视端暂无已保存的配置，请在【订阅】或【文件】标签页添加。</div>';
    return;
  }
  box.innerHTML = '';
  list.forEach(p => {
    const row = document.createElement('div');
    row.className = 'prof-item';
    const meta = document.createElement('div');
    meta.className = 'prof-meta';
    const nameLine = document.createElement('div');
    nameLine.className = 'prof-name';
    nameLine.textContent = p.name;

    const tTag = document.createElement('span');
    tTag.className = 'tag';
    tTag.textContent = p.type;
    nameLine.appendChild(tTag);

    if (p.active) {
      const aTag = document.createElement('span');
      aTag.className = 'tag act';
      aTag.textContent = '当前使用';
      nameLine.appendChild(aTag);
    }
    meta.appendChild(nameLine);

    if (p.source) {
      const src = document.createElement('div');
      src.className = 'prof-src';
      src.textContent = p.source;
      meta.appendChild(src);
    }
    row.appendChild(meta);

    if (!p.active) {
      const btn = document.createElement('button');
      btn.className = 'mini-btn';
      btn.textContent = '启用';
      btn.onclick = () => activateProfile(p.uuid);
      row.appendChild(btn);
    }
    box.appendChild(row);
  });
}

async function refreshAll() {
  await loadInfo(false);
  if (currentTab === 'proxies') await loadProxies(false);
  if (currentTab === 'nodes') await loadTopology();
  if (currentTab === 'apps') await loadApps();
}

async function loadTopology() {
  try {
    const resp = await fetch('/api/topology');
    const data = await resp.json();
    if (!data.ok) return;
    const selectable = data.selectable || [];
    const frontSel = document.getElementById('chainFrontSelect');
    const landSel = document.getElementById('chainLandingSelect');
    const prevFront = frontSel.value;
    const prevLand = landSel.value;
    frontSel.innerHTML = '';
    landSel.innerHTML = '';
    selectable.forEach(s => {
      const label = (s.isGroup ? '[组] ' : '') + (s.isCustom ? '[自建] ' : '') + s.name + ' (' + s.type + (s.delay > 0 && s.delay < 65535 ? ' · ' + s.delay + 'ms' : '') + ')';
      const optF = document.createElement('option');
      optF.value = s.name;
      optF.textContent = label;
      frontSel.appendChild(optF);
      if (!s.isGroup) {
        const optL = document.createElement('option');
        optL.value = s.name;
        optL.textContent = label;
        landSel.appendChild(optL);
      }
    });
    if (prevFront) frontSel.value = prevFront;
    if (prevLand) landSel.value = prevLand;

    const nodesBox = document.getElementById('customNodesListBox');
    const nodes = data.nodes || [];
    nodesBox.innerHTML = '';
    nodes.forEach(n => {
      const row = document.createElement('div');
      row.className = 'prof-item';
      const meta = document.createElement('div');
      meta.className = 'prof-meta';
      meta.innerHTML = '<div class="prof-name"></div><div class="prof-src"></div>';
      meta.children[0].textContent = n.name + ' [' + n.type + ']';
      meta.children[1].textContent = (n.server || '') + (n.port ? ':' + n.port : '');
      const delBtn = document.createElement('button');
      delBtn.className = 'mini-btn';
      delBtn.textContent = '删除';
      delBtn.onclick = () => deleteCustomNode(n.id);
      row.appendChild(meta);
      row.appendChild(delBtn);
      nodesBox.appendChild(row);
    });

    const chainsBox = document.getElementById('chainsListBox');
    const chains = data.chains || [];
    chainsBox.innerHTML = '';
    chains.forEach(c => {
      const row = document.createElement('div');
      row.className = 'prof-item';
      const meta = document.createElement('div');
      meta.className = 'prof-meta';
      meta.innerHTML = '<div class="prof-name"></div><div class="prof-src"></div>';
      meta.children[0].textContent = c.name;
      meta.children[1].textContent = c.frontNode + ' ➔ ' + c.landingNode;
      const delBtn = document.createElement('button');
      delBtn.className = 'mini-btn';
      delBtn.textContent = '删除';
      delBtn.onclick = () => deleteChainProxy(c.id);
      row.appendChild(meta);
      row.appendChild(delBtn);
      chainsBox.appendChild(row);
    });
  } catch (_) {}
}

async function submitSingleNode() {
  clearBanner();
  const rawInput = document.getElementById('singleNodeInput').value.trim();
  const customName = document.getElementById('singleNodeName').value.trim();
  if (!rawInput) {
    showBanner('请先输入或粘贴节点链接/配置', false);
    return;
  }
  const btn = document.getElementById('btnAddSingleNode');
  btn.disabled = true;
  try {
    const resp = await fetch('/api/custom-nodes/add', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ rawInput, customName })
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner(data.error || '添加节点失败', false);
    } else {
      document.getElementById('singleNodeInput').value = '';
      document.getElementById('singleNodeName').value = '';
      showBanner('✅ ' + (data.message || '节点已添加'), true);
      await loadTopology();
      await loadInfo(false);
    }
  } catch (e) {
    showBanner('请求失败：' + e.message, false);
  } finally {
    btn.disabled = false;
  }
}

async function deleteCustomNode(id) {
  await fetch('/api/custom-nodes/delete', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ id })
  });
  await loadTopology();
}

async function submitChainProxy() {
  clearBanner();
  const frontNode = document.getElementById('chainFrontSelect').value;
  const landingNode = document.getElementById('chainLandingSelect').value;
  const customName = document.getElementById('chainNameInput').value.trim();
  const autoSelect = document.getElementById('chainAutoSelect').checked;
  if (!frontNode || !landingNode) {
    showBanner('请先选择前置节点和落地节点', false);
    return;
  }
  if (frontNode === landingNode) {
    showBanner('前置节点与落地节点不能相同', false);
    return;
  }
  const btn = document.getElementById('btnCreateChain');
  btn.disabled = true;
  try {
    const resp = await fetch('/api/chains/create', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ frontNode, landingNode, customName, autoSelect })
    });
    const data = await resp.json();
    if (!resp.ok || !data.ok) {
      showBanner(data.error || '创建链式代理失败', false);
    } else {
      document.getElementById('chainNameInput').value = '';
      showBanner('✅ ' + (data.message || '链式代理已生效'), true);
      await loadTopology();
    }
  } catch (e) {
    showBanner('请求失败：' + e.message, false);
  } finally {
    btn.disabled = false;
  }
}

async function deleteChainProxy(id) {
  await fetch('/api/chains/delete', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ id })
  });
  await loadTopology();
}

async function loadInfo(isInitial) {
  try {
    const resp = await fetch('/api/info');
    const info = await resp.json();
    if (!info.ok) return;
    cachedInfo = info;
    serverMode = info.mode || 'console';
    document.getElementById('deviceLabel').textContent = '已连接：' + (info.device || 'Android TV');
    cachedProfiles = info.profiles || [];

    const urlSel = document.getElementById('urlReplaceSelect');
    urlSel.innerHTML = '<option value="">➕ 新建订阅配置</option>';
    cachedProfiles.filter(p => p.type === 'Url').forEach(p => {
      const opt = document.createElement('option');
      opt.value = p.uuid;
      opt.textContent = '🔄 覆盖更新：' + p.name;
      urlSel.appendChild(opt);
    });

    const fileSel = document.getElementById('fileReplaceSelect');
    fileSel.innerHTML = '<option value="">➕ 新建本地文件配置</option>';
    cachedProfiles.filter(p => p.type === 'File').forEach(p => {
      const opt = document.createElement('option');
      opt.value = p.uuid;
      opt.textContent = '🔄 覆盖更新：' + p.name;
      fileSel.appendChild(opt);
    });

    renderProfiles(cachedProfiles);
    renderControlPanel(info);

    if (isInitial) {
      if (serverMode === 'document') {
        document.getElementById('tabsBar').classList.add('hidden');
        switchTab('file');
        document.getElementById('fileReplaceWrap').classList.add('hidden');
        document.getElementById('fileNameWrap').classList.add('hidden');
        document.getElementById('fileAutoActivateRow').classList.add('hidden');
        document.getElementById('docFileNameWrap').classList.remove('hidden');
        if (info.targetHint) {
          document.getElementById('docTargetName').value = info.targetHint;
        }
        document.getElementById('pageTitle').textContent = '上传文件到电视配置目录';
      } else if (serverMode === 'properties' && info.currentProfile) {
        const cur = info.currentProfile;
        document.getElementById('tabControlBtn').classList.add('hidden');
        document.getElementById('tabProxiesBtn').classList.add('hidden');
        document.getElementById('tabNodesBtn').classList.add('hidden');
        document.getElementById('tabAppsBtn').classList.add('hidden');
        document.getElementById('tabListBtn').classList.add('hidden');
        document.getElementById('urlReplaceWrap').classList.add('hidden');
        document.getElementById('fileReplaceWrap').classList.add('hidden');
        document.getElementById('urlAutoActivateRow').classList.add('hidden');
        document.getElementById('fileAutoActivateRow').classList.add('hidden');
        document.getElementById('urlAutoCommitRow').classList.remove('hidden');
        document.getElementById('fileAutoCommitRow').classList.remove('hidden');
        document.getElementById('urlName').value = cur.name || '';
        document.getElementById('fileProfileName').value = cur.name || '';
        document.getElementById('urlInput').value = cur.source || '';
        setIntervalUI(cur.intervalMinutes || 0);
        const ageInput = document.getElementById('urlAgeKey');
        ageInput.value = cur.ageSecretKey || '';
        if (cur.hasAgeSecretKey) ageInput.placeholder = '已保存 AGE 私钥（留空保持原密钥不变）';
        switchTab(cur.type === 'File' ? 'file' : 'url');
      } else {
        switchTab(info.initialTab || 'control');
      }
    }
  } catch (_) {}
}

loadInfo(true);
</script>
</body>
</html>"""
}
