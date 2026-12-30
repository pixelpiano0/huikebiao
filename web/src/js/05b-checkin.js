/* ================= 05b. 平安打卡模块（总开关 + 抽屉权限管理 + 全人话报错翻译） ================= */
const checkinUi = {
  busy: false,
  querying: false,
  progressText: '',
  queriedOnce: false,
  drawerOpen: false,
  drawerInited: false,
  state: {
    loggedIn: false,
    everLogged: false,
    refreshExp: 0,
    refreshExpStr: '',
    tgcReady: false,
    authExpired: false,
    auto: false,
    recheck: false,
    keepalive: false,
    firstPermPrompted: false,
    notifGranted: true,
    batteryWhitelisted: true,
    exactAlarmAllowed: true,
    inWindow: false,
    nextSlotStr: '21:05',
    lastOk: false,
    lastMsg: '',
    lastErrCode: '',
    lastErrMsg: '',
    lastTimeStr: '',
    lastDist: -1,
    records: [],
    logs: []
  }
};

function checkinMasterInfo(s) {
  const autoOn = !!s.auto;
  const recheckOn = !!s.recheck;
  const keepOn = !!s.keepalive;
  const onCount = (autoOn ? 1 : 0) + (recheckOn ? 1 : 0) + (keepOn ? 1 : 0);
  const allOn = onCount === 3;
  const allOff = onCount === 0;
  const isMixed = !allOn && !allOff;
  return { autoOn, recheckOn, keepOn, onCount, allOn, allOff, isMixed };
}

/**
 * 按抽屉常态规则同步抽屉开关：
 * - 3 个子开关统一全开或全关时：常态保持闭合；
 * - 用户曾拉开抽屉单独调整过某项导致开启状态不一致（isMixed）时：改为常态打开供直接操作子项。
 */
function resetCheckinDrawerDefault() {
  syncCheckinStateFromNative();
  checkinUi.drawerOpen = checkinMasterInfo(checkinUi.state).isMixed;
  checkinUi.drawerInited = true;
}

function scrubCheckinText(str) {
  if (!str) return '';
  return String(str)
    .replace(/eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]*/g, '[令牌已省略]')
    .trim();
}

/**
 * 将所有底层错误码、Java 网络异常与学校服务端提示翻译成一眼能看懂的：
 * { tag: 简短标签, title: 弹窗标题, reason: 为什么没打上, action: 接下来怎么做, rawHint: 原始接口参考, isAuthErr: 是否需重登 }
 */
function describeCheckinFailure(rawMsg, errCode, errMsg, forceNeedLogin) {
  const code = String(errCode || '').trim();
  const detail = scrubCheckinText(errMsg || '');
  const msg = scrubCheckinText(rawMsg || '');
  const all = (code + ' ' + detail + ' ' + msg);
  const low = all.toLowerCase();
  const s = checkinUi.state;

  // 1. 未到学校开放打卡时间（每晚 21:00–22:30）
  if (all.indexOf('未到') >= 0 || all.indexOf('不在签到') >= 0 || all.indexOf('不在打卡开放时间') >= 0) {
    return {
      tag: '未到打卡时间',
      title: '还没到学校开放打卡的时间',
      reason: '学校规定平安打卡仅在每晚 21:00–22:30 开放提交，现在还不在开放时间段内。',
      action: s.auto
        ? '你已开启「每晚自动打卡」，不用自己守着时间点，今晚 21:05 起软件会自动帮你完成打卡。'
        : '建议打开下方的「自动打卡总开关」，到晚上 21:05 软件会自动帮你打卡。',
      rawHint: '学校系统返回：未到签到时间（状态码 400）',
      isAuthErr: false
    };
  }

  // 2. 22:35 核对发现当晚漏打
  if (code === 'UNSIGNED' || all.indexOf('复核警告') >= 0 || all.indexOf('未查到你的打卡记录') >= 0 || all.indexOf('未查询到打卡记录') >= 0) {
    return {
      tag: '今晚未打上卡',
      title: '今晚 22:30 截止前未查到打卡记录',
      reason: '今晚打卡截止后，学校系统里仍没有你的打卡记录（通常是夜间手机一直没网，或后台闹钟被手机系统清理拦截）。',
      action: '请拉开下方「自动打卡总开关」的抽屉，确认「允许锁屏后后台联网」和手机「自启动」权限已开启；今晚漏打请留意明天按时打卡或联系辅导员说明。',
      rawHint: '',
      isAuthErr: false
    };
  }

  // 3. 已超过当晚截止时间
  if (all.indexOf('已过') >= 0 || all.indexOf('已截止') >= 0 || all.indexOf('已结束') >= 0) {
    return {
      tag: '已过截止时间',
      title: '今晚的打卡时间已经截止',
      reason: '学校平安打卡每晚 22:30 准时关闭提交，当前已超过截止时间。',
      action: '请保持下方「每晚自动打卡」开启，明晚 21:05 起会自动帮你按时打上。',
      rawHint: code ? ('状态码 ' + code) : '',
      isAuthErr: false
    };
  }

  // 4. 登录过期 / 需要重新登录
  if (forceNeedLogin || code === '401' || low.indexOf('invalid_token') >= 0 || low.indexOf('invalid_grant') >= 0
      || low.indexOf('http 401') >= 0 || all.indexOf('凭证已到期') >= 0 || all.indexOf('登录已过期') >= 0
      || all.indexOf('登录状态已过期') >= 0 || all.indexOf('重新登录') >= 0 || all.indexOf('重新完成一次统一身份认证') >= 0) {
    return {
      tag: '登录已过期',
      title: '学校登录状态已过期',
      reason: '学校系统的登录凭证已经到期（常见于手机长时间关机断网未自动续期，或近期修改过学校统一身份认证密码）。',
      action: '点击下方「前往设置重新登录」登录一次，即可同时恢复课表刷新、考试同步与每晚自动打卡。',
      rawHint: '认证状态：HTTP 401（登录凭证过期）',
      isAuthErr: true
    };
  }

  // 5. 手机完全断网 / DNS 解析失败
  if (code === 'NET_OFFLINE' || low.indexOf('unknownhost') >= 0 || low.indexOf('unable to resolve host') >= 0
      || low.indexOf('no address associated') >= 0 || low.indexOf('network is unreachable') >= 0
      || low.indexOf('enetunreach') >= 0 || all.indexOf('未连接网络') >= 0) {
    return {
      tag: '手机未联网',
      title: '手机当时没有连上网络',
      reason: '尝试打卡时手机处于断网状态（Wi-Fi 和移动数据均未连通），无法连接学校打卡服务器。',
      action: '请检查手机流量或 Wi-Fi 是否能正常上网；若手机锁屏后容易自动断网，请拉开下方抽屉开启「允许锁屏后后台联网」。',
      rawHint: '',
      isAuthErr: false
    };
  }

  // 6. 校园网 Wi-Fi 未认证 / SSL 证书拦截
  if (code === 'NET_SSL' || low.indexOf('ssl') >= 0 || low.indexOf('certpath') >= 0
      || low.indexOf('handshake') >= 0 || all.indexOf('上网认证') >= 0) {
    return {
      tag: '网络需认证',
      title: '当前网络需要先完成上网认证',
      reason: '无法与学校服务器建立安全连接。最常见的原因是手机连着校园网 Wi-Fi，但还没有在浏览器完成校园网登录认证。',
      action: '请先打开手机浏览器登录校园网，或暂时关掉 Wi-Fi 改用手机流量再试。',
      rawHint: '',
      isAuthErr: false
    };
  }

  // 7. 学校服务器超时
  if (code === 'NET_TIMEOUT' || low.indexOf('sockettimeout') >= 0 || low.indexOf('timed out') >= 0
      || low.indexOf('timeout') >= 0 || all.indexOf('超时') >= 0 || all.indexOf('预算时间到') >= 0) {
    return {
      tag: '连接学校超时',
      title: '连接学校打卡服务器超时',
      reason: '学校服务器响应太慢（常见于晚上 9 点刚开卡时全校同学同时涌入，或当前位置手机信号较弱）。',
      action: '你的账号登录状态完好，不用重新登录。稍等片刻再点「立即打卡」，或交给夜间自动打卡自动重试即可。',
      rawHint: '',
      isAuthErr: false
    };
  }

  // 8. 学校服务器拥堵 502/503/504 / 连接重置
  if (code === 'SERVER_BUSY' || code === 'NET_CONN' || low.indexOf('http 50') >= 0 || low.indexOf('code=50') >= 0
      || low.indexOf('connectexception') >= 0 || low.indexOf('connection reset') >= 0
      || all.indexOf('繁忙') >= 0 || all.indexOf('非预期页面') >= 0 || low.indexOf('非 json') >= 0) {
    return {
      tag: '学校服务器繁忙',
      title: '学校打卡服务器当前繁忙',
      reason: '学校学工系统当前访问人数过多或正在临时维护，中途断开了连接。',
      action: '无需重新登录，等几分钟后再试即可；夜间自动打卡会在 21:05–22:25 之间自动重试，打上即停。',
      rawHint: '',
      isAuthErr: false
    };
  }

  // 9. 学工系统未绑定宿舍
  if (code === 'NO_ROOM' || low.indexOf('roomid') >= 0 || all.indexOf('未查到你的宿舍') >= 0) {
    return {
      tag: '未登记宿舍',
      title: '学校系统里没有你的宿舍信息',
      reason: '学校「一校通」学工系统中没有查到你的宿舍房间绑定记录，因此无法自动生成宿舍定位完成打卡。',
      action: '请先在微信或学校门户进入「一校通」，查看本人宿舍是否已登记；若为空请联系辅导员或宿管中心补录。',
      rawHint: '',
      isAuthErr: false
    };
  }

  // 10. 已提交成功但学校数据库写入延迟
  if (code === 'SYNC_DELAY' || code === '200' || all.indexOf('落库') >= 0 || all.indexOf('保存记录稍有延迟') >= 0) {
    return {
      tag: '等待学校确认',
      title: '打卡已提交，等待学校系统保存',
      reason: '打卡请求已经发给学校服务器，但学校数据库更新记录稍慢了几秒，暂时还没刷新出打卡时间。',
      action: '过半分钟点一下页面上的「刷新状态」即可确认；夜间后续班次也会自动帮你核对。',
      rawHint: '',
      isAuthErr: false
    };
  }

  // 11. 模拟定位距离超限
  if (code === 'OUT_OF_RANGE' || all.indexOf('超出') >= 0) {
    return {
      tag: '定位超出范围',
      title: '本次定位超出了允许范围',
      reason: detail || '本次生成的定位距离超出了学校设定的允许打卡范围。',
      action: '直接再点一次「立即打卡」重新尝试即可。',
      rawHint: '',
      isAuthErr: false
    };
  }

  // 12. 其它学校服务端返回的明确业务文字或未知网络错误
  const cleanDetail = (detail || msg || '连接学校打卡系统时出现临时异常')
    .replace(/^(手动打卡：|自动打卡：|执行异常：|打卡异常：|查询失败：)/, '')
    .trim();
  const isRawJava = /java\.|javax\.|exception/i.test(cleanDetail);
  return {
    tag: isRawJava ? '网络连接异常' : '学校系统提示',
    title: isRawJava ? '网络连接暂时异常' : '打卡未能完成',
    reason: isRawJava
      ? '手机与学校打卡服务器通信时连接中断，通常是当前网络不稳定导致的。'
      : ('学校打卡系统返回提示：' + cleanDetail),
    action: isRawJava
      ? '请检查手机 Wi-Fi 或移动数据连接后再试；夜间自动打卡会自动重试。'
      : '请根据上述提示检查后再试；若看不懂或持续出现，可点右上角「运行日志」复制发给开发者排查。',
    rawHint: (!isRawJava && code && code !== 'ERR' && code !== 'NET_ERR') ? ('学校返回状态码：' + code) : '',
    isAuthErr: false
  };
}

function openCheckinErrorModal(opts) {
  const mask = $('#ckErrMask');
  const box = $('#ckErrModal');
  if (!mask || !box) return;
  const info = describeCheckinFailure(opts.rawMsg, opts.errCode, opts.errMsg, !!opts.needLogin);

  box.innerHTML = `
    <div class="ck-m-head">
      <div class="ck-m-icon">!</div>
      <div style="min-width:0">
        <div class="ck-m-title">${esc(info.title)}</div>
        ${opts.timeStr ? `<div class="ck-m-time">时间：${esc(opts.timeStr)}</div>` : ''}
      </div>
    </div>
    <div class="ck-m-box">
      <div class="ck-m-label">原因说明</div>
      <div class="ck-m-msg">${esc(info.reason)}</div>
      <div class="ck-m-label" style="margin-top:10px;padding-top:8px;border-top:1px dashed var(--line)">解决办法</div>
      <div class="ck-m-how">${esc(info.action)}</div>
    </div>
    ${info.rawHint ? `<div class="ck-m-raw">${esc(info.rawHint)}</div>` : ''}
    <div class="sheet-actions" style="margin-top:12px">
      ${info.isAuthErr
        ? `<button class="btn" id="ckm-close">关闭</button><button class="btn primary" id="ckm-go-settings">前往设置重新登录</button>`
        : `<button class="btn primary" id="ckm-close">知道了</button>`}
    </div>`;

  mask.classList.add('show');
  const btnClose = $('#ckm-close');
  if (btnClose) btnClose.onclick = closeCheckinErrorModal;
  const btnGo = $('#ckm-go-settings');
  if (btnGo) {
    btnGo.onclick = () => {
      closeCheckinErrorModal();
      routeToSettingsForRelogin('请点击最顶端的「重新登录学校账号」更新登录状态');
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
  return msg.indexOf('今日已打卡') >= 0
    || msg.indexOf('打卡成功') >= 0
    || msg.indexOf('已确认完成') >= 0
    || msg.indexOf('复核通过') >= 0;
}

function renderCheckin() {
  syncCheckinStateFromNative();
  if (!checkinUi.drawerInited) {
    checkinUi.drawerOpen = checkinMasterInfo(checkinUi.state).isMixed;
    checkinUi.drawerInited = true;
  }
  const isApp = typeof window.Android !== 'undefined' && !!window.Android.getCheckinState;
  const s = checkinUi.state;
  const m = checkinMasterInfo(s);
  const todayStr = ymd(new Date());
  const lastIsToday = s.lastTimeStr && s.lastTimeStr.slice(0, 5) === todayStr.slice(5);
  const signedToday = s.loggedIn && lastIsToday && s.lastOk && isSignedTodayFromMsg(s.lastMsg);
  const hasTodayFail = s.loggedIn && !checkinUi.busy && !signedToday && lastIsToday && !s.lastOk && !!s.lastMsg;
  const todayFailInfo = hasTodayFail ? describeCheckinFailure(s.lastMsg, s.lastErrCode, s.lastErrMsg, false) : null;

  let heroCls = '';
  let badgeTxt = s.auto ? '自动打卡：已开启' : '自动打卡：已关闭';
  let mainTitle = '';
  let subTitle = '';

  if (!isApp) {
    heroCls = '';
    badgeTxt = '网页预览模式';
    mainTitle = '平安打卡 · 绘课表合一版';
    subTitle = '在手机安装 App 后，登录一次学校账号即可每晚自动打卡';
  } else if (!s.loggedIn) {
    heroCls = 'hero-warn';
    badgeTxt = '待登录';
    mainTitle = '还没有登录学校账号';
    subTitle = '请前往「设置」栏最顶端点击登录，登录一次即可激活平安自动打卡';
  } else if (s.authExpired) {
    heroCls = 'hero-warn';
    badgeTxt = '登录已过期';
    mainTitle = '学校登录状态已过期';
    subTitle = '请前往「设置」栏最顶端点击「重新登录学校账号」恢复自动打卡';
  } else if (checkinUi.busy) {
    heroCls = '';
    mainTitle = '正在提交打卡…';
    subTitle = checkinUi.progressText || '正在连接学校打卡系统，请稍候…';
  } else if (signedToday) {
    heroCls = 'hero-ok';
    mainTitle = '✓ ' + s.lastMsg;
    subTitle = (s.lastDist > 0 ? ('距宿舍登记点 ' + s.lastDist + ' 米 · ') : '')
      + '今晚后续自动打卡将自动跳过，不会重复提交';
  } else {
    heroCls = '';
    mainTitle = checkinUi.querying ? '正在查询今晚打卡状态…' : (hasTodayFail ? '上次尝试未打上' : '今日待打卡');
    subTitle = s.auto
      ? ('下次自动打卡：' + ((s.nextSlotStr && s.nextSlotStr !== '未预约') ? s.nextSlotStr : '今晚 21:05') + '（每晚 21:00–22:30 开放）')
      : '自动打卡当前未开启，打开下方总开关后每晚将自动打卡';
  }

  let html = `<div class="hero ${heroCls}">
    <div class="h-day">
      <span>${todayStr} · ${s.inWindow ? '现在可以打卡（21:00–22:30）' : '每晚 21:00–22:30 开放'}</span>
      <span class="ck-pill">${esc(badgeTxt)}</span>
    </div>
    <div class="h-main">${esc(mainTitle)}</div>
    <div class="h-sub">${esc(subTitle)}</div>
    ${todayFailInfo ? `<div><button class="ck-err-link" id="ck-hero-err">查看原因：${esc(todayFailInfo.tag)} ›</button></div>` : ''}
    <div class="hero-acts">
      <button class="hero-btn" id="ck-run-now" ${checkinUi.busy ? 'disabled' : ''}>
        ${checkinUi.busy ? '打卡中…' : (signedToday ? '重新核对状态' : '立即打卡')}
      </button>
      <button class="hero-btn ghost" id="ck-query-now" ${(checkinUi.busy || checkinUi.querying) ? 'disabled' : ''}>
        ${checkinUi.querying ? '刷新中…' : '刷新状态'}
      </button>
    </div>
  </div>`;

  // 总开关 + 可拉开抽屉（整合全部开关与系统权限）
  let masterSub = '';
  if (m.isMixed) {
    masterSub = '已单独调整下方子项 · 将 3 个子开关全部打开或全部关闭即可恢复总开关';
  } else if (m.allOn) {
    masterSub = '已全部开启：每晚自动打卡、22:35 结果通知、登录自动续期';
  } else {
    masterSub = '默认关闭 · 首次开启时将自动申请通知与锁屏后台联网权限';
  }

  const drawerOpen = !!checkinUi.drawerOpen;
  const notifOk = s.notifGranted !== false;
  const exactOk = s.exactAlarmAllowed !== false;
  const missingPerms = (notifOk ? 0 : 1) + (s.batteryWhitelisted ? 0 : 1) + (exactOk ? 0 : 1);
  const showPermWarnOnHandle = !drawerOpen && isApp && !m.allOff && missingPerms > 0;

  html += `<div class="section-label">自动打卡设置</div>
  <div class="list ck-master-card">
    <button type="button" class="list-item ck-master-row ${m.isMixed ? 'is-locked' : ''}" id="ck-master-toggle" aria-disabled="${m.isMixed ? 'true' : 'false'}">
      <div class="li-main">
        <div class="li-title" style="display:flex;align-items:center;gap:6px;flex-wrap:wrap">
          <span style="font-weight:600">自动打卡总开关</span>
          ${m.isMixed ? `<span class="status-tag locked">已单独设置 (${m.onCount}/3)</span>` : ''}
        </div>
        <div class="li-sub">${esc(masterSub)}</div>
      </div>
      <span class="switch ${m.isMixed ? 'locked' : (m.allOn ? 'on' : '')}"></span>
    </button>
    <button type="button" class="ck-drawer-handle ${drawerOpen ? 'open' : ''}" id="ck-drawer-btn">
      <span>${drawerOpen ? '收起包含的子开关与手机权限' : '展开查看包含的子开关与手机权限'}</span>
      <span style="display:inline-flex;align-items:center;gap:6px">
        ${showPermWarnOnHandle ? `<span class="status-tag warn">${missingPerms} 项权限待开启</span>` : ''}
        <i class="ck-caret">${drawerOpen ? '▴' : '▾'}</i>
      </span>
    </button>
    ${drawerOpen ? `<div class="ck-drawer-body">
      <button type="button" class="list-item ck-sub-item" data-ck-toggle="auto">
        <div class="li-main">
          <div class="li-title">每晚自动打卡</div>
          <div class="li-sub">每晚 21:05–22:25 自动提交打卡，遇网络波动自动重试，打上即停</div>
        </div>
        <span class="switch ${m.autoOn ? 'on' : ''}"></span>
      </button>
      <button type="button" class="list-item ck-sub-item" data-ck-toggle="recheck">
        <div class="li-main">
          <div class="li-title">22:35 发送打卡结果通知</div>
          <div class="li-sub">每晚打卡截止后核对一次记录，发手机通知确认当晚是否打上</div>
        </div>
        <span class="switch ${m.recheckOn ? 'on' : ''}"></span>
      </button>
      <button type="button" class="list-item ck-sub-item" data-ck-toggle="keepalive">
        <div class="li-main">
          <div class="li-title">自动延长登录有效期</div>
          <div class="li-sub">后台定期刷新学校登录状态，免去每隔一周重新输密码登录</div>
        </div>
        <span class="switch ${m.keepOn ? 'on' : ''}"></span>
      </button>
      <div class="ck-drawer-sep">手机权限（首次打开总开关时自动申请，也可点此单独开启）</div>
      <button type="button" class="list-item ck-sub-item" id="ck-notif">
        <div class="li-main">
          <div class="li-title" style="display:flex;align-items:center;gap:6px;flex-wrap:wrap">
            <span>允许发送打卡通知</span>
            <span class="status-tag ${notifOk ? 'ok' : 'warn'}">${notifOk ? '已开启' : '未开启 · 点击开启'}</span>
          </div>
          <div class="li-sub">用于推送每晚自动打卡结果、22:35 核对结果与登录过期提醒</div>
        </div>
        <span class="li-arrow">›</span>
      </button>
      <button type="button" class="list-item ck-sub-item" id="ck-battery">
        <div class="li-main">
          <div class="li-title" style="display:flex;align-items:center;gap:6px;flex-wrap:wrap">
            <span>允许锁屏后后台联网</span>
            <span class="status-tag ${s.batteryWhitelisted ? 'ok' : 'warn'}">${s.batteryWhitelisted ? '已开启' : '未开启 · 点击开启'}</span>
          </div>
          <div class="li-sub">防止手机锁屏休眠后断网导致晚上发不出打卡请求，平时不后台耗电</div>
        </div>
        <span class="li-arrow">›</span>
      </button>
      ${!exactOk ? `<button type="button" class="list-item ck-sub-item" id="ck-exact-alarm">
        <div class="li-main">
          <div class="li-title" style="display:flex;align-items:center;gap:6px;flex-wrap:wrap">
            <span>允许准点定时闹钟</span>
            <span class="status-tag warn">未开启 · 点击开启</span>
          </div>
          <div class="li-sub">允许系统在每晚 21:05 准点唤醒执行自动打卡</div>
        </div>
        <span class="li-arrow">›</span>
      </button>` : ''}
      <button type="button" class="list-item ck-sub-item" id="ck-app-settings">
        <div class="li-main">
          <div class="li-title">开启手机「自启动」权限</div>
          <div class="li-sub">防止划掉绘课表后台卡片后夜间打卡闹钟被系统拦截（国产手机建议开启）</div>
        </div>
        <span class="li-arrow">›</span>
      </button>
    </div>` : ''}
  </div>`;

  // 最近打卡记录
  const recs = Array.isArray(s.records) ? s.records : [];
  html += `<div class="section-label" style="display:flex;justify-content:space-between;align-items:center">
    <span>最近打卡记录</span>
    <button style="color:var(--accent);font-size:12px;font-weight:500" id="ck-open-logs">查看运行日志 ›</button>
  </div>
  <div class="card">`;
  if (!recs.length) {
    html += `<div class="muted" style="text-align:center;padding:12px 0">暂无打卡记录，登录学校账号后每晚会自动打卡并记录</div>`;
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
      const fi = describeCheckinFailure(r.msg, r.errCode, r.errMsg, false);
      return `<div class="ev" style="padding:8px 0;cursor:pointer" data-ck-rec-err="${idx}">
        <span class="dot" style="background:var(--danger)"></span>
        <div class="ev-body">
          <div class="ev-title" style="font-size:13px;font-weight:500">打卡未成功 · ${esc(fi.tag)}</div>
          <div class="ev-meta" style="font-size:11px">${esc(r.timeStr || '')} · 点击查看原因与解决办法</div>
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

  if (isApp && s.loggedIn && !checkinUi.queriedOnce && !checkinUi.querying) {
    checkinUi.queriedOnce = true;
    triggerCheckinQuery(true);
  }
}

function triggerCheckinQuery(silent) {
  if (typeof window.Android === 'undefined' || !window.Android.checkinQueryStatus) {
    toast('请在手机安装版绘课表中查询实时打卡状态');
    return;
  }
  if (!checkinUi.state.loggedIn) {
    if (!silent) routeToSettingsForRelogin('请先点击「设置」最顶端的登录按钮完成学校登录');
    return;
  }
  checkinUi.querying = true;
  if (state.tab === 'checkin') renderCheckin();
  window.Android.checkinQueryStatus();
}

function triggerCheckinRunNow() {
  if (typeof window.Android === 'undefined' || !window.Android.checkinRunNow) {
    toast('请在手机安装版绘课表中使用立即打卡');
    return;
  }
  if (!checkinUi.state.loggedIn || checkinUi.state.authExpired) {
    routeToSettingsForRelogin('请先点击「设置」最顶端的登录按钮登录学校账号');
    return;
  }
  checkinUi.busy = true;
  checkinUi.progressText = '正在查询今晚是否已经打过卡…';
  if (state.tab === 'checkin') renderCheckin();
  window.Android.checkinRunNow();
}

function openCheckinLogsSheet() {
  syncCheckinStateFromNative();
  const logs = Array.isArray(checkinUi.state.logs) ? checkinUi.state.logs : [];
  const txt = logs.length ? logs.join('\n') : '（暂无运行日志）';
  openSheet(`<h3>平安打卡运行日志</h3>
    <div class="muted" style="margin:-4px 0 8px">记录每晚自动打卡、自动重试与登录续期的详细过程（供排查问题使用）</div>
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
    if (checkinMasterInfo(checkinUi.state).isMixed) {
      checkinUi.drawerOpen = true;
    }
    if (state.tab === 'checkin') renderCheckin();
    if (state.tab === 'settings') renderSettings();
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
      toast('学校登录已过期，请前往「设置」最顶端重新登录', 2800);
    } else if (!r.ok && r.msg) {
      toast(r.msg, 2800);
    }
  } catch (e) {}
  if (state.tab === 'checkin') renderCheckin();
};

window.__onPromptOemAutostart = function () {
  openSheet(`<h3>建议开启手机「自启动」权限</h3>
    <div class="card muted" style="font-size:13px;line-height:1.75;color:var(--text)">
      通知与锁屏联网权限已申请完成！<br>
      由于国产手机系统默认会在<b>划掉后台卡片后拦截夜间定时闹钟</b>，建议顺手把绘课表的<b>「自启动 / 允许后台活动」</b>打开，这样划掉后台也能每晚准点打卡。
    </div>
    <div class="sheet-actions">
      <button class="btn" id="oem-as-later">稍后再说</button>
      <button class="btn primary" id="oem-as-go">去开启自启动</button>
    </div>`);
  setTimeout(() => {
    const bLater = $('#oem-as-later');
    const bGo = $('#oem-as-go');
    if (bLater) bLater.onclick = closeSheet;
    if (bGo) {
      bGo.onclick = () => {
        closeSheet();
        if (window.Android && window.Android.openAutoStartSettings) {
          window.Android.openAutoStartSettings();
        } else if (window.Android && window.Android.openAppSettings) {
          window.Android.openAppSettings();
        }
      };
    }
  }, 0);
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
