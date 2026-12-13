/* ================= 05b. 平安打卡与统一认证模块 ================= */
const checkinUi = {
  busy: false,
  querying: false,
  progressText: '',
  queriedOnce: false,
  state: {
    loggedIn: false,
    accountLabel: '',
    authSource: '',
    phone: '',
    refreshExp: 0,
    refreshExpStr: '',
    tgcReady: false,
    authExpired: false,
    auto: true,
    recheck: true,
    heartbeat: false,
    exitWarn: false,
    batteryWhitelisted: true,
    exactAlarmAllowed: true,
    inWindow: false,
    nextSlotStr: '21:05',
    lastOk: false,
    lastMsg: '',
    lastErrCode: '',
    lastErrMsg: '',
    lastTimeStr: '',
    roomName: '',
    lastDist: -1,
    records: [],
    logs: []
  }
};

function scrubCheckinText(str) {
  if (!str) return '';
  return String(str)
    .replace(/eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]*/g, '[令牌已省略]')
    .trim();
}

function parseCheckinError(rawMsg, errCode, errMsg) {
  let code = (errCode || '').trim();
  let detail = scrubCheckinText(errMsg || '');
  const s = scrubCheckinText(rawMsg || '');
  const combined = (detail + ' ' + s).toLowerCase();

  // 自动修正旧版曾误标为 NET_ERR 的 OAuth 401 invalid_token 过期记录，并替换为清晰中文提示
  if (combined.indexOf('invalid_token') >= 0
      || combined.indexOf('invalid refresh token') >= 0
      || combined.indexOf('http 401') >= 0) {
    code = '401';
    if (detail.indexOf('{"error"') >= 0 || detail.indexOf('OAuth 接口 HTTP 401') >= 0 || !detail) {
      detail = '7天登录刷新令牌已到期（HTTP 401），请点击下方「重新认证」登录一次即可恢复跨周自动续签';
    }
  }

  if (!code || !detail) {
    // 兼容解析旧格式：打卡未确认成功（code=400 未到签到时间！）或 打卡未成功（code=400 ...）
    const m = s.match(/code=([^\s）)]+)\s*([^）)]*)/i);
    if (m) {
      if (!code) code = m[1].trim();
      if (!detail) detail = (m[2] || '').trim();
    } else if (s.indexOf('HTTP ') >= 0) {
      const mh = s.match(/HTTP\s+(\d+)/i);
      if (mh && !code) code = mh[1] === '401' ? '401' : ('HTTP ' + mh[1]);
      if (!detail) detail = s;
    } else {
      if (!code) code = (s.indexOf('失效') >= 0 || s.indexOf('到期') >= 0 || s.indexOf('登录') >= 0) ? '401' : 'ERR';
      if (!detail) detail = s || '未知错误';
    }
  }
  return { code: code || 'ERR', detail: detail || '服务端未返回详细提示' };
}

function openCheckinErrorModal(opts) {
  const mask = $('#ckErrMask');
  const box = $('#ckErrModal');
  if (!mask || !box) return;
  const parsed = parseCheckinError(opts.rawMsg, opts.errCode, opts.errMsg);
  const s = checkinUi.state;
  const isAuthErr = !!(opts.needLogin
    || parsed.code === '401'
    || /失效|到期|重新认证|重新登录|invalid_token/i.test(parsed.detail));
  let note = '';
  if (parsed.detail.indexOf('未到') >= 0 || parsed.detail.indexOf('签到时间') >= 0) {
    note = '说明：学校平安打卡仅在每晚 21:00–22:30 开放提交。'
      + (s.auto ? '您已开启每日自动打卡，届时系统将自动为您完成打卡。' : '建议开启下方「每日定时自动打卡」，届时自动完成。');
  } else if (isAuthErr) {
    note = '说明：学工平台单张刷新令牌硬有效期为 7 天。点击「重新认证」登录一次后，新版会自动保存并保活统一认证根会话（CAS TGC），在到期前自动免密换发新 7 天令牌。';
  }

  box.innerHTML = `
    <div class="ck-m-head">
      <div class="ck-m-icon">!</div>
      <div>
        <div class="ck-m-title">打卡未成功</div>
        ${opts.timeStr ? `<div class="ck-m-time">发生时间：${esc(opts.timeStr)}</div>` : ''}
      </div>
    </div>
    <div class="ck-m-box">
      <div class="ck-m-row">
        <span class="ck-m-label">系统错误代号</span>
        <span class="ck-m-code">${esc(parsed.code)}</span>
      </div>
      <div class="ck-m-label">系统错误提示</div>
      <div class="ck-m-msg">${esc(parsed.detail)}</div>
    </div>
    ${note ? `<div class="ck-m-note">${esc(note)}</div>` : ''}
    <div class="sheet-actions" style="margin-top:10px">
      ${isAuthErr
        ? `<button class="btn" id="ckm-close">稍后</button><button class="btn primary" id="ckm-reauth">重新认证</button>`
        : `<button class="btn primary" id="ckm-close">知道了</button>`}
    </div>`;

  mask.classList.add('show');
  const btnClose = $('#ckm-close');
  if (btnClose) btnClose.onclick = closeCheckinErrorModal;
  const btnAuth = $('#ckm-reauth');
  if (btnAuth) {
    btnAuth.onclick = () => {
      closeCheckinErrorModal();
      if (window.Android && window.Android.openUnifiedAuth) {
        window.Android.openUnifiedAuth(data.courses.length === 0);
      }
    };
  }
}

function closeCheckinErrorModal() {
  const mask = $('#ckErrMask');
  if (mask) mask.classList.remove('show');
}

function syncCheckinStateFromNative() {
  if (typeof window.Android === 'undefined' || !window.Android.getCheckinState) return;
  try {
    const raw = window.Android.getCheckinState();
    if (raw) Object.assign(checkinUi.state, JSON.parse(raw));
  } catch (e) {
    jsDiag('读取打卡状态失败: ' + e);
  }
}

function isSignedTodayFromMsg(msg) {
  if (!msg) return false;
  return msg.indexOf('今日已打卡') >= 0 || msg.indexOf('打卡成功') >= 0 || msg.indexOf('复核通过') >= 0;
}

function renderCheckin() {
  syncCheckinStateFromNative();
  const isApp = typeof window.Android !== 'undefined' && !!window.Android.getCheckinState;
  const s = checkinUi.state;
  const todayStr = ymd(new Date());
  const lastIsToday = s.lastTimeStr && s.lastTimeStr.slice(0, 5) === todayStr.slice(5);
  const signedToday = s.loggedIn && lastIsToday && s.lastOk && isSignedTodayFromMsg(s.lastMsg);
  const hasTodayFail = s.loggedIn && !checkinUi.busy && !signedToday && lastIsToday && !s.lastOk && !!s.lastMsg;

  let heroCls = '';
  let badgeTxt = s.auto ? '自动打卡：开启' : '自动打卡：已关';
  let mainTitle = '';
  let subTitle = '';

  if (!isApp) {
    heroCls = '';
    badgeTxt = '网页预览模式';
    mainTitle = '平安打卡 · 绘课表合一版';
    subTitle = '在手机安装 APK 后，可与门户课表共享统一身份认证并每晚自动打卡';
  } else if (!s.loggedIn) {
    heroCls = 'hero-warn';
    badgeTxt = '待绑定账号';
    mainTitle = '尚未绑定统一身份认证';
    subTitle = '登录一次即可同时打通「课表导入」与「平安打卡永久自动续期」';
  } else if (s.authExpired) {
    heroCls = 'hero-warn';
    badgeTxt = '凭证已到期';
    mainTitle = '登录刷新凭证已满 7 天到期';
    subTitle = '请点击下方「重新认证 / 切换学工账号」登录一次，即可激活新版跨周自动换票续签';
  } else if (checkinUi.busy) {
    heroCls = '';
    mainTitle = '正在执行打卡…';
    subTitle = checkinUi.progressText || '正在连接学工平台（查重 → 拉取宿舍详情 → 提交核验）';
  } else if (signedToday) {
    heroCls = 'hero-ok';
    mainTitle = '✓ ' + s.lastMsg;
    subTitle = (s.roomName ? ('宿舍：' + s.roomName + ' · ') : '')
      + (s.lastDist > 0 ? ('距登记点 ' + s.lastDist + 'm · ') : '')
      + '今日后续自动班次将静默跳过';
  } else {
    heroCls = '';
    mainTitle = checkinUi.querying ? '正在查询今日打卡状态…' : (hasTodayFail ? '上次打卡未成功' : '今日待打卡');
    subTitle = s.auto
      ? ('下次自动唤醒：' + (s.nextSlotStr || '今晚 21:05') + '（窗口 21:00–22:30 五班次兜底）')
      : '自动打卡开关已关闭，可点击下方按钮手动打卡';
  }

  let html = `<div class="hero ${heroCls}">
    <div class="h-day">
      <span>${todayStr} · ${s.inWindow ? '当前处于打卡窗口期' : '夜间窗口 21:00–22:30'}</span>
      <span class="ck-pill">${esc(badgeTxt)}</span>
    </div>
    <div class="h-main">${esc(mainTitle)}</div>
    <div class="h-sub">${esc(subTitle)}</div>
    ${hasTodayFail ? `<div><button class="ck-err-link" id="ck-hero-err">查看错误原因（代号 ${esc(parseCheckinError(s.lastMsg, s.lastErrCode, s.lastErrMsg).code)}）›</button></div>` : ''}
    <div class="hero-acts">
      ${(isApp && (!s.loggedIn || s.authExpired))
        ? `<button class="hero-btn" id="ck-auth-unified">${!s.loggedIn ? '统一身份认证登录' : '立即重新认证'}</button>`
        : `<button class="hero-btn" id="ck-run-now" ${checkinUi.busy ? 'disabled' : ''}>
            ${checkinUi.busy ? '执行中…' : (signedToday ? '重新核验打卡' : '立即打卡')}
          </button>`}
      <button class="hero-btn ghost" id="ck-query-now" ${(checkinUi.busy || checkinUi.querying) ? 'disabled' : ''}>
        ${checkinUi.querying ? '刷新中…' : '刷新状态'}
      </button>
    </div>
  </div>`;

  // 1) 统一身份认证卡片
  html += `<div class="section-label">统一身份认证（与课表共用账号）</div>
  <div class="list">`;
  if (!s.loggedIn) {
    html += `
    <button class="list-item" id="ck-auth-unified">
      <div class="li-main">
        <div class="li-title" style="color:var(--accent);font-weight:600">学校统一身份认证登录（推荐）</div>
        <div class="li-sub">支持学号密码 / 短信动态码，登录一次同时激活课表同步与平安打卡无感续期</div>
      </div>
      <span class="li-arrow">›</span>
    </button>
    <button class="list-item" id="ck-auth-reuse">
      <div class="li-main">
        <div class="li-title">一键复用课表已有登录态</div>
        <div class="li-sub">若近期刚导入过课表且 CAS 会话未过期，免输密码直接开通打卡</div>
      </div>
      <span class="li-arrow">›</span>
    </button>
    <button class="list-item" id="ck-auth-sms">
      <div class="li-main">
        <div class="li-title">手机号 + 短信验证码快捷直连</div>
        <div class="li-sub">页内直接收发官方 CAS 短信码，成功后同步免密打通门户课表</div>
      </div>
      <span class="li-arrow">›</span>
    </button>`;
  } else {
    const authTagCls = s.authExpired ? 'warn' : 'ok';
    const authTagTxt = s.authExpired ? '凭证已到期 · 需重新认证' : (s.tgcReady ? '跨周自动续签生效中' : '令牌有效期内');
    const expHint = s.authExpired
      ? '旧版 7 天令牌已到期，请点击下方「重新认证」激活 CAS 跨周免密自动换票'
      : ((s.refreshExpStr ? ('当前令牌有效至 ' + esc(s.refreshExpStr)) : '每次打卡前自动校验刷新令牌')
        + (s.tgcReady ? ' · 到期前自动用统一认证会话换新 7 天票' : ' · 建议点下方重新认证一次以启用跨周自动换票')
        + (s.roomName ? (' · 宿舍：' + esc(s.roomName)) : ''));
    html += `
    <div class="list-item">
      <div class="li-main">
        <div class="li-title" style="display:flex;align-items:center;gap:6px;flex-wrap:wrap">
          <span>${esc(s.accountLabel || '统一身份认证已绑定')}</span>
          <span class="status-tag ${authTagCls}">${authTagTxt}</span>
        </div>
        <div class="li-sub">${expHint}</div>
      </div>
    </div>
    <button class="list-item" id="ck-auth-unified">
      <div class="li-main">
        <div class="li-title">重新认证 / 切换学工账号</div>
        <div class="li-sub">令牌异常或更换账号时重新走一次统一身份认证</div>
      </div>
      <span class="li-arrow">›</span>
    </button>
    <button class="list-item" id="ck-auth-sms">
      <div class="li-main">
        <div class="li-title">使用手机短信验证码更新凭证</div>
        <div class="li-sub">免开网页快速换发新令牌</div>
      </div>
      <span class="li-arrow">›</span>
    </button>
    <button class="list-item" id="ck-auth-logout">
      <div class="li-main">
        <div class="li-title" style="color:var(--danger)">解除平安打卡账号绑定</div>
        <div class="li-sub">清除本地打卡令牌并取消夜间定时闹钟（不影响已有课表）</div>
      </div>
    </button>`;
  }
  html += `</div>`;

  // 2) 自动打卡调度策略
  html += `<div class="section-label">夜间自动打卡调度</div>
  <div class="list">
    <button class="list-item" data-ck-toggle="auto">
      <div class="li-main">
        <div class="li-title">每日定时自动打卡</div>
        <div class="li-sub">21:05 / 21:25 / 21:45 / 22:05 / 22:25 五班次错峰唤醒（持唤醒锁防断网）；基于登记宿舍两级随机现算坐标，已打卡静默跳过</div>
      </div>
      <span class="switch ${s.auto ? 'on' : ''}"></span>
    </button>
    <button class="list-item" data-ck-toggle="recheck">
      <div class="li-main">
        <div class="li-title">22:35 窗口结束后终局复核</div>
        <div class="li-sub">窗口关闭后只查不交，向状态栏推送当日最终打卡确认结果</div>
      </div>
      <span class="switch ${s.recheck ? 'on' : ''}"></span>
    </button>
  </div>`;

  // 3) 后台免杀与可选心跳增强
  html += `<div class="section-label">后台存活保障与免杀设置</div>
  <div class="list">
    <button class="list-item" id="ck-battery">
      <div class="li-main">
        <div class="li-title" style="display:flex;align-items:center;gap:6px;flex-wrap:wrap">
          <span>电池优化白名单</span>
          <span class="status-tag ${s.batteryWhitelisted ? 'ok' : 'warn'}">${s.batteryWhitelisted ? '已开启（无限制）' : '未开启 · 点击授权'}</span>
        </div>
        <div class="li-sub">作用：手机息屏进入深度休眠（Doze）后，系统默认会冻结后台联网，导致夜间闹钟虽能唤醒应用却发不出打卡请求。开启白名单仅在闹钟触发的数秒内放行联网，平时不常驻后台、不增加日常耗电。</div>
      </div>
      <span class="switch ${s.batteryWhitelisted ? 'on' : ''}"></span>
    </button>
    <button class="list-item" id="ck-app-settings">
      <div class="li-main">
        <div class="li-title" style="display:flex;align-items:center;gap:6px;flex-wrap:wrap">
          <span>系统自启动与后台权限</span>
          <span class="status-tag ${s.exactAlarmAllowed ? 'ok' : 'warn'}">${s.exactAlarmAllowed ? '精确闹钟就绪' : '已自动启用闹钟兜底'}</span>
        </div>
        <div class="li-sub">国产系统建议点此进入「耗电管理 / 自启动」允许自启动，划掉卡片也能准点唤醒</div>
      </div>
      <span class="li-arrow">›</span>
    </button>
    <button class="list-item" data-ck-toggle="heartbeat">
      <div class="li-main">
        <div class="li-title">后台 15 分钟诊断心跳（可选）</div>
        <div class="li-sub">退后台后每 15 分钟唤醒记账并在打卡窗口内顺带补卡；日常省电可保持关闭</div>
      </div>
      <span class="switch ${s.heartbeat ? 'on' : ''}"></span>
    </button>
    <button class="list-item" data-ck-toggle="exitWarn">
      <div class="li-main">
        <div class="li-title">退出界面时防清理通知提醒（可选）</div>
        <div class="li-sub">开启后划掉或返回退出绘课表时发送状态栏提醒，日常频繁看课表建议关闭</div>
      </div>
      <span class="switch ${s.exitWarn ? 'on' : ''}"></span>
    </button>
  </div>`;

  // 4) 最近打卡记录
  const recs = Array.isArray(s.records) ? s.records : [];
  html += `<div class="section-label" style="display:flex;justify-content:space-between;align-items:center">
    <span>最近打卡与复核记录</span>
    <button style="color:var(--accent);font-size:12px;font-weight:500" id="ck-open-logs">查看运行日志 ›</button>
  </div>
  <div class="card">`;
  if (!recs.length) {
    html += `<div class="muted" style="text-align:center;padding:12px 0">暂无打卡记录，绑定账号后每晚自动执行并记录</div>`;
  } else {
    html += recs.slice(0, 10).map((r, idx) => {
      if (r.ok) {
        return `<div class="ev" style="padding:8px 0">
          <span class="dot" style="background:var(--ok)"></span>
          <div class="ev-body">
            <div class="ev-title" style="font-size:13px;font-weight:500">${esc(r.msg || '')}</div>
            <div class="ev-meta" style="font-size:11px">${esc(r.timeStr || '')}</div>
          </div>
        </div>`;
      }
      const pe = parseCheckinError(r.msg, r.errCode, r.errMsg);
      return `<div class="ev" style="padding:8px 0;cursor:pointer" data-ck-rec-err="${idx}">
        <span class="dot" style="background:var(--danger)"></span>
        <div class="ev-body">
          <div class="ev-title" style="font-size:13px;font-weight:500">打卡未成功（代号 ${esc(pe.code)}）</div>
          <div class="ev-meta" style="font-size:11px">${esc(r.timeStr || '')} · 点击查看系统错误提示</div>
        </div>
        <span class="li-arrow">›</span>
      </div>`;
    }).join('');
  }
  html += `</div>
  <div class="muted" style="text-align:center;font-size:11px;padding:4px 8px 10px;line-height:1.6">
    打卡协议与定时唤醒方案致谢参考：GitHub @User168794 / csuft-checkin
  </div>`;

  $('#checkinBody').innerHTML = html;

  // 首次切入平安打卡页且已登录时，自动后台静默查一次今日状态
  if (isApp && s.loggedIn && !checkinUi.queriedOnce && !checkinUi.querying) {
    checkinUi.queriedOnce = true;
    triggerCheckinQuery(true);
  }
}

function triggerCheckinQuery(silent) {
  if (typeof window.Android === 'undefined' || !window.Android.checkinQueryStatus) {
    toast('请在 Android 安装版绘课表中查询实时打卡状态');
    return;
  }
  if (!checkinUi.state.loggedIn) {
    if (!silent) toast('请先完成统一身份认证登录');
    return;
  }
  checkinUi.querying = true;
  if (state.tab === 'checkin') renderCheckin();
  window.Android.checkinQueryStatus();
}

function triggerCheckinRunNow() {
  if (typeof window.Android === 'undefined' || !window.Android.checkinRunNow) {
    toast('请在 Android 安装版绘课表中使用立即打卡');
    return;
  }
  if (!checkinUi.state.loggedIn) {
    toast('请先完成统一身份认证登录');
    openCheckinSmsSheet();
    return;
  }
  checkinUi.busy = true;
  checkinUi.progressText = '准备校验令牌并查询今日记录…';
  if (state.tab === 'checkin') renderCheckin();
  window.Android.checkinRunNow();
}

function openCheckinSmsSheet() {
  if (typeof window.Android === 'undefined' || !window.Android.checkinSendSms) {
    toast('短信验证码登录需要在 Android 安装版 App 内使用');
    return;
  }
  const savedPhone = checkinUi.state.phone || '';
  openSheet(`<h3>手机号短信快捷登录</h3>
    <div class="card muted" style="font-size:12px;line-height:1.65;margin-bottom:12px">
      走学校统一认证（CAS）官方免密短信通道，无需抓包。<br>
      登录成功后会自动开启 <b>平安打卡永久续期</b>，并将登录态同步给 <b>门户课表</b>。
    </div>
    <div class="field">
      <label>学校绑定手机号</label>
      <div style="display:flex;gap:8px">
        <input id="cks-phone" type="tel" maxlength="11" placeholder="输入11位手机号" value="${esc(savedPhone)}" style="flex:1">
        <button class="btn" id="cks-send" style="width:118px;flex:0 0 118px;font-size:13px">获取验证码</button>
      </div>
    </div>
    <div class="field">
      <label>短信验证码</label>
      <input id="cks-code" type="number" placeholder="输入收到的短信验证码">
    </div>
    <div id="cks-hint" class="muted" style="min-height:18px;margin-bottom:4px"></div>
    <div class="sheet-actions">
      <button class="btn" id="cks-cancel">取消</button>
      <button class="btn primary" id="cks-submit">登录并打通</button>
    </div>`);

  $('#cks-cancel').onclick = closeSheet;
  $('#cks-send').onclick = () => {
    const p = ($('#cks-phone').value || '').trim();
    if (!/^1\d{10}$/.test(p)) { toast('请输入正确的 11 位手机号'); return; }
    const btn = $('#cks-send');
    btn.disabled = true;
    btn.textContent = '发送中…';
    $('#cks-hint').textContent = '正在向学校统一身份认证请求发送验证码…';
    window.Android.checkinSendSms(p);
  };
  $('#cks-submit').onclick = () => {
    const p = ($('#cks-phone').value || '').trim();
    const c = ($('#cks-code').value || '').trim();
    if (!/^1\d{10}$/.test(p)) { toast('请输入正确的 11 位手机号'); return; }
    if (!c) { toast('请输入短信验证码'); return; }
    const btn = $('#cks-submit');
    btn.disabled = true;
    btn.textContent = '认证换票中…';
    $('#cks-hint').textContent = '正在验证并换发令牌（遇学校网关抖动会自动重试，最长约 30 秒）…';
    window.Android.checkinVerifySms(p, c);
  };
}

function openCheckinLogsSheet() {
  syncCheckinStateFromNative();
  const logs = Array.isArray(checkinUi.state.logs) ? checkinUi.state.logs : [];
  const txt = logs.length ? logs.join('\n') : '（暂无运行日志）';
  openSheet(`<h3>平安打卡运行日志</h3>
    <div class="muted" style="margin:-4px 0 8px">记录班次触发、静默跳过、令牌续期及可选心跳轨迹</div>
    <div class="field"><textarea id="ck-log-box" readonly style="height:42vh;font-family:monospace;font-size:11.5px">${esc(txt)}</textarea></div>
    <div class="sheet-actions">
      <button class="btn" id="ckl-copy">复制日志</button>
      <button class="btn" id="ckl-clear">清空日志</button>
      <button class="btn primary" id="ckl-close">关闭</button>
    </div>`);
  $('#ckl-close').onclick = closeSheet;
  $('#ckl-copy').onclick = async () => {
    const ok = await copyText(txt);
    toast(ok ? '打卡日志已复制' : '复制失败');
  };
  $('#ckl-clear').onclick = () => {
    if (window.Android && window.Android.clearCheckinLogs) {
      const raw = window.Android.clearCheckinLogs();
      if (raw) Object.assign(checkinUi.state, JSON.parse(raw));
    }
    closeSheet();
    if (state.tab === 'checkin') renderCheckin();
    toast('已清空打卡日志');
  };
}

/* ---------- 原生异步回调挂载 ---------- */
window.__onCheckinStateUpdate = function (raw) {
  try {
    if (raw) Object.assign(checkinUi.state, JSON.parse(raw));
    if (state.tab === 'checkin') renderCheckin();
  } catch (e) {}
};

window.__onCheckinProgress = function (raw) {
  try {
    const p = JSON.parse(raw);
    checkinUi.progressText = (p.action ? (p.action + '：') : '') + (p.detail || '');
    if (state.tab === 'checkin') renderCheckin();
  } catch (e) {}
};

window.__onCheckinQueryDone = function (raw) {
  checkinUi.querying = false;
  try {
    const r = JSON.parse(raw);
    if (r.state) Object.assign(checkinUi.state, r.state);
    if (r.ok && r.signed && r.msg) {
      checkinUi.state.lastOk = true;
      checkinUi.state.lastMsg = r.msg;
      checkinUi.state.lastTimeStr = ymd(new Date()).slice(5) + ' ' + (r.signTime || '').slice(-8);
    } else if (r.needLogin) {
      toast(r.msg || '平安打卡登录已失效，请重新认证', 2600);
    }
  } catch (e) {}
  if (state.tab === 'checkin') renderCheckin();
};

window.__onCheckinRunDone = function (raw) {
  checkinUi.busy = false;
  checkinUi.progressText = '';
  try {
    const r = JSON.parse(raw);
    if (r.state) Object.assign(checkinUi.state, r.state);
    if (r.ok) {
      toast(r.msg || '打卡成功', 2800);
    } else {
      openCheckinErrorModal({
        rawMsg: r.msg || '',
        errCode: r.errCode || checkinUi.state.lastErrCode || '',
        errMsg: r.errMsg || checkinUi.state.lastErrMsg || '',
        timeStr: checkinUi.state.lastTimeStr || '',
        needLogin: !!r.needLogin
      });
    }
  } catch (e) {}
  if (state.tab === 'checkin') renderCheckin();
};

window.__onCheckinSmsSent = function (raw) {
  try {
    const r = JSON.parse(raw);
    const hint = $('#cks-hint');
    const btn = $('#cks-send');
    if (hint) hint.textContent = r.msg || '';
    if (r.ok) {
      toast('验证码已发送');
      let left = 60;
      const timer = setInterval(() => {
        const b = $('#cks-send');
        if (!b) { clearInterval(timer); return; }
        left--;
        if (left <= 0) {
          clearInterval(timer);
          b.disabled = false;
          b.textContent = '重新发送';
        } else {
          b.textContent = left + 's 后重发';
        }
      }, 1000);
    } else if (btn) {
      btn.disabled = false;
      btn.textContent = '获取验证码';
      toast(r.msg || '发送失败', 2600);
    }
  } catch (e) {}
};

window.__onCheckinLoginDone = function (raw) {
  try {
    const r = JSON.parse(raw);
    if (r.state) Object.assign(checkinUi.state, r.state);
    const submitBtn = $('#cks-submit');
    const hint = $('#cks-hint');
    if (r.ok) {
      if (submitBtn) closeSheet();
      toast(r.msg || '登录绑定成功！', 2800);
    } else {
      if (submitBtn) {
        submitBtn.disabled = false;
        submitBtn.textContent = '登录并打通';
      }
      if (hint) hint.textContent = r.msg || '登录未完成';
      if (r.needInteractive && !submitBtn) {
        toast('课表 CAS 会话已过期，正在打开统一身份认证页…', 2200);
        if (window.Android && window.Android.openUnifiedAuth) {
          setTimeout(() => window.Android.openUnifiedAuth(data.courses.length === 0), 350);
        }
      } else {
        toast(r.msg || '认证失败', 2800);
      }
    }
  } catch (e) {}
  if (state.tab === 'checkin') renderCheckin();
};

