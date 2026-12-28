/*
 * xyzcar 车机交互原型底座脚本（零依赖，兼容 file:// 直接打开）
 * 精确同步 LocalStore.kt 的 5 档缩放、MainLayout.kt 的导航断点与 PlayerPanel.kt 的播放条/播放页适配。
 */
(function (global) {
  'use strict';

  // 与 app/src/main/java/com/ryan/xyzcar/data/LocalStore.kt 完全一致（由 check-code.sh 自动校验）
  var CHROME_SCALES = [0.86, 0.93, 1.0, 1.1, 1.22];
  var SIZE_SCALES = [0.68, 0.74, 0.8, 0.94, 1.1];
  var SIZE_LABELS = ['较小', '小', '标准', '大', '特大'];

  var VIEWPORTS = [
    { key: 'seal08', label: '海豹 08', w: 1280, h: 600, desc: '海豹 08 实车窗口 1280×600dp' },
    { key: 'screen3k', label: '3K 标准', w: 1280, h: 640, desc: '3K 2880×1440 / 2.25 = 1280×640dp（对齐 UiSnapshots）' },
    { key: 'compact', label: '紧凑横屏', w: 960, h: 600, desc: '960×600dp' },
    { key: 'split7', label: '七分屏', w: 896, h: 600, desc: '7:3 分屏的大窗 896×600dp' },
    { key: 'split12', label: '1/2 分屏', w: 640, h: 600, desc: '640×600dp' },
    { key: 'split13', label: '1/3 窄屏', w: 420, h: 600, desc: '420×600dp（<600dp 切底栏）' },
    { key: 'split3', label: '三分屏', w: 384, h: 600, desc: '7:3 分屏的小窗 384×600dp' },
    { key: 'portrait', label: '竖屏', w: 420, h: 760, desc: '420×760dp' },
    { key: 'ultrawide', label: '超宽屏', w: 1440, h: 640, desc: '带鱼屏扩展场景 1440×640dp' },
  ];

  var TABS = [
    {
      key: 'discover',
      label: '发现',
      svg: '<svg class="xyz-nav-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="12" r="9"/><polygon points="15.5,8.5 13.4,13.4 8.5,15.5 10.6,10.6" fill="currentColor" stroke="none"/></svg>',
    },
    {
      key: 'recommend',
      label: '推荐',
      svg: '<svg class="xyz-nav-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M12 3l1.9 5.1L19 10l-5.1 1.9L12 17l-1.9-5.1L5 10l5.1-1.9L12 3z"/><path d="M18.5 15.5l.8 2.2 2.2.8-2.2.8-.8 2.2-.8-2.2-2.2-.8 2.2-.8.8-2.2z" fill="currentColor" stroke="none"/></svg>',
    },
    {
      key: 'subscriptions',
      label: '订阅',
      svg: '<svg class="xyz-nav-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="4" y="7" width="16" height="13" rx="2.5"/><path d="M7 4h10"/><polygon points="10,11 15.5,13.5 10,16" fill="currentColor" stroke="none"/></svg>',
    },
    {
      key: 'search',
      label: '搜索',
      svg: '<svg class="xyz-nav-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2"><circle cx="11" cy="11" r="6.5"/><path d="M16 16l4.5 4.5" stroke-linecap="round"/></svg>',
    },
    {
      key: 'me',
      label: '我的',
      svg: '<svg class="xyz-nav-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="8.5" r="3.5"/><path d="M5 19.5c1.5-3.3 4.1-5 7-5s5.5 1.7 7 5" stroke-linecap="round"/></svg>',
    },
  ];

  var HEX_COLOR_RE = /^#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$/;
  var TOUCH_EPS = 0.05; // 消除浏览器浮点反算产生的 71.999955dp 临界抖动

  function esc(str) {
    return String(str == null ? '' : str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  // 统一规范为 6 位 #RRGGBB（兼容 #RGB 与 #RRGGBBAA），避免后续透明度拼接出非法 CSS 颜色
  function safeColor(color, fallback) {
    var fb = typeof fallback === 'string' && HEX_COLOR_RE.test(fallback.trim()) ? fallback.trim() : '#2E9BCF';
    var raw = typeof color === 'string' && HEX_COLOR_RE.test(color.trim()) ? color.trim() : fb;
    var hex = raw.slice(1);
    if (hex.length === 3) {
      return '#' + hex[0] + hex[0] + hex[1] + hex[1] + hex[2] + hex[2];
    }
    if (hex.length === 8) {
      return '#' + hex.slice(0, 6);
    }
    return '#' + hex;
  }

  function hexToRgba(color, alpha) {
    var hex = safeColor(color, '#2E9BCF').slice(1);
    var r = parseInt(hex.slice(0, 2), 16);
    var g = parseInt(hex.slice(2, 4), 16);
    var b = parseInt(hex.slice(4, 6), 16);
    return 'rgba(' + r + ', ' + g + ', ' + b + ', ' + alpha + ')';
  }

  function formatTime(sec) {
    var s = Math.max(0, Math.floor(sec));
    var h = Math.floor(s / 3600);
    var m = Math.floor((s % 3600) / 60);
    var r = s % 60;
    var pad = function (n) { return (n < 10 ? '0' : '') + n; };
    return h > 0 ? h + ':' + pad(m) + ':' + pad(r) : pad(m) + ':' + pad(r);
  }

  function mount(config) {
    var host = typeof config.mountEl === 'string'
      ? document.querySelector(config.mountEl)
      : config.mountEl;
    if (!host) throw new Error('XyzCarKit: mountEl not found');

    var tabs = Array.isArray(config.tabs) && config.tabs.length ? config.tabs : TABS;
    var states = Array.isArray(config.states) && config.states.length
      ? config.states
      : [{ key: 'normal', label: '正常' }];

    var initNow = config.nowPlaying || {
      id: 'default',
      title: '合成示例：如何用分层架构设计低干扰车载音频体验',
      podcast: '车内电台样本',
      badge: '车',
      accent: '#2E9BCF',
      accentDark: '#102636',
      progressSec: 1245,
      durationSec: 3420,
    };

    var model = {
      viewport: config.viewport || 'seal08',
      theme: config.theme || 'light',
      sizeLevel: typeof config.sizeLevel === 'number' ? config.sizeLevel : 2,
      touchAudit: false,
      fitMode: 'fit', // 'fit' | 'actual'
      activeTab: config.activeTab || 'subscriptions',
      pageState: states[0].key,
      playerExpanded: false,
      playing: typeof config.playing === 'boolean' ? config.playing : true,
      progressSec: typeof initNow.progressSec === 'number' ? initNow.progressSec : 1245,
      durationSec: typeof initNow.durationSec === 'number' ? initNow.durationSec : 3420,
      queueSize: typeof config.queueSize === 'number' ? config.queueSize : 3,
      nowPlaying: Object.assign({}, initNow),
    };

    var snackTimer = null;
    var shellMounted = false;
    var playerMounted = false;
    var playerAnimating = false;
    var playerAnimSeq = 0;
    var playerAnimTimer = null;
    var lastFocusBeforePlayer = null;
    var auditRaf = null;
    var auditFallbackTimer = null;
    var tabScrollMap = Object.create(null);

    host.innerHTML =
      '<div class="wb-root">' +
        '<header class="wb-bar" data-role="wb-bar">' +
          '<div class="wb-brand">' +
            '<span>' + esc(config.title || 'xyzcar 原型') + '</span>' +
            '<span class="wb-badge">Mockup Kit</span>' +
          '</div>' +
          '<div class="wb-group">' +
            '<span class="wb-label">视口</span>' +
            '<div class="wb-seg" data-role="vp-seg"></div>' +
          '</div>' +
          '<div class="wb-group">' +
            '<span class="wb-label">外观</span>' +
            '<div class="wb-seg" data-role="theme-seg">' +
              '<button class="wb-btn" data-theme-val="light">浅色</button>' +
              '<button class="wb-btn" data-theme-val="dark">深色</button>' +
            '</div>' +
          '</div>' +
          '<div class="wb-group">' +
            '<span class="wb-label">显示大小</span>' +
            '<div class="wb-seg" data-role="size-seg"></div>' +
          '</div>' +
          '<div class="wb-group" data-role="state-group">' +
            '<span class="wb-label">页面态</span>' +
            '<div class="wb-seg" data-role="state-seg"></div>' +
          '</div>' +
          '<div class="wb-group">' +
            '<button class="wb-btn is-warn" data-role="touch-btn" style="background:var(--wb-chip);border:1px solid var(--wb-border)">热区标尺 ≥72dp</button>' +
            '<button class="wb-btn" data-role="fit-btn" style="background:var(--wb-chip);border:1px solid var(--wb-border)">1:1 原尺寸</button>' +
          '</div>' +
          '<div class="wb-meta" data-role="meta"></div>' +
        '</header>' +
        '<main class="wb-stage" data-role="stage">' +
          '<div class="wb-frame-wrap" data-role="frame-wrap">' +
            '<div class="wb-bezel" data-role="bezel">' +
              '<div class="xyz-viewport" data-role="viewport">' +
                '<div class="xyz-device" data-role="device" data-theme="light" data-touch-audit="off">' +
                  '<div class="xyz-shell" data-role="shell" data-nav-layout="wide" data-content-wide="1"></div>' +
                  '<div class="xyz-player-overlay" data-role="player-overlay" aria-hidden="true"></div>' +
                  '<div class="xyz-snackbar" data-role="snackbar"></div>' +
                  '<div class="xyz-touch-layer" data-role="touch-layer"></div>' +
                '</div>' +
              '</div>' +
            '</div>' +
          '</div>' +
        '</main>' +
      '</div>';

    var els = {
      wbBar: host.querySelector('[data-role="wb-bar"]'),
      vpSeg: host.querySelector('[data-role="vp-seg"]'),
      themeSeg: host.querySelector('[data-role="theme-seg"]'),
      sizeSeg: host.querySelector('[data-role="size-seg"]'),
      stateGroup: host.querySelector('[data-role="state-group"]'),
      stateSeg: host.querySelector('[data-role="state-seg"]'),
      touchBtn: host.querySelector('[data-role="touch-btn"]'),
      fitBtn: host.querySelector('[data-role="fit-btn"]'),
      meta: host.querySelector('[data-role="meta"]'),
      stage: host.querySelector('[data-role="stage"]'),
      frameWrap: host.querySelector('[data-role="frame-wrap"]'),
      bezel: host.querySelector('[data-role="bezel"]'),
      viewport: host.querySelector('[data-role="viewport"]'),
      device: host.querySelector('[data-role="device"]'),
      shell: host.querySelector('[data-role="shell"]'),
      playerOverlay: host.querySelector('[data-role="player-overlay"]'),
      snackbar: host.querySelector('[data-role="snackbar"]'),
      touchLayer: host.querySelector('[data-role="touch-layer"]'),
    };

    // 初始关闭态强制 inert，防止键盘 Tab 焦点穿透进隐藏播放页导致设备画布滚动
    els.playerOverlay.inert = true;

    els.vpSeg.innerHTML = VIEWPORTS.map(function (vp) {
      return '<button class="wb-btn" data-vp="' + esc(vp.key) + '" title="' + esc(vp.desc) + '">' + esc(vp.label) + '</button>';
    }).join('');

    els.sizeSeg.innerHTML = SIZE_LABELS.map(function (lb, idx) {
      return '<button class="wb-btn" data-size="' + idx + '" title="外框 ' + CHROME_SCALES[idx] + '× / 内容 ' + SIZE_SCALES[idx] + '×">' + esc(lb) + '</button>';
    }).join('');

    if (states.length <= 1) {
      els.stateGroup.style.display = 'none';
    } else {
      els.stateSeg.innerHTML = states.map(function (st) {
        return '<button class="wb-btn" data-state="' + esc(st.key) + '">' + esc(st.label) + '</button>';
      }).join('');
    }

    function showToast(msg) {
      els.snackbar.textContent = String(msg == null ? '' : msg);
      els.snackbar.classList.add('is-show');
      clearTimeout(snackTimer);
      snackTimer = setTimeout(function () {
        els.snackbar.classList.remove('is-show');
      }, 2200);
    }

    function getViewport() {
      for (var i = 0; i < VIEWPORTS.length; i++) {
        if (VIEWPORTS[i].key === model.viewport) return VIEWPORTS[i];
      }
      return VIEWPORTS[0];
    }

    function computeMetrics() {
      var vp = getViewport();
      var chromeScale = CHROME_SCALES[model.sizeLevel];
      var uiScale = SIZE_SCALES[model.sizeLevel] / chromeScale;
      var logicalW = Math.round(vp.w / chromeScale);
      var logicalH = Math.round(vp.h / chromeScale);

      // 严格按 MainLayout.kt:148-167 分别计算 MiniPlayer 与 ContentArea 可用宽度
      var navLayout = logicalW < 600 ? 'narrow' : (logicalW < 780 ? 'medium' : 'wide');
      var miniW;
      var contentAreaW;
      if (navLayout === 'narrow') {
        miniW = Math.max(0, logicalW - 24);        // padding(horizontal = 12.dp)
        contentAreaW = Math.max(0, logicalW - 32); // padding(horizontal = 16.dp)
      } else if (navLayout === 'medium') {
        miniW = Math.max(0, logicalW - 92 - 14);   // NavRail(92) + end(14)
        contentAreaW = Math.max(0, miniW - 8);     // start(8)
      } else {
        miniW = Math.max(0, logicalW - 112 - 24);  // NavRail(112) + end(24)
        contentAreaW = Math.max(0, miniW - 8);     // start(8)
      }
      var contentLogicalW = Math.round(contentAreaW / uiScale);
      var contentWide = contentLogicalW >= 960;

      // 侧栏高度动态计算（MainLayout.kt:247-250）
      var railItemH = Math.max(72, Math.min(104, Math.floor((logicalH - 32 - 6 * (tabs.length - 1)) / tabs.length)));
      var railShowLabel = railItemH >= 84;

      // 全屏播放页自适应参数（PlayerPanel.kt:783-813）
      var fpLandscape = logicalW > logicalH * 1.15 && logicalW >= 720;
      var fpBigCover = fpLandscape || logicalH >= 680;
      var fpShort = logicalH < 520;
      var fpUltra = logicalH < 460;

      return {
        vp: vp,
        chromeScale: chromeScale,
        uiScale: uiScale,
        logicalW: logicalW,
        logicalH: logicalH,
        navLayout: navLayout,
        layout: navLayout,
        miniW: miniW,
        miniWide: miniW >= 760,
        miniTight: miniW < 400,
        contentAreaW: contentAreaW,
        contentLogicalW: contentLogicalW,
        contentWide: contentWide,
        railItemH: railItemH,
        railShowLabel: railShowLabel,
        bottomTight: logicalW < 400,
        fpLandscape: fpLandscape,
        fpBigCover: fpBigCover,
        fpShort: fpShort,
        fpUltra: fpUltra,
      };
    }

    function scheduleTouchAudit(waitMs) {
      if (auditRaf) cancelAnimationFrame(auditRaf);
      clearTimeout(auditFallbackTimer);
      auditRaf = requestAnimationFrame(function () {
        auditRaf = null;
        if (!playerAnimating) updateTouchAudit(computeMetrics());
      });
      if (waitMs) {
        auditFallbackTimer = setTimeout(function () {
          if (!playerAnimating) updateTouchAudit(computeMetrics());
        }, waitMs);
      }
    }

    function ensureChromeSkeleton() {
      if (shellMounted) return;
      shellMounted = true;

      if (config.chrome === false) {
        els.shell.innerHTML =
          '<div class="xyz-content-host" data-role="content-host">' +
            '<div class="xyz-content-scaler" data-role="content-scaler"></div>' +
          '</div>';
        return;
      }

      var navHtml = tabs.map(function (t) {
        return (
          '<button class="xyz-nav-item" data-tab="' + t.key + '" data-touch="nav-' + t.key + '">' +
            '<span class="xyz-nav-pill">' + t.svg + '</span>' +
            '<span class="xyz-nav-label">' + t.label + '</span>' +
          '</button>'
        );
      }).join('');

      var queueIcon =
        '<svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round">' +
          '<path d="M4 6h12M4 11h12M4 16h8"/>' +
          '<polygon points="15,14 20.5,17 15,20" fill="currentColor" stroke="none"/>' +
        '</svg>';

      els.shell.innerHTML =
        '<nav class="xyz-rail" data-role="nav-rail" aria-label="侧边导航">' + navHtml + '</nav>' +
        '<div class="xyz-main-col">' +
          '<div class="xyz-content-host" data-role="content-host">' +
            '<div class="xyz-content-scaler" data-role="content-scaler"></div>' +
          '</div>' +
          '<div class="xyz-mini" data-role="mini-player" data-mini-wide="1" data-mini-tight="0">' +
            '<div class="xyz-mini-controls">' +
              '<button class="xyz-mini-touch xyz-mini-seek" data-action="seek-back" data-touch="mini-back" title="后退 15 秒">-15</button>' +
              '<button class="xyz-mini-touch" data-action="toggle-play" data-touch="mini-play" title="播放 / 暂停">' +
                '<span class="xyz-mini-fab-visual" data-role="mini-play-icon"></span>' +
              '</button>' +
              '<button class="xyz-mini-touch xyz-mini-seek" data-action="seek-fwd" data-touch="mini-fwd" title="前进 30 秒">+30</button>' +
            '</div>' +
            '<button class="xyz-mini-info" data-action="expand-player" data-touch="mini-expand">' +
              '<div class="xyz-mini-cover" data-role="mini-cover"></div>' +
              '<div style="min-width:0;flex:1">' +
                '<div class="xyz-mini-title" data-role="mini-title"></div>' +
                '<div class="xyz-mini-sub xyz-tnum" data-role="mini-sub"></div>' +
              '</div>' +
            '</button>' +
            '<button class="xyz-mini-touch" data-action="open-queue" data-touch="mini-queue" title="播放列表">' +
              queueIcon +
              '<span class="xyz-mini-qbadge xyz-tnum" data-role="mini-qbadge"></span>' +
            '</button>' +
            '<div class="xyz-mini-progress"><span data-role="mini-bar"></span></div>' +
          '</div>' +
        '</div>' +
        '<nav class="xyz-bottom-nav" data-role="bottom-nav" aria-label="底部导航">' + navHtml + '</nav>';
    }

    function syncChromeState(metrics) {
      if (config.chrome === false) return;

      els.shell.querySelectorAll('[data-tab]').forEach(function (btn) {
        btn.classList.toggle('is-active', btn.getAttribute('data-tab') === model.activeTab);
      });

      var railEl = els.shell.querySelector('[data-role="nav-rail"]');
      if (railEl) railEl.classList.toggle('is-hide-label', !metrics.railShowLabel);
      var bottomEl = els.shell.querySelector('[data-role="bottom-nav"]');
      if (bottomEl) bottomEl.classList.toggle('is-tight', metrics.bottomTight);

      var miniEl = els.shell.querySelector('[data-role="mini-player"]');
      if (miniEl) {
        miniEl.setAttribute('data-mini-wide', metrics.miniWide ? '1' : '0');
        miniEl.setAttribute('data-mini-tight', metrics.miniTight ? '1' : '0');
      }

      var pct = Math.min(100, Math.round((model.progressSec / Math.max(1, model.durationSec)) * 100));
      var playIcon = model.playing
        ? '<svg width="26" height="26" viewBox="0 0 24 24" fill="currentColor"><rect x="6" y="5" width="4" height="14" rx="1.5"/><rect x="14" y="5" width="4" height="14" rx="1.5"/></svg>'
        : '<svg width="26" height="26" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5.5v13l11-6.5-11-6.5z"/></svg>';

      var playEl = els.shell.querySelector('[data-role="mini-play-icon"]');
      if (playEl) playEl.innerHTML = playIcon;
      var coverEl = els.shell.querySelector('[data-role="mini-cover"]');
      if (coverEl) {
        coverEl.style.backgroundColor = safeColor(model.nowPlaying.accent, '#2E9BCF');
        coverEl.textContent = String(model.nowPlaying.badge || '播');
      }
      var titleEl = els.shell.querySelector('[data-role="mini-title"]');
      if (titleEl) titleEl.textContent = String(model.nowPlaying.title || '暂无播放');
      var subEl = els.shell.querySelector('[data-role="mini-sub"]');
      if (subEl) {
        subEl.textContent = formatTime(model.progressSec) + ' / ' + formatTime(model.durationSec) + ' · ' + String(model.nowPlaying.podcast || '');
      }
      var barEl = els.shell.querySelector('[data-role="mini-bar"]');
      if (barEl) barEl.style.width = pct + '%';

      var qBadge = els.shell.querySelector('[data-role="mini-qbadge"]');
      if (qBadge) {
        if (model.queueSize > 0) {
          qBadge.style.display = '';
          qBadge.textContent = String(model.queueSize);
        } else {
          qBadge.style.display = 'none';
        }
      }
    }

    function ensurePlayerSkeleton() {
      if (playerMounted) return;
      playerMounted = true;
      if (typeof config.renderPlayer === 'function') return;

      els.playerOverlay.innerHTML =
        '<div class="xyz-fp-topbar">' +
          '<button class="xyz-fp-close" data-action="collapse-player" data-role="fp-close" data-touch="fp-close">收起播放页</button>' +
          '<span data-role="fp-podcast" style="color:rgba(255,255,255,0.72);font-size:18px;font-weight:600"></span>' +
        '</div>' +
        '<div class="xyz-fp-body">' +
          '<div class="xyz-fp-left">' +
            '<div class="xyz-fp-header-block">' +
              '<div class="xyz-fp-cover" data-role="fp-cover"></div>' +
              '<div class="xyz-fp-title" data-role="fp-title"></div>' +
            '</div>' +
            '<div class="xyz-fp-progress-wrap">' +
              '<div class="xyz-fp-track"><div class="xyz-fp-track-fill" data-role="fp-bar"></div></div>' +
              '<div class="xyz-fp-times xyz-tnum">' +
                '<span data-role="fp-cur"></span>' +
                '<span data-role="fp-dur"></span>' +
              '</div>' +
            '</div>' +
            '<div class="xyz-fp-controls">' +
              '<button class="xyz-fp-btn" data-action="seek-back" data-role="fp-back" data-touch="fp-back">-15</button>' +
              '<button class="xyz-fp-btn is-play" data-action="toggle-play" data-role="fp-play" data-touch="fp-play"></button>' +
              '<button class="xyz-fp-btn" data-action="seek-fwd" data-role="fp-fwd" data-touch="fp-fwd">+30</button>' +
            '</div>' +
          '</div>' +
          '<div class="xyz-fp-right xyz-scroll" data-role="fp-right">' +
            '<div style="font-size:18px;font-weight:700;color:rgba(255,255,255,0.65);margin-bottom:14px">右侧联动面板 · 文字稿 / 简介 / 播放列表</div>' +
            '<p style="font-size:22px;line-height:36px;color:#fff;font-weight:600;margin:0 0 14px">「上车三秒内继续播放，所有主控区保持 72dp 以上触控面积，视线离开路面的时间尽量压到最低。」</p>' +
            '<p style="font-size:20px;line-height:34px;color:rgba(255,255,255,0.58);margin:0 0 12px">在写 Compose 之前先用交互式 HTML 原型把横屏、分屏与 5 档缩放全部点一遍，能大幅减少后期返工。</p>' +
            '<p style="font-size:20px;line-height:34px;color:rgba(255,255,255,0.58);margin:0 0 12px">播放态切换仅局部刷新控件与进度，右侧文字稿与简介区域的滚动位置完整保留。</p>' +
            '<p style="font-size:20px;line-height:34px;color:rgba(255,255,255,0.58);margin:0">确认手感后再按 Slice 分块实现，并用 Paparazzi 截图逐张对照验收。</p>' +
          '</div>' +
        '</div>';
    }

    // 根据逻辑视口可用宽高精确计算全屏播放页各元素尺寸，保证 7 视口 × 5 档 100% 零裁切
    function applyPlayerSizing(metrics) {
      var w = metrics.logicalW;
      var h = metrics.logicalH;
      var land = metrics.fpLandscape;

      var closeH = h < 460 ? 48 : (h < 560 ? 54 : 62);
      var padH = (!land && w < 420) ? 16 : (h < 560 ? 22 : 28);
      var topPadV = h < 460 ? 6 : (h < 560 ? 8 : 12);
      var bodyPadBottom = h < 460 ? 10 : (h < 560 ? 14 : 20);
      var leftGap = h < 460 ? 8 : (h < 560 ? 10 : 14);

      // 主控三键尺寸：同时受高度与水平可用宽度约束
      var playSize = h < 460 ? 76 : (h < 560 ? 86 : 96);
      var sideSize = h < 460 ? 64 : (h < 560 ? 72 : 78);
      var ctrlGap = h < 560 ? 16 : 20;

      var ctrlAvailW = land ? Math.floor((w - padH * 2 - 28) * 0.48) : (w - padH * 2);
      if (playSize + sideSize * 2 + ctrlGap * 2 > ctrlAvailW) {
        var scale = Math.max(0.68, (ctrlAvailW - 4) / (playSize + sideSize * 2 + ctrlGap * 2));
        playSize = Math.floor(playSize * scale);
        sideSize = Math.floor(sideSize * scale);
        ctrlGap = Math.max(10, Math.floor(ctrlGap * scale));
      }

      // 封面尺寸：按扣除顶栏、标题、进度与主控后的剩余高度反推，绝不溢出容器
      var bodyAvailH = h - (closeH + topPadV + 6) - (6 + bodyPadBottom);
      var coverSize;
      if (metrics.fpBigCover) {
        // 标题(2行约60) + 进度(38) + 主控(playSize) + 间距(leftGap*3 + 10)
        var reservedH = 60 + 38 + playSize + leftGap * 3 + 12;
        var maxCoverByH = Math.max(68, bodyAvailH - reservedH);
        var maxCoverByW = land ? Math.floor(ctrlAvailW * 0.56) : Math.floor(ctrlAvailW * 0.48);
        coverSize = Math.max(68, Math.min(168, maxCoverByH, maxCoverByW));
      } else {
        coverSize = h < 520 ? 72 : 82;
      }

      var st = els.playerOverlay.style;
      st.setProperty('--fp-close-h', closeH + 'px');
      st.setProperty('--fp-top-pad', topPadV + 'px ' + padH + 'px 6px');
      st.setProperty('--fp-body-pad', '6px ' + padH + 'px ' + bodyPadBottom + 'px');
      st.setProperty('--fp-left-gap', leftGap + 'px');
      st.setProperty('--fp-play-size', playSize + 'px');
      st.setProperty('--fp-side-size', sideSize + 'px');
      st.setProperty('--fp-ctrl-gap', ctrlGap + 'px');
      st.setProperty('--fp-cover-size', coverSize + 'px');
      st.setProperty('--fp-cover-font', Math.max(24, Math.round(coverSize * 0.34)) + 'px');
    }

    function syncPlayerState(metrics) {
      if (typeof config.renderPlayer === 'function') {
        els.playerOverlay.innerHTML = config.renderPlayer(makeContext());
        return;
      }
      ensurePlayerSkeleton();
      applyPlayerSizing(metrics);

      var accent = safeColor(model.nowPlaying.accent, '#2E9BCF');
      var accentDark = safeColor(model.nowPlaying.accentDark, '#102636');
      var pct = Math.min(100, Math.round((model.progressSec / Math.max(1, model.durationSec)) * 100));

      els.playerOverlay.setAttribute('data-fp-landscape', metrics.fpLandscape ? '1' : '0');
      els.playerOverlay.setAttribute('data-fp-bigcover', metrics.fpBigCover ? '1' : '0');
      els.playerOverlay.setAttribute('data-fp-short', metrics.fpShort ? '1' : '0');
      els.playerOverlay.setAttribute('data-fp-ultra', metrics.fpUltra ? '1' : '0');
      els.playerOverlay.style.background =
        'radial-gradient(circle at 22% 28%, ' + hexToRgba(accent, 0.34) + ' 0%, transparent 52%), linear-gradient(160deg, ' + accentDark + ' 0%, #0e1116 100%)';

      var podEl = els.playerOverlay.querySelector('[data-role="fp-podcast"]');
      if (podEl) podEl.textContent = String(model.nowPlaying.podcast || '');
      var covEl = els.playerOverlay.querySelector('[data-role="fp-cover"]');
      if (covEl) {
        covEl.style.background = 'linear-gradient(135deg, ' + accent + ', #1b3b52)';
        covEl.textContent = String(model.nowPlaying.badge || '播');
      }
      var titleEl = els.playerOverlay.querySelector('[data-role="fp-title"]');
      if (titleEl) titleEl.textContent = String(model.nowPlaying.title || '');
      var barEl = els.playerOverlay.querySelector('[data-role="fp-bar"]');
      if (barEl) {
        barEl.style.width = pct + '%';
        barEl.style.backgroundColor = accent;
      }
      var curEl = els.playerOverlay.querySelector('[data-role="fp-cur"]');
      if (curEl) curEl.textContent = formatTime(model.progressSec);
      var durEl = els.playerOverlay.querySelector('[data-role="fp-dur"]');
      if (durEl) durEl.textContent = formatTime(model.durationSec);
      var playEl = els.playerOverlay.querySelector('[data-role="fp-play"]');
      if (playEl) {
        playEl.style.backgroundColor = accent;
        playEl.textContent = model.playing ? '❚❚' : '▶';
      }
    }

    function applyGeometry(metrics) {
      var vp = metrics.vp;
      var bezelPad = 20;

      // 先更新顶部元信息再测量工具栏高度，防止折行产生多余滚动
      var navMode = metrics.navLayout === 'narrow' ? '底栏' : (metrics.navLayout === 'medium' ? '紧凑侧栏' : '标准侧栏');
      els.meta.innerHTML =
        '<span>窗口 ' + vp.w + '×' + vp.h + '</span>' +
        '<span>逻辑 ' + metrics.logicalW + '×' + metrics.logicalH + 'dp · ' + navMode + '</span>' +
        '<span>内容 ' + metrics.contentLogicalW + 'dp (' + Math.round(SIZE_SCALES[model.sizeLevel] * 100) + '%)</span>';

      els.viewport.style.width = vp.w + 'px';
      els.viewport.style.height = vp.h + 'px';

      els.device.style.width = metrics.logicalW + 'px';
      els.device.style.height = metrics.logicalH + 'px';
      els.device.style.transform = 'scale(' + metrics.chromeScale + ')';
      els.device.style.setProperty('--chrome-scale', String(metrics.chromeScale));
      els.device.style.setProperty('--ui-scale', String(metrics.uiScale));
      els.device.style.setProperty('--rail-item-h', metrics.railItemH + 'px');
      els.device.setAttribute('data-theme', model.theme);
      els.device.setAttribute('data-touch-audit', model.touchAudit ? 'on' : 'off');
      els.shell.setAttribute('data-nav-layout', metrics.navLayout);
      els.shell.setAttribute('data-content-wide', metrics.contentWide ? '1' : '0');

      var scalerEl = els.shell.querySelector('[data-role="content-scaler"]');
      if (scalerEl) {
        scalerEl.style.width = (100 / metrics.uiScale) + '%';
        scalerEl.style.height = (100 / metrics.uiScale) + '%';
        scalerEl.style.transform = 'scale(' + metrics.uiScale + ')';
      }

      var barH = els.wbBar.getBoundingClientRect().height || 52;
      var availW = Math.max(300, window.innerWidth - 36);
      var availH = Math.max(240, window.innerHeight - barH - 36);
      var rawW = vp.w + bezelPad;
      var rawH = vp.h + bezelPad;
      var fitScale = model.fitMode === 'actual'
        ? 1
        : Math.min(1, availW / rawW, availH / rawH);

      els.stage.classList.toggle('is-actual', model.fitMode === 'actual');
      els.bezel.style.width = rawW + 'px';
      els.bezel.style.height = rawH + 'px';
      els.bezel.style.transform = 'scale(' + fitScale + ')';
      els.frameWrap.style.width = Math.round(rawW * fitScale) + 'px';
      els.frameWrap.style.height = Math.round(rawH * fitScale) + 'px';
    }

    function computeVisibleIntersection(el, devRect) {
      var rect = el.getBoundingClientRect();
      var left = Math.max(rect.left, devRect.left);
      var top = Math.max(rect.top, devRect.top);
      var right = Math.min(rect.right, devRect.right);
      var bottom = Math.min(rect.bottom, devRect.bottom);

      var p = el.parentElement;
      while (p && p !== els.device) {
        var cs = window.getComputedStyle(p);
        var ox = cs.overflowX;
        var oy = cs.overflowY;
        var clipsX = ox === 'hidden' || ox === 'auto' || ox === 'scroll' || ox === 'clip';
        var clipsY = oy === 'hidden' || oy === 'auto' || oy === 'scroll' || oy === 'clip';
        if (clipsX || clipsY) {
          var pr = p.getBoundingClientRect();
          if (clipsX) {
            left = Math.max(left, pr.left);
            right = Math.min(right, pr.right);
          }
          if (clipsY) {
            top = Math.max(top, pr.top);
            bottom = Math.min(bottom, pr.bottom);
          }
        }
        p = p.parentElement;
      }

      return {
        raw: rect,
        left: left,
        top: top,
        right: right,
        bottom: bottom,
        width: right - left,
        height: bottom - top,
      };
    }

    function updateTouchAudit(metrics) {
      els.touchLayer.innerHTML = '';
      if (!model.touchAudit || playerAnimating) return;

      var devRect = els.device.getBoundingClientRect();
      if (devRect.width <= 0) return;

      var totalScale = devRect.width / metrics.logicalW;
      var vpScale = totalScale / metrics.chromeScale; // fitScale
      var scalerEl = els.shell.querySelector('[data-role="content-scaler"]');

      var targets = els.device.querySelectorAll('[data-touch]');
      var frag = document.createDocumentFragment();

      for (var i = 0; i < targets.length; i++) {
        var el = targets[i];
        if (!model.playerExpanded && els.playerOverlay.contains(el)) continue;
        if (model.playerExpanded && !els.playerOverlay.contains(el)) continue;

        var vis = computeVisibleIntersection(el, devRect);
        if (vis.raw.width < 1 || vis.raw.height < 1) continue;
        if (vis.width < 4 || vis.height < 4) continue;

        var left = (vis.left - devRect.left) / totalScale;
        var top = (vis.top - devRect.top) / totalScale;
        var boxW = vis.width / totalScale;
        var boxH = vis.height / totalScale;

        // 加入 TOUCH_EPS 容差避免 71.999955dp 浮点抖动误判
        var effW = vis.raw.width / vpScale;
        var effH = vis.raw.height / vpScale;
        var minEff = Math.min(effW, effH);
        var cls = minEff >= 72 - TOUCH_EPS ? 'is-pass' : (minEff >= 64 - TOUCH_EPS ? 'is-warn' : 'is-fail');

        var inContent = !!(scalerEl && scalerEl.contains(el));
        var designScale = inContent ? (metrics.chromeScale * metrics.uiScale) : metrics.chromeScale;
        var designW = effW / designScale;
        var designH = effH / designScale;
        var clipped = (vis.raw.width - vis.width > 2) || (vis.raw.height - vis.height > 2);

        var label = Math.round(effW) + '×' + Math.round(effH) + 'dp';
        if (inContent && Math.abs(Math.min(designW, designH) - minEff) >= 1.5) {
          label += ' (设' + Math.round(designW) + '×' + Math.round(designH) + ')';
        }
        if (clipped) label = '✂ ' + label;

        var box = document.createElement('div');
        box.className = 'xyz-touch-box ' + cls;
        box.style.left = left + 'px';
        box.style.top = top + 'px';
        box.style.width = boxW + 'px';
        box.style.height = boxH + 'px';

        // 仅当裁剪后框体高度足以容纳角标（>=18dp）时才渲染文字标签，杜绝角标伸出裁剪区覆盖下方组件
        if (boxH >= 18 && boxW >= 28) {
          var tag = document.createElement('span');
          tag.className = 'xyz-touch-tag';
          tag.textContent = label;
          box.appendChild(tag);
        }
        frag.appendChild(box);
      }
      els.touchLayer.appendChild(frag);
    }

    function syncToolbar() {
      els.vpSeg.querySelectorAll('[data-vp]').forEach(function (b) {
        b.classList.toggle('is-active', b.getAttribute('data-vp') === model.viewport);
      });
      els.themeSeg.querySelectorAll('[data-theme-val]').forEach(function (b) {
        b.classList.toggle('is-active', b.getAttribute('data-theme-val') === model.theme);
      });
      els.sizeSeg.querySelectorAll('[data-size]').forEach(function (b) {
        b.classList.toggle('is-active', Number(b.getAttribute('data-size')) === model.sizeLevel);
      });
      els.stateSeg.querySelectorAll('[data-state]').forEach(function (b) {
        b.classList.toggle('is-active', b.getAttribute('data-state') === model.pageState);
      });
      els.touchBtn.classList.toggle('is-active', model.touchAudit);
      els.fitBtn.classList.toggle('is-active', model.fitMode === 'actual');
    }

    function notifyPlaybackChange(metrics) {
      if (typeof config.onPlaybackChange === 'function') {
        var scalerEl = els.shell.querySelector('[data-role="content-scaler"]');
        config.onPlaybackChange(scalerEl, makeContext());
      }
    }

    // ctx.metrics 为实时 getter，确保事件闭包永不读到过期的布局/断点快照
    function makeContext() {
      var ctx = {
        model: model,
        toast: showToast,
        setNowPlaying: function (ep, opts) {
          opts = opts || {};
          model.nowPlaying = Object.assign({}, model.nowPlaying, ep);
          model.playing = true;
          var dur = typeof ep.durationSec === 'number' ? ep.durationSec : model.durationSec;
          var prog = typeof ep.progressSec === 'number' ? ep.progressSec : 0;
          if (dur > 0 && prog >= dur) prog = 0;
          model.durationSec = dur;
          model.progressSec = prog;
          var m = computeMetrics();
          syncChromeState(m);
          syncPlayerState(m);
          if (!opts.silent) notifyPlaybackChange(m);
          scheduleTouchAudit(60);
        },
        setPlaying: function (flag, opts) {
          opts = opts || {};
          if (flag && model.durationSec > 0 && model.progressSec >= model.durationSec) {
            model.progressSec = 0;
          }
          model.playing = !!flag;
          var m = computeMetrics();
          syncChromeState(m);
          syncPlayerState(m);
          if (!opts.silent) notifyPlaybackChange(m);
        },
        setTab: function (tab) {
          switchTab(tab);
        },
        rerender: function (opts) {
          renderAll(opts || { preserveScroll: true });
        },
        refreshTouchAudit: function (waitMs) {
          scheduleTouchAudit(waitMs || 80);
        },
      };
      Object.defineProperty(ctx, 'metrics', {
        get: computeMetrics,
        enumerable: true,
      });
      return ctx;
    }

    function renderContent(opts) {
      opts = opts || {};
      var scalerEl = els.shell.querySelector('[data-role="content-scaler"]');
      if (!scalerEl || typeof config.renderContent !== 'function') return;

      var prevTop = opts.preserveScroll ? scalerEl.scrollTop : (opts.restoreTabScroll ? (tabScrollMap[model.activeTab] || 0) : 0);
      var ctx = makeContext();
      scalerEl.innerHTML = '<div class="xyz-view-wrap' + (opts.animate ? ' xyz-animate-in' : '') + '">' + config.renderContent(ctx) + '</div>';
      scalerEl.scrollTop = prevTop;

      if (typeof config.bindEvents === 'function') {
        config.bindEvents(scalerEl, ctx);
      }
    }

    function switchTab(nextTab) {
      if (nextTab === model.activeTab) return;
      var scalerEl = els.shell.querySelector('[data-role="content-scaler"]');
      if (scalerEl) tabScrollMap[model.activeTab] = scalerEl.scrollTop;
      model.activeTab = nextTab;
      if (typeof config.onTabChange === 'function') {
        config.onTabChange(model.activeTab, makeContext());
      }
      renderAll({ restoreTabScroll: true, animate: true });
    }

    function finishPlayerAnimation(seq) {
      if (seq !== playerAnimSeq) return;
      // 确认没有仍在运行中的 transform 过渡，防止快速反向操作时提前解锁
      if (typeof els.playerOverlay.getAnimations === 'function') {
        var running = els.playerOverlay.getAnimations().some(function (a) {
          return a.playState === 'running' && a.transitionProperty === 'transform';
        });
        if (running) return;
      }
      clearTimeout(playerAnimTimer);
      playerAnimating = false;
      updateTouchAudit(computeMetrics());
    }

    function togglePlayerExpanded(open) {
      if (model.playerExpanded === open) return;
      model.playerExpanded = open;
      var metrics = computeMetrics();
      syncPlayerState(metrics);

      // 键盘焦点隔离：展开时锁死后台 shell，收起时锁死隐藏播放页并归还焦点
      if (open) {
        lastFocusBeforePlayer = document.activeElement;
        els.shell.inert = true;
        els.shell.setAttribute('aria-hidden', 'true');
        els.playerOverlay.inert = false;
        els.playerOverlay.setAttribute('aria-hidden', 'false');
      } else {
        els.playerOverlay.inert = true;
        els.playerOverlay.setAttribute('aria-hidden', 'true');
        els.shell.inert = false;
        els.shell.setAttribute('aria-hidden', 'false');
      }

      playerAnimSeq++;
      var seq = playerAnimSeq;
      playerAnimating = true;
      els.touchLayer.innerHTML = '';
      clearTimeout(playerAnimTimer);
      els.playerOverlay.classList.toggle('is-open', open);

      if (open) {
        var closeBtn = els.playerOverlay.querySelector('[data-role="fp-close"]');
        if (closeBtn && typeof closeBtn.focus === 'function') {
          closeBtn.focus({ preventScroll: true });
        }
      } else if (lastFocusBeforePlayer && host.contains(lastFocusBeforePlayer) && typeof lastFocusBeforePlayer.focus === 'function') {
        lastFocusBeforePlayer.focus({ preventScroll: true });
        lastFocusBeforePlayer = null;
      }

      playerAnimTimer = setTimeout(function () {
        if (seq !== playerAnimSeq) return;
        playerAnimating = false;
        updateTouchAudit(computeMetrics());
      }, 480);
    }

    function handleViewportOrScaleChange(prevMetrics) {
      var nextMetrics = computeMetrics();
      syncToolbar();
      syncChromeState(nextMetrics);
      syncPlayerState(nextMetrics);
      applyGeometry(nextMetrics);

      var breakpointChanged =
        prevMetrics.navLayout !== nextMetrics.navLayout ||
        prevMetrics.contentWide !== nextMetrics.contentWide;

      if (typeof config.onMetricsChange === 'function') {
        config.onMetricsChange(makeContext(), prevMetrics);
      } else if (breakpointChanged) {
        // 断点变化时保留滚动位置重绘内容，让依赖 ctx.metrics 的自定义原型即时切换双栏/窄屏模板
        renderContent({ preserveScroll: true });
      }

      scheduleTouchAudit(340);
    }

    function renderAll(opts) {
      opts = opts || {};
      var metrics = computeMetrics();
      syncToolbar();
      ensureChromeSkeleton();
      syncChromeState(metrics);
      applyGeometry(metrics);

      if (!opts.chromeOnly) {
        renderContent(opts);
      }

      syncPlayerState(metrics);
      els.playerOverlay.classList.toggle('is-open', model.playerExpanded);

      scheduleTouchAudit(340);
    }

    // 捕获阶段监听设备内一切滚动容器与 CSS 进场动画结束，彻底消除标尺滞后与错位
    els.device.addEventListener('scroll', function () {
      if (model.touchAudit && !playerAnimating) scheduleTouchAudit();
    }, { capture: true, passive: true });

    els.device.addEventListener('animationend', function () {
      if (model.touchAudit && !playerAnimating) scheduleTouchAudit();
    }, { capture: true });

    els.device.addEventListener('animationcancel', function () {
      if (model.touchAudit && !playerAnimating) scheduleTouchAudit();
    }, { capture: true });

    // 仅在播放页 transform 真正结束时解锁标尺，不把反向操作触发的 transitioncancel 误判为结束
    els.playerOverlay.addEventListener('transitionend', function (e) {
      if (e.target !== els.playerOverlay || e.propertyName !== 'transform') return;
      finishPlayerAnimation(playerAnimSeq);
    });

    [els.bezel, els.device, els.frameWrap].forEach(function (node) {
      var onEnd = function (e) {
        if (e.target !== node) return;
        if (model.touchAudit && !playerAnimating) updateTouchAudit(computeMetrics());
      };
      node.addEventListener('transitionend', onEnd);
    });

    if (typeof ResizeObserver === 'function') {
      var ro = new ResizeObserver(function () {
        applyGeometry(computeMetrics());
        scheduleTouchAudit(120);
      });
      ro.observe(els.wbBar);
    }

    host.addEventListener('click', function (e) {
      var t = e.target.closest('button');
      if (!t) return;

      if (t.hasAttribute('data-vp')) {
        var prevVp = computeMetrics();
        model.viewport = t.getAttribute('data-vp');
        handleViewportOrScaleChange(prevVp);
        return;
      }
      if (t.hasAttribute('data-theme-val')) {
        model.theme = t.getAttribute('data-theme-val');
        syncToolbar();
        applyGeometry(computeMetrics());
        scheduleTouchAudit(120);
        return;
      }
      if (t.hasAttribute('data-size')) {
        var prevSz = computeMetrics();
        model.sizeLevel = Number(t.getAttribute('data-size'));
        handleViewportOrScaleChange(prevSz);
        return;
      }
      if (t.hasAttribute('data-state')) {
        model.pageState = t.getAttribute('data-state');
        renderAll({ animate: true });
        return;
      }
      if (t.getAttribute('data-role') === 'touch-btn') {
        model.touchAudit = !model.touchAudit;
        syncToolbar();
        applyGeometry(computeMetrics());
        scheduleTouchAudit(60);
        return;
      }
      if (t.getAttribute('data-role') === 'fit-btn') {
        model.fitMode = model.fitMode === 'fit' ? 'actual' : 'fit';
        syncToolbar();
        applyGeometry(computeMetrics());
        scheduleTouchAudit(300);
        return;
      }
      if (t.hasAttribute('data-tab')) {
        switchTab(t.getAttribute('data-tab'));
        return;
      }

      var action = t.getAttribute('data-action');
      if (action === 'toggle-play') {
        if (!model.playing && model.durationSec > 0 && model.progressSec >= model.durationSec) {
          model.progressSec = 0;
        }
        model.playing = !model.playing;
        var mPlay = computeMetrics();
        syncChromeState(mPlay);
        syncPlayerState(mPlay);
        notifyPlaybackChange(mPlay);
      } else if (action === 'seek-back') {
        model.progressSec = Math.max(0, model.progressSec - 15);
        showToast('已后退 15 秒');
        var mBack = computeMetrics();
        syncChromeState(mBack);
        syncPlayerState(mBack);
        notifyPlaybackChange(mBack);
      } else if (action === 'seek-fwd') {
        model.progressSec = Math.min(model.durationSec, model.progressSec + 30);
        // 到达单集结尾自动结束播放，确保底栏、播放页与列表状态一致
        if (model.durationSec > 0 && model.progressSec >= model.durationSec) {
          model.playing = false;
          showToast('当前单集已播完');
        } else {
          showToast('已前进 30 秒');
        }
        var mFwd = computeMetrics();
        syncChromeState(mFwd);
        syncPlayerState(mFwd);
        notifyPlaybackChange(mFwd);
      } else if (action === 'open-queue') {
        if (typeof config.onOpenQueue === 'function') {
          config.onOpenQueue(makeContext());
        } else {
          showToast('当前播放列表有 ' + model.queueSize + ' 集');
        }
      } else if (action === 'expand-player') {
        togglePlayerExpanded(true);
      } else if (action === 'collapse-player') {
        togglePlayerExpanded(false);
      }
    });

    var resizeTimer = null;
    window.addEventListener('resize', function () {
      clearTimeout(resizeTimer);
      resizeTimer = setTimeout(function () {
        applyGeometry(computeMetrics());
        scheduleTouchAudit(120);
      }, 60);
    });

    renderAll();

    return {
      model: model,
      rerender: renderAll,
      toast: showToast,
    };
  }

  global.XyzCarKit = {
    mount: mount,
    CHROME_SCALES: CHROME_SCALES,
    SIZE_SCALES: SIZE_SCALES,
    SIZE_LABELS: SIZE_LABELS,
    VIEWPORTS: VIEWPORTS,
    formatTime: formatTime,
    esc: esc,
    safeColor: safeColor,
    hexToRgba: hexToRgba,
  };
})(window);
