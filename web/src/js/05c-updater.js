/* ================= 05c. GitHub Release 版本更新检测、后台下载与安装引导 ================= */
const updaterUi = {
  bootChecked: false,
  checking: false,
  downloading: false,
  backgroundMode: false,
  percent: 0,
  readBytes: 0,
  totalBytes: 0,
  stageText: '',
  localVersion: APP_VERSION,
  remoteVersion: '',
  readyVersion: '',
  downloadUrl: '',
  htmlUrl: 'https://github.com/pixelpiano0/huikebiao/releases/latest',
  notes: '',
  sizeBytes: 0,
  errorMsg: '',
  fromBgNotice: false,
  modalMode: '' // '', 'available', 'downloading', 'ready', 'error'
};

function syncUpdaterStateFromNative() {
  if (!window.Android || !window.Android.getUpdateSnapshot) return;
  try {
    const raw = window.Android.getUpdateSnapshot();
    if (!raw) return;
    const snap = JSON.parse(raw);
    if (snap.localVersion) updaterUi.localVersion = snap.localVersion;
    updaterUi.downloading = !!snap.downloading;
    updaterUi.backgroundMode = !!snap.backgroundMode;
    if (typeof snap.percent === 'number') updaterUi.percent = snap.percent;
    if (snap.downloadingVersion) updaterUi.remoteVersion = snap.downloadingVersion;
    updaterUi.readyVersion = snap.readyVersion || '';
    if (updaterUi.readyVersion) {
      updaterUi.remoteVersion = updaterUi.readyVersion;
      if (snap.readyNotes) updaterUi.notes = snap.readyNotes;
      if (snap.readyHtmlUrl) updaterUi.htmlUrl = snap.readyHtmlUrl;
      if (snap.readySize) updaterUi.sizeBytes = snap.readySize;
    }
  } catch (e) {}
}

function formatBytesKb(bytes) {
  const b = Number(bytes) || 0;
  if (b <= 0) return '';
  if (b < 1024 * 1024) return Math.max(1, Math.round(b / 1024)) + ' KB';
  return (b / (1024 * 1024)).toFixed(2) + ' MB';
}

function formatInlineMd(escapedLine) {
  return escapedLine
    .replace(/\*\*([^*]+)\*\*/g, '<b>$1</b>')
    .replace(/`([^`]+)`/g, '<code>$1</code>');
}

function formatUpdateNotesHtml(notes) {
  const raw = String(notes || '').trim();
  if (!raw) {
    return '<div class="upd-note-line">包含功能优化与稳定性改进，覆盖安装后原有课表、任务与自动打卡配置均完整保留。</div>';
  }
  const lines = raw.split(/\r?\n/);
  const out = [];
  lines.forEach(line => {
    const s = line.trim();
    if (!s) return;
    if (/^#{1,3}\s*(绘课表|本次更新内容)/.test(s)) return;
    if (/^#{1,4}\s+/.test(s)) {
      const h = formatInlineMd(esc(s.replace(/^#{1,4}\s+/, '')));
      out.push(`<div class="upd-note-sec">${h}</div>`);
      return;
    }
    if (/^>\s*/.test(s)) {
      const q = formatInlineMd(esc(s.replace(/^>\s*/, '')));
      out.push(`<div class="upd-note-tip">${q}</div>`);
      return;
    }
    if (/^[-*]\s+/.test(s)) {
      const li = formatInlineMd(esc(s.replace(/^[-*]\s+/, '')));
      out.push(`<div class="upd-note-sub">· ${li}</div>`);
      return;
    }
    if (/^\d+\.\s+/.test(s)) {
      const num = formatInlineMd(esc(s));
      out.push(`<div class="upd-note-line">${num}</div>`);
      return;
    }
    out.push(`<div class="upd-note-line">${formatInlineMd(esc(s))}</div>`);
  });
  return out.length ? out.join('') : `<div class="upd-note-line">${esc(raw)}</div>`;
}

function renderSettingsUpdateEntryHtml() {
  syncUpdaterStateFromNative();
  let pill = `<span class="status-tag locked">当前 v${esc(updaterUi.localVersion || APP_VERSION)}</span>`;
  let sub = '点击检查 GitHub 是否有新版安装包发布';

  if (updaterUi.readyVersion) {
    pill = `<span class="status-tag ok">v${esc(updaterUi.readyVersion)} 已就绪</span>`;
    sub = `新版本 v${esc(updaterUi.readyVersion)} 已下载完成，点此直接覆盖安装`;
  } else if (updaterUi.downloading) {
    pill = `<span class="status-tag warn">下载中 ${updaterUi.percent || 0}%</span>`;
    sub = `正在后台下载 v${esc(updaterUi.remoteVersion)}（${updaterUi.percent || 0}%），点此查看下载进度`;
  } else if (updaterUi.checking) {
    pill = `<span class="status-tag locked">检查中…</span>`;
    sub = '正在连接 GitHub 查询最新版本…';
  } else if (updaterUi.remoteVersion && compareSemverJs(updaterUi.remoteVersion, updaterUi.localVersion || APP_VERSION) > 0) {
    pill = `<span class="status-tag warn">发现 v${esc(updaterUi.remoteVersion)}</span>`;
    sub = `检测到新版本 v${esc(updaterUi.remoteVersion)}，点此查看更新内容并下载`;
  }

  return `<div class="list" style="margin:-2px 0 12px">
    <button type="button" class="list-item" id="btn-check-update">
      <div class="li-main">
        <div class="li-title" style="display:flex;align-items:center;gap:7px;flex-wrap:wrap">
          <span>检查版本更新</span>${pill}
        </div>
        <div class="li-sub" id="upd-settings-sub">${sub}</div>
      </div>
      <span class="li-arrow">›</span>
    </button>
  </div>`;
}

function compareSemverJs(a, b) {
  const norm = v => String(v || '0').trim().replace(/^[vV]/, '').split(/[-+]/)[0].split('.').map(x => parseInt(x, 10) || 0);
  const pa = norm(a), pb = norm(b);
  const len = Math.max(pa.length, pb.length);
  for (let i = 0; i < len; i++) {
    const na = pa[i] || 0, nb = pb[i] || 0;
    if (na !== nb) return na > nb ? 1 : -1;
  }
  return 0;
}

function triggerStartupUpdateCheck() {
  if (updaterUi.bootChecked) return;
  const loginMask = $('#startupLoginMask');
  if (loginMask && loginMask.classList.contains('show')) return;
  updaterUi.bootChecked = true;
  if (window.Android && window.Android.checkAppUpdate) {
    setTimeout(() => {
      try { window.Android.checkAppUpdate(false); } catch (e) {}
    }, 360);
  }
}

function triggerManualUpdateCheck() {
  syncUpdaterStateFromNative();
  if (updaterUi.downloading) {
    updaterUi.backgroundMode = false;
    if (window.Android && window.Android.setUpdateBackgroundMode) {
      window.Android.setUpdateBackgroundMode(false);
    }
    openUpdateModal('downloading');
    return;
  }
  if (updaterUi.checking) {
    toast('正在检查最新版本，请稍候…');
    return;
  }
  updaterUi.checking = true;
  if (state.tab === 'settings') renderSettings();

  if (window.Android && window.Android.checkAppUpdate) {
    toast('正在检查 GitHub 最新版本…', 1600);
    window.Android.checkAppUpdate(true);
    return;
  }

  // 纯网页预览模式兜底检查
  fetch('https://api.github.com/repos/pixelpiano0/huikebiao/releases/latest')
    .then(r => { if (!r.ok) throw new Error('HTTP ' + r.status); return r.json(); })
    .then(obj => {
      updaterUi.checking = false;
      const remoteVer = String(obj.tag_name || '').replace(/^[vV]/, '');
      if (remoteVer && compareSemverJs(remoteVer, APP_VERSION) > 0) {
        const asset = (obj.assets || []).find(a => /\.apk$/i.test(a.name || ''));
        updaterUi.remoteVersion = remoteVer;
        updaterUi.downloadUrl = (asset && asset.browser_download_url) || '';
        updaterUi.sizeBytes = (asset && asset.size) || 0;
        updaterUi.htmlUrl = obj.html_url || updaterUi.htmlUrl;
        updaterUi.notes = obj.body || '';
        if (state.tab === 'settings') renderSettings();
        openUpdateModal('available');
      } else {
        if (state.tab === 'settings') renderSettings();
        toast(`当前 v${APP_VERSION} 已是最新版本`);
      }
    })
    .catch(() => {
      updaterUi.checking = false;
      if (state.tab === 'settings') renderSettings();
      toast('无法连接 GitHub 更新服务器，请检查网络后重试');
    });
}

function closeUpdateModal() {
  updaterUi.modalMode = '';
  const mask = $('#updMask');
  if (mask) mask.classList.remove('show');
}

function openExternalReleaseUrl(url) {
  const target = url || updaterUi.downloadUrl || updaterUi.htmlUrl || 'https://github.com/pixelpiano0/huikebiao/releases/latest';
  if (window.Android && window.Android.openExternalUrl) {
    window.Android.openExternalUrl(target);
  } else {
    window.open(target, '_blank');
  }
}

function openUpdateModal(mode) {
  const mask = $('#updMask');
  const modal = $('#updModal');
  if (!mask || !modal) return;
  updaterUi.modalMode = mode;

  const ver = updaterUi.readyVersion || updaterUi.remoteVersion || APP_VERSION;
  const sizeTxt = formatBytesKb(updaterUi.sizeBytes);

  if (mode === 'available') {
    modal.innerHTML = `
      <div class="upd-head">
        <div class="upd-icon">
          <svg viewBox="0 0 24 24"><path d="M12 3v12m0 0l-4-4m4 4l4-4"/><path d="M4 17v2a2 2 0 002 2h12a2 2 0 002-2v-2"/></svg>
        </div>
        <div class="upd-title">发现新版本 v${esc(ver)}</div>
        <div class="upd-sub">当前版本 v${esc(updaterUi.localVersion || APP_VERSION)}${sizeTxt ? ' · 安装包 ' + esc(sizeTxt) : ''}</div>
      </div>
      <div class="upd-notes">${formatUpdateNotesHtml(updaterUi.notes)}</div>
      <div class="upd-acts">
        <button type="button" class="btn" id="upd-btn-ignore">暂不更新</button>
        <button type="button" class="btn primary" id="upd-btn-start">立即更新</button>
      </div>
      <button type="button" class="upd-link" id="upd-btn-browser">直连较慢时将自动切换加速通道 · 也可点此用浏览器下载</button>
    `;
  } else if (mode === 'downloading') {
    const pct = Math.max(0, Math.min(100, updaterUi.percent || 0));
    const stage = updaterUi.stageText || '正在连接下载通道…';
    modal.innerHTML = `
      <div class="upd-head">
        <div class="upd-icon">
          <svg viewBox="0 0 24 24"><path d="M12 3v12m0 0l-4-4m4 4l4-4"/><path d="M4 17v2a2 2 0 002 2h12a2 2 0 002-2v-2"/></svg>
        </div>
        <div class="upd-title">正在下载 v${esc(ver)}</div>
        <div class="upd-sub" id="upd-prog-stage">${esc(stage)}</div>
      </div>
      <div class="upd-prog-wrap">
        <div class="upd-prog-track"><i id="upd-prog-bar" style="width:${pct}%"></i></div>
        <div class="upd-prog-meta">
          <span id="upd-prog-bytes">${updaterUi.readBytes > 0 ? esc(formatBytesKb(updaterUi.readBytes) + (updaterUi.totalBytes > 0 ? ' / ' + formatBytesKb(updaterUi.totalBytes) : '')) : '准备中'}</span>
          <b id="upd-prog-pct">${pct}%</b>
        </div>
      </div>
      <div class="upd-hint">若下载较慢，可点「后台下载」先看课表；后台下载完成后会在下次打开应用时提醒你一键安装。</div>
      <div class="upd-acts">
        <button type="button" class="btn" id="upd-btn-cancel">取消下载</button>
        <button type="button" class="btn primary" id="upd-btn-bg">后台下载</button>
      </div>
    `;
  } else if (mode === 'ready') {
    const title = updaterUi.fromBgNotice
      ? `新版本 v${esc(ver)} 已下载完成`
      : `v${esc(ver)} 下载完成，准备安装`;
    const sub = updaterUi.fromBgNotice
      ? '后台已下载并校验通过，无需消耗流量即可直接安装更新'
      : '安装包签名校验通过 · 覆盖安装后课表、任务与打卡配置完整保留';
    modal.innerHTML = `
      <div class="upd-head">
        <div class="upd-icon ok">
          <svg viewBox="0 0 24 24"><path d="M20 6L9 17l-5-5"/></svg>
        </div>
        <div class="upd-title">${title}</div>
        <div class="upd-sub">${sub}</div>
      </div>
      <div class="upd-notes" style="max-height:24vh">${formatUpdateNotesHtml(updaterUi.notes)}</div>
      <div class="upd-hint">若系统安装窗口未自动弹出，或刚开启「允许安装未知应用」权限，请点下方按钮手动安装。</div>
      <div class="upd-acts">
        <button type="button" class="btn" id="upd-btn-later">暂不安装</button>
        <button type="button" class="btn primary" id="upd-btn-install">${updaterUi.fromBgNotice ? '立即安装更新' : '手动点击安装'}</button>
      </div>
    `;
  } else if (mode === 'error') {
    modal.innerHTML = `
      <div class="upd-head">
        <div class="upd-icon err">
          <svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="9"/><path d="M12 8v4.5M12 16h.01"/></svg>
        </div>
        <div class="upd-title">更新包下载未完成</div>
        <div class="upd-sub">${esc(updaterUi.errorMsg || '网络连接超时，请检查网络后重试或改用浏览器下载')}</div>
      </div>
      <div class="upd-acts">
        <button type="button" class="btn" id="upd-btn-ignore">暂不更新</button>
        <button type="button" class="btn" id="upd-btn-browser-btn">浏览器下载</button>
        <button type="button" class="btn primary" id="upd-btn-retry">重试下载</button>
      </div>
    `;
  }

  mask.classList.add('show');
}

function startNativeOrWebUpdateDownload() {
  if (!window.Android || !window.Android.startAppUpdateDownload) {
    openExternalReleaseUrl(updaterUi.downloadUrl || updaterUi.htmlUrl);
    closeUpdateModal();
    return;
  }
  updaterUi.downloading = true;
  updaterUi.backgroundMode = false;
  updaterUi.percent = 0;
  updaterUi.readBytes = 0;
  updaterUi.totalBytes = updaterUi.sizeBytes || 0;
  updaterUi.stageText = '正在连接下载通道…';
  openUpdateModal('downloading');
  window.Android.startAppUpdateDownload(
    updaterUi.remoteVersion,
    updaterUi.downloadUrl || '',
    updaterUi.htmlUrl || '',
    updaterUi.notes || ''
  );
  if (state.tab === 'settings') renderSettings();
}

window.__onAppUpdateEvent = function (raw) {
  let ev;
  try { ev = typeof raw === 'string' ? JSON.parse(raw) : raw; } catch (e) { return; }
  if (!ev || !ev.event) return;

  if (ev.event === 'check_result') {
    updaterUi.checking = false;
    if (ev.localVersion) updaterUi.localVersion = ev.localVersion;

    if (ev.status === 'up_to_date') {
      if (state.tab === 'settings') renderSettings();
      if (ev.manual) toast(`当前 v${updaterUi.localVersion} 已是最新版本`);
      return;
    }
    if (ev.status === 'check_error') {
      if (state.tab === 'settings') renderSettings();
      if (ev.manual) toast(ev.msg || '无法连接更新服务器，请检查网络后重试', 2600);
      return;
    }
    if (ev.status === 'downloading') {
      updaterUi.downloading = true;
      updaterUi.remoteVersion = ev.remoteVersion || updaterUi.remoteVersion;
      updaterUi.percent = ev.percent || 0;
      if (ev.notes) updaterUi.notes = ev.notes;
      if (ev.htmlUrl) updaterUi.htmlUrl = ev.htmlUrl;
      if (ev.downloadUrl) updaterUi.downloadUrl = ev.downloadUrl;
      if (state.tab === 'settings') renderSettings();
      openUpdateModal('downloading');
      return;
    }
    if (ev.status === 'ready_to_install') {
      updaterUi.downloading = false;
      updaterUi.readyVersion = ev.remoteVersion || updaterUi.readyVersion;
      updaterUi.remoteVersion = updaterUi.readyVersion;
      if (ev.notes !== undefined) updaterUi.notes = ev.notes || '';
      if (ev.htmlUrl) updaterUi.htmlUrl = ev.htmlUrl;
      if (ev.sizeBytes) updaterUi.sizeBytes = ev.sizeBytes;
      updaterUi.fromBgNotice = !!ev.fromBgNotice;
      if (state.tab === 'settings') renderSettings();
      openUpdateModal('ready');
      return;
    }
    if (ev.status === 'available') {
      updaterUi.remoteVersion = ev.remoteVersion || '';
      updaterUi.downloadUrl = ev.downloadUrl || '';
      updaterUi.htmlUrl = ev.htmlUrl || updaterUi.htmlUrl;
      updaterUi.notes = ev.notes || '';
      updaterUi.sizeBytes = ev.sizeBytes || 0;
      if (state.tab === 'settings') renderSettings();
      openUpdateModal('available');
      return;
    }
  }

  if (ev.event === 'download_progress') {
    updaterUi.downloading = true;
    updaterUi.percent = typeof ev.percent === 'number' ? ev.percent : updaterUi.percent;
    updaterUi.readBytes = ev.readBytes || 0;
    updaterUi.totalBytes = ev.totalBytes || updaterUi.sizeBytes || 0;
    updaterUi.stageText = ev.stage || updaterUi.stageText;

    if (updaterUi.modalMode === 'downloading') {
      const bar = $('#upd-prog-bar');
      const pctEl = $('#upd-prog-pct');
      const stgEl = $('#upd-prog-stage');
      const bytEl = $('#upd-prog-bytes');
      if (bar) bar.style.width = Math.max(0, Math.min(100, updaterUi.percent)) + '%';
      if (pctEl) pctEl.textContent = updaterUi.percent + '%';
      if (stgEl && updaterUi.stageText) stgEl.textContent = updaterUi.stageText;
      if (bytEl && updaterUi.readBytes > 0) {
        bytEl.textContent = formatBytesKb(updaterUi.readBytes)
          + (updaterUi.totalBytes > 0 ? ' / ' + formatBytesKb(updaterUi.totalBytes) : '');
      }
    }
    if (state.tab === 'settings') {
      const subEl = $('#upd-settings-sub');
      if (subEl) {
        subEl.textContent = `正在后台下载 v${updaterUi.remoteVersion}（${updaterUi.percent}%），点此查看下载进度`;
      }
    }
    return;
  }

  if (ev.event === 'download_done') {
    updaterUi.downloading = false;
    updaterUi.percent = 100;
    updaterUi.readyVersion = ev.remoteVersion || updaterUi.remoteVersion;
    updaterUi.remoteVersion = updaterUi.readyVersion;
    if (ev.sizeBytes) updaterUi.sizeBytes = ev.sizeBytes;
    if (state.tab === 'settings') renderSettings();

    if (ev.wasBackground) {
      toast(`v${updaterUi.readyVersion} 已后台下载完成，下次打开将提示安装（也可在设置直接安装）`, 3200);
    } else {
      updaterUi.fromBgNotice = false;
      openUpdateModal('ready');
      if (window.Android && window.Android.installReadyUpdate) {
        window.Android.installReadyUpdate();
      }
    }
    return;
  }

  if (ev.event === 'download_error') {
    const wasBg = updaterUi.backgroundMode;
    updaterUi.downloading = false;
    updaterUi.backgroundMode = false;
    updaterUi.errorMsg = ev.msg || '下载失败，请检查网络后重试';
    if (state.tab === 'settings') renderSettings();
    if (wasBg) {
      toast('后台更新包下载未成功，可在「设置 → 检查版本更新」重试', 3000);
    } else {
      openUpdateModal('error');
    }
  }
};
