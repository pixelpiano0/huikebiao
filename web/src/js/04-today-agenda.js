/* ================= 04. 「今天」视图、「日程」视图与「考试信息」子栏 ================= */
function nextClassInfo() {
  const t = nowMin();
  const d = new Date();
  const ds = ymd(d);
  const day = d.getDay() === 0 ? 7 : d.getDay();
  const list = coursesOfDay(day).filter(c => courseOnDate(c, d));
  for (const c of list) {
    if (c.custom && isCourseDoneOn(c, ds)) continue;
    const r = periodRange(c.start, c.span);
    if (hm2min(r.e) >= t) {
      const sMin = hm2min(r.s), eMin = hm2min(r.e);
      return {
        c,
        r,
        ongoing: sMin <= t,
        minsLeft: sMin <= t ? (eMin - t) : (sMin - t)
      };
    }
  }
  return null;
}

/** 校区名称格式化与东园/西园醒目分色样式类 */
function formatCampusLabel(c) {
  const s = String(c || '').trim();
  if (!s) return '';
  return /园$|区$/.test(s) ? s : (s + '校区');
}

function examCampusCls(c) {
  const s = String(c || '');
  if (s.indexOf('东园') >= 0) return 'east';
  if (s.indexOf('西园') >= 0) return 'west';
  return '';
}

function examCampusBadgeHtml(c) {
  const lbl = formatCampusLabel(c);
  if (!lbl) return '';
  return `<span class="exam-campus ${examCampusCls(lbl)}">${esc(lbl)}</span>`;
}

/** 计算单场考试相对当前时刻的状态与倒计时标签 */
function examStatusInfo(ex) {
  const now = new Date();
  const todayStr = ymd(now);
  const curMin = nowMin();
  if (!ex || !ex.date) {
    return { finished: false, daysLeft: 999, label: '时间待定', cls: '' };
  }
  if (ex.date < todayStr) {
    return { finished: true, daysLeft: -1, label: '已结束', cls: 'past' };
  }
  if (ex.date === todayStr) {
    const sMin = ex.start ? hm2min(ex.start) : 0;
    const eMin = ex.end ? hm2min(ex.end) : 1439;
    if (curMin > eMin) return { finished: true, daysLeft: 0, label: '今日已考完', cls: 'past' };
    if (ex.start && curMin >= sMin) return { finished: false, daysLeft: 0, label: '考试进行中', cls: 'urgent' };
    return { finished: false, daysLeft: 0, label: '今天 ' + (ex.start || '') + ' 开考', cls: 'urgent' };
  }
  const d0 = new Date(now.getFullYear(), now.getMonth(), now.getDate());
  const d1 = parseYmd(ex.date);
  const days = Math.round((d1 - d0) / 86400000);
  if (days === 1) return { finished: false, daysLeft: 1, label: '明天开考', cls: 'urgent' };
  if (days === 2) return { finished: false, daysLeft: 2, label: '后天开考', cls: 'urgent' };
  if (days <= 7) return { finished: false, daysLeft: days, label: days + ' 天后', cls: 'soon' };
  return { finished: false, daysLeft: days, label: days + ' 天后', cls: '' };
}

function renderToday() {
  const d = new Date();
  const ds = ymd(d);
  const day = d.getDay() === 0 ? 7 : d.getDay();
  const list = coursesOfDay(day).filter(c => courseOnDate(c, d));
  const evs = data.events.filter(e => eventOnDate(e, d)).sort((a, b) => (a.start || '').localeCompare(b.start || ''));
  const todayExams = (data.exams || [])
    .filter(ex => ex.date === ds)
    .sort((a, b) => (a.start || '').localeCompare(b.start || ''));
  const upcomingExams = (data.exams || [])
    .map(ex => ({ ex, st: examStatusInfo(ex) }))
    .filter(x => !x.st.finished && x.ex.date && x.ex.date > ds && x.st.daysLeft <= 14)
    .sort((a, b) => a.ex.date.localeCompare(b.ex.date) || (a.ex.start || '').localeCompare(b.ex.start || ''));

  const nx = nextClassInfo();
  const tomorrow = addDays(d, 1);
  const td = tomorrow.getDay() === 0 ? 7 : tomorrow.getDay();
  const tl = coursesOfDay(td).filter(c => courseOnDate(c, tomorrow));

  let heroMain, heroSub;
  const pendingTodayExam = todayExams.find(ex => !examStatusInfo(ex).finished);
  if (pendingTodayExam) {
    heroMain = '今日考试：' + pendingTodayExam.name;
    heroSub = [
      pendingTodayExam.start ? (pendingTodayExam.start + (pendingTodayExam.end ? '–' + pendingTodayExam.end : '')) : '',
      formatCampusLabel(pendingTodayExam.examCampus),
      pendingTodayExam.room || '考场待定',
      pendingTodayExam.seatNo ? ('座位 ' + pendingTodayExam.seatNo) : ''
    ].filter(Boolean).join(' · ');
  } else if (nx) {
    if (nx.ongoing) {
      heroMain = '正在上：' + nx.c.name;
      heroSub = `${nx.r.text} · 还剩 ${nx.minsLeft} 分钟 · ${nx.c.room || '地点未填'}`;
    } else {
      const waitTxt = nx.minsLeft >= 60 ? `${Math.floor(nx.minsLeft / 60)}小时${nx.minsLeft % 60 ? (nx.minsLeft % 60) + '分' : ''}后` : `${nx.minsLeft} 分钟后`;
      heroMain = '下一节：' + nx.c.name;
      heroSub = `${waitTxt}（${nx.r.text}）· ${nx.c.room || '地点未填'}`;
    }
  } else {
    heroMain = list.length ? '今天的课已结束' : '今天没有课';
    heroSub = tl.length
      ? `明天第一节：${tl[0].name} · ${periodRange(tl[0].start, tl[0].span).s}`
      : (upcomingExams.length
        ? `近期考试：${upcomingExams[0].ex.name}（${upcomingExams[0].st.label}）`
        : '好好休息一下');
  }

  const tw = teachingWeekOf(0);
  let html = `<div class="hero">
    <div class="h-day">${d.getFullYear()}年${d.getMonth() + 1}月${d.getDate()}日 · 周${WEEK_CN[day - 1]}${tw ? ' · 第 ' + tw + ' 周' : ''}</div>
    <div class="h-main">${esc(heroMain)}</div>
    <div class="h-sub">${esc(heroSub)}</div>
  </div>`;

  if (todayExams.length) {
    html += `<div class="section-label">今天的考试</div><div class="card">` + todayExams.map(ex => {
      const st = examStatusInfo(ex);
      const badge = examCampusBadgeHtml(ex.examCampus);
      return `<div class="rowitem${st.finished ? ' is-done' : ''}" data-exam-detail="${esc(ex.id)}" style="cursor:pointer">
        <div class="timebox"><b>${esc(ex.start || '待定')}</b>${esc(ex.end || '')}</div>
        <div class="barwrap" style="--h:4"></div>
        <div class="rowmain">
          <div class="rowtitle">${esc(ex.name)}</div>
          <div class="rowmeta" style="display:flex;align-items:center;gap:5px;flex-wrap:wrap">${badge}<span>${esc(ex.room || '考场待定')}${ex.seatNo ? ' · 座位 ' + esc(ex.seatNo) : ''}${ex.sessionCode ? ' · 场次 ' + esc(ex.sessionCode) : ''}</span></div>
          <span class="badge" style="--h:4">${esc(st.label)}</span>
        </div>
      </div>`;
    }).join('') + `</div>`;
  }

  html += `<div class="section-label">今天的安排</div>`;
  if (!list.length) {
    html += `<div class="card empty"><span class="big">🎉</span>今天没有课程或自建任务</div>`;
  } else {
    html += `<div class="card">` + list.map(c => {
      const r = periodRange(c.start, c.span);
      const h = courseHue(c);
      const on = nx && nx.c.id === c.id;
      const done = c.custom && isCourseDoneOn(c, ds);
      return `<div class="rowitem${done ? ' is-done' : ''}" data-tdetail="${c.id}" data-tdate="${ds}" style="cursor:pointer">
        <div class="timebox"><b>${r.s}</b>${r.e}</div>
        <div class="barwrap" style="--h:${h}"></div>
        <div class="rowmain">
          <div class="rowtitle">${esc(c.name)}</div>
          <div class="rowmeta">第 ${c.start}–${c.start + c.span - 1} 节${c.room ? ' · ' + esc(c.room) : ''}${c.teacher ? ' · ' + esc(c.teacher) : ''}</div>
          ${c.custom ? `<span class="badge" style="--h:${h}">${done ? '✓ 已完成' : '自建任务'}</span>` : ''}
          ${on ? `<span class="badge" style="--h:${h}">${nx.ongoing ? '进行中' : '即将开始'}</span>` : ''}
        </div>
        ${c.custom ? `<button class="checkbtn${done ? ' on' : ''}" data-course-toggle="${c.id}" data-tdate="${ds}" title="标记完成">✓</button>` : ''}
      </div>`;
    }).join('') + `</div>`;
  }

  if (evs.length) {
    html += `<div class="section-label">今天的日程</div><div class="card">` + evs.map(e => {
      const done = isEventDoneOn(e, ds);
      return `<div class="rowitem${done ? ' is-done' : ''}">
        <div class="timebox"><b>${esc(e.start || '全天')}</b>${esc(e.end || '')}</div>
        <div class="rowmain" data-ev-edit="${e.id}" style="cursor:pointer">
          <div class="rowtitle">${esc(e.title)}</div>
          ${e.note ? `<div class="rowmeta">${esc(e.note)}</div>` : ''}
        </div>
        <button class="checkbtn${done ? ' on' : ''}" data-ev-toggle="${e.id}" data-tdate="${ds}" title="标记完成">✓</button>
      </div>`;
    }).join('') + `</div>`;
  }

  if (upcomingExams.length) {
    html += `<div class="section-label" style="display:flex;justify-content:space-between;align-items:center">
      <span>近期考试预告（14天内）</span>
      <button style="color:var(--accent);font-size:12px;font-weight:500" id="today-go-exams">全部考试 ›</button>
    </div>
    <div class="card">` + upcomingExams.slice(0, 3).map(({ ex, st }) => {
      const dObj = parseYmd(ex.date);
      const wd = WEEK_CN[(dObj.getDay() + 6) % 7];
      const badge = examCampusBadgeHtml(ex.examCampus);
      return `<div class="rowitem" data-exam-detail="${esc(ex.id)}" style="cursor:pointer">
        <div class="timebox"><b>${esc(ex.date.slice(5).replace('-', '/'))}</b>周${wd}</div>
        <div class="barwrap" style="--h:4"></div>
        <div class="rowmain">
          <div class="rowtitle">${esc(ex.name)}</div>
          <div class="rowmeta" style="display:flex;align-items:center;gap:5px;flex-wrap:wrap"><span>${esc(ex.start || '')}${ex.end ? '–' + esc(ex.end) : ''}</span>${badge}<span>${esc(ex.room || '考场待定')}</span></div>
        </div>
        <span class="exam-cd ${st.cls}" style="align-self:center">${esc(st.label)}</span>
      </div>`;
    }).join('') + `</div>`;
  }
  $('#todayBody').innerHTML = html;
}

/* ---------- 强智教务考试时间解析与标准化 ---------- */
function parseExamTimeRange(raw) {
  const s = String(raw || '').trim();
  if (!s) return { date: '', start: '', end: '' };
  const m = /(\d{4})[-年/.](\d{1,2})[-月/.](\d{1,2})[^\d]*(\d{1,2}:\d{2})\s*[~～\-–至]\s*(\d{1,2}:\d{2})/.exec(s);
  if (m) {
    const sh = m[4].split(':'), eh = m[5].split(':');
    return {
      date: `${m[1]}-${pad(+m[2])}-${pad(+m[3])}`,
      start: `${pad(+sh[0])}:${pad(+sh[1])}`,
      end: `${pad(+eh[0])}:${pad(+eh[1])}`
    };
  }
  const md = /(\d{4})[-年/.](\d{1,2})[-月/.](\d{1,2})/.exec(s);
  if (md) {
    return { date: `${md[1]}-${pad(+md[2])}-${pad(+md[3])}`, start: '', end: '' };
  }
  return { date: '', start: '', end: '' };
}

function normalizeJwxtExams(payload) {
  const term = String(payload.term || defaultAcademicTerm());
  const out = [];
  const seen = new Set();

  (Array.isArray(payload.unified) ? payload.unified : []).forEach((it, idx) => {
    if (!it || typeof it !== 'object') return;
    const name = String(it.kskcmc || it.kc_mc || '').trim();
    if (!name) return;
    const rawTime = String(it.kssj || '').trim();
    const tm = parseExamTimeRange(rawTime);
    const key = String(it.kw0410id || it.kw0413id || (it.kch + '|' + rawTime + '|' + name) || ('u' + idx));
    if (seen.has(key)) return;
    seen.add(key);
    out.push({
      id: key,
      kind: 'unified',
      term,
      courseCode: String(it.kch || '').trim(),
      name,
      rawTime,
      date: tm.date,
      start: tm.start,
      end: tm.end,
      room: String(it.js_mc || '').trim(),
      examCampus: String(it.ksxq || '').trim(),
      homeCampus: String(it.xqmc || '').trim(),
      teacher: String(it.jsxm || '').trim(),
      seatNo: String(it.zwh || '').trim(),
      ticketNo: String(it.zkzh || '').trim(),
      sessionCode: String(it.ksccmc || '').trim(),
      examType: '统考安排',
      weekInfo: '',
      remark: String(it.bzywmc || '').trim()
    });
  });

  (Array.isArray(payload.inclass) ? payload.inclass : []).forEach((it, idx) => {
    if (!it || typeof it !== 'object') return;
    const name = String(it.kc_mc || it.kskcmc || '').trim();
    if (!name) return;
    const rawTime = String(it.kssj || '').trim();
    const tm = parseExamTimeRange(rawTime);
    const wk = [
      it.kszc ? ('第' + it.kszc + '周') : '',
      it.ksxq ? ('星期' + it.ksxq) : '',
      it.ksjc ? ('第' + it.ksjc + '节') : ''
    ].filter(Boolean).join(' ');
    const key = String(it.kw0410id || it.id || ('stk|' + (it.kch || '') + '|' + (rawTime || wk) + '|' + name) || ('s' + idx));
    if (seen.has(key)) return;
    seen.add(key);
    out.push({
      id: key,
      kind: 'inclass',
      term,
      courseCode: String(it.kch || '').trim(),
      name,
      rawTime: rawTime || wk,
      date: tm.date,
      start: tm.start,
      end: tm.end,
      room: String(it.js_mc || '').trim(),
      examCampus: '',
      homeCampus: '',
      teacher: String(it.jkls || it.jsxm || '').trim(),
      seatNo: String(it.zwh || '').trim(),
      ticketNo: '',
      sessionCode: '',
      examType: String(it.ks_mc || '随堂考试').trim(),
      weekInfo: wk,
      remark: String(it.stkbz || '').trim()
    });
  });

  out.sort((a, b) => {
    if (a.date && b.date) return a.date.localeCompare(b.date) || (a.start || '').localeCompare(b.start || '');
    if (a.date) return -1;
    if (b.date) return 1;
    return a.name.localeCompare(b.name);
  });
  return out;
}

function applyImportedExams(rawText, options = {}) {
  const silent = !!options.silent;
  state.examSyncing = false;
  jsDiag((silent ? 'silentExam ' : 'importExam ') + '收到 ' + (rawText || '').length + ' 字节');
  let payload;
  try {
    payload = JSON.parse(rawText);
  } catch (e) {
    if (silent) return fallbackToInteractiveExam('返回非 JSON', options.term);
    if (state.tab === 'agenda') renderAgenda();
    toast('考试数据解析失败');
    return;
  }
  if (payload.needLogin) {
    if (silent) return fallbackToInteractiveExam(payload.reason || '未登录教务系统', options.term);
    if (state.tab === 'agenda') renderAgenda();
    toast('尚未完成教务登录，请在登录页登录后重试', 2600);
    return;
  }
  if (payload.fatal) {
    if (silent) return fallbackToInteractiveExam(payload.fatal, options.term);
    if (state.tab === 'agenda') renderAgenda();
    toast('读取考试失败：' + payload.fatal, 2800);
    return;
  }

  const list = normalizeJwxtExams(payload);
  const now = new Date();
  data.exams = list;
  data.examTerm = String(payload.term || options.term || data.examTerm || defaultAcademicTerm());
  if (Array.isArray(payload.terms) && payload.terms.length) {
    data.examTerms = payload.terms;
  } else if (!data.examTerms || !data.examTerms.length) {
    data.examTerms = recentAcademicTerms(data.examTerm);
  }
  data.examUpdatedAt = `${pad(now.getMonth() + 1)}-${pad(now.getDate())} ${pad(now.getHours())}:${pad(now.getMinutes())}`;
  state.agendaSub = 'exams';
  save();
  if (state.tab !== 'agenda') {
    switchTab('agenda');
  } else {
    updateAgendaHeaderSub();
    renderAgenda();
  }
  toast(list.length
    ? `✓ 已更新 ${data.examTerm} 考试安排（共 ${list.length} 场）`
    : `已查询 ${data.examTerm} 学期：教务暂无已发布考试安排`, 2600);
}

function fallbackToInteractiveExam(reason, term) {
  jsDiag('静默抓取考试回退交互式 WebVPN 登录: ' + reason);
  state.examSyncing = false;
  if (state.tab === 'agenda') renderAgenda();
  if (window.Android && window.Android.openExamPortal) {
    toast('教务尚未登录或会话已过期，请登录一次自动抓取…', 2400);
    window.Android.openExamPortal(term || data.examTerm || '');
  } else {
    toast('教务考试抓取需在 Android 安装版 App 内使用');
  }
}

function triggerExamSync(forceInteractive, explicitTerm) {
  const targetTerm = explicitTerm !== undefined ? explicitTerm : (data.examTerm || '');
  if (typeof window.Android === 'undefined' || !window.Android.openExamPortal) {
    toast('教务考试实时查询需在 Android 安装版 App 内使用（可在设置加载示例体验）', 2600);
    return;
  }
  if (!forceInteractive && data.prefs && data.prefs.silentRefresh !== false && window.Android.silentSyncExams) {
    if (state.examSyncing) return;
    state.examSyncing = true;
    if (state.tab === 'agenda') renderAgenda();
    toast('正在连接教务系统拉取考试安排…', 2400);
    try {
      window.Android.silentSyncExams(targetTerm);
      return;
    } catch (e) {
      state.examSyncing = false;
    }
  }
  window.Android.openExamPortal(targetTerm);
}

function updateAgendaHeaderSub() {
  if (state.tab !== 'agenda') return;
  const sub = $('#barSub');
  if (!sub) return;
  if (state.agendaSub === 'exams') {
    sub.textContent = (data.examTerm || defaultAcademicTerm()) + ' 学期 · 强智教务考试安排查询';
  } else {
    sub.textContent = '个人待办日程与教务考试安排';
  }
}

/* ---------- 「日程」主视图（含「我的日程」与「考试信息」双子栏） ---------- */
function renderAgenda() {
  updateAgendaHeaderSub();
  const examCount = Array.isArray(data.exams) ? data.exams.length : 0;
  const evCount = Array.isArray(data.events) ? data.events.length : 0;
  const isExams = state.agendaSub === 'exams';

  let html = `<div class="subtabs" role="tablist">
    <button class="subtab ${!isExams ? 'on' : ''}" data-agenda-sub="events" role="tab">
      <span>我的日程</span>
      ${evCount ? `<span class="subtab-pill">${evCount}</span>` : ''}
    </button>
    <button class="subtab ${isExams ? 'on' : ''}" data-agenda-sub="exams" role="tab">
      <span>考试信息</span>
      ${examCount ? `<span class="subtab-pill">${examCount}</span>` : ''}
    </button>
  </div>`;

  if (isExams) {
    html += renderExamSubView();
    $('#agendaBody').innerHTML = html;
    const sel = $('#exam-term-sel');
    if (sel) {
      sel.onchange = () => {
        data.examTerm = sel.value;
        save();
        updateAgendaHeaderSub();
        if (typeof window.Android !== 'undefined' && window.Android.openExamPortal) {
          triggerExamSync(false, sel.value);
        } else {
          renderAgenda();
        }
      };
    }
    return;
  }

  const start = new Date();
  const todayStr = ymd(start);
  const end7Str = ymd(addDays(start, 6));
  const days = [];
  for (let i = 0; i < 7; i++) days.push(addDays(start, i));

  const showInGrid = !!(data.prefs && data.prefs.agendaInGrid);
  html += `<div class="card" style="display:flex;align-items:center;justify-content:space-between;gap:10px">
      <div>
        <div class="li-title">我的日程</div>
        <div class="li-sub">共 ${data.events.length} 条 · 周课表联动已${showInGrid ? '开启' : '关闭'}</div>
      </div>
      <div style="display:flex;gap:6px">
        <button class="chip sm ${showInGrid ? 'on' : ''}" id="btn-toggle-aggrid" title="在周课表网格同步显示带时间的日程">周表联动</button>
        <button class="btn primary" style="width:auto;padding:0 14px;height:34px;font-size:13px" id="ev-add">+ 新建</button>
      </div>
    </div>`;

  let any = false;
  days.forEach(d => {
    const ds = ymd(d);
    const evs = data.events.filter(e => eventOnDate(e, d)).sort((a, b) => (a.start || '').localeCompare(b.start || ''));
    if (!evs.length) return;
    any = true;
    const label = sameDay(d, start) ? '今天' : (sameDay(d, addDays(start, 1)) ? '明天' : `周${WEEK_CN[(d.getDay() + 6) % 7]}`);
    html += `<div class="section-label">${label} · ${d.getMonth() + 1}月${d.getDate()}日</div><div class="card">` +
      evs.map(e => {
        const done = isEventDoneOn(e, ds);
        return `<div class="ev${done ? ' is-done' : ''}">
          <button class="checkbtn${done ? ' on' : ''}" data-ev-toggle="${e.id}" data-tdate="${ds}">✓</button>
          <div class="ev-body" data-ev-edit="${e.id}" style="cursor:pointer">
            <div class="ev-title">${esc(e.title)}</div>
            <div class="ev-meta">${esc(e.start || '全天')}${e.end ? ' – ' + esc(e.end) : ''}${e.repeat === 'weekly' ? ' · 每周' : ''}${e.note ? ' · ' + esc(e.note) : ''}</div>
          </div>
          <div class="ev-actions">
            <button class="iconbtn" data-ev-edit="${e.id}">✎</button>
            <button class="iconbtn" data-ev-del="${e.id}">✕</button>
          </div>
        </div>`;
      }).join('') + `</div>`;
  });

  const futureOnce = data.events
    .filter(e => e.repeat !== 'weekly' && e.date && e.date > end7Str)
    .sort((a, b) => a.date.localeCompare(b.date) || (a.start || '').localeCompare(b.start || ''));
  if (futureOnce.length) {
    any = true;
    html += `<div class="section-label">7 天以后（${futureOnce.length} 条）</div><div class="card">` +
      futureOnce.map(e => {
        const done = isEventDoneOn(e, e.date);
        return `<div class="ev${done ? ' is-done' : ''}">
          <button class="checkbtn${done ? ' on' : ''}" data-ev-toggle="${e.id}" data-tdate="${e.date}">✓</button>
          <div class="ev-body" data-ev-edit="${e.id}" style="cursor:pointer">
            <div class="ev-title">${esc(e.title)}</div>
            <div class="ev-meta">${esc(e.date.slice(5).replace('-', '/'))} ${esc(e.start || '全天')}${e.end ? ' – ' + esc(e.end) : ''}${e.note ? ' · ' + esc(e.note) : ''}</div>
          </div>
          <div class="ev-actions">
            <button class="iconbtn" data-ev-edit="${e.id}">✎</button>
            <button class="iconbtn" data-ev-del="${e.id}">✕</button>
          </div>
        </div>`;
      }).join('') + `</div>`;
  }

  const pastPending = data.events
    .filter(e => e.repeat !== 'weekly' && e.date && e.date < todayStr && !isEventDoneOn(e, e.date))
    .sort((a, b) => b.date.localeCompare(a.date));
  if (pastPending.length) {
    any = true;
    html += `<div class="section-label">过往未完成（${pastPending.length} 条）</div><div class="card">` +
      pastPending.map(e => `<div class="ev">
          <button class="checkbtn" data-ev-toggle="${e.id}" data-tdate="${e.date}">✓</button>
          <div class="ev-body" data-ev-edit="${e.id}" style="cursor:pointer">
            <div class="ev-title">${esc(e.title)}</div>
            <div class="ev-meta">${esc(e.date.slice(5).replace('-', '/'))} ${esc(e.start || '全天')}${e.end ? ' – ' + esc(e.end) : ''}${e.note ? ' · ' + esc(e.note) : ''}</div>
          </div>
          <div class="ev-actions">
            <button class="iconbtn" data-ev-edit="${e.id}">✎</button>
            <button class="iconbtn" data-ev-del="${e.id}">✕</button>
          </div>
        </div>`).join('') + `</div>`;
  }

  if (!any) {
    html += `<div class="card empty"><span class="big">📅</span>近期还没有个人日程<br><span class="muted">点右上「+ 新建」添加待办与活动，或切到上方「考试信息」同步教务期末考试安排</span></div>`;
  }

  html += `<div class="section-label">说明</div><div class="card muted" style="font-size:12px">
    日程保存在本机，可随时打勾完成。开启「周表联动」后，填写了具体开始时间的日程会自动映射显示在对应周课表网格上。</div>`;
  $('#agendaBody').innerHTML = html;
}

function renderSingleExamCard(ex, st) {
  let timeLine = ex.rawTime || ex.weekInfo || '时间待定';
  if (ex.date) {
    const dObj = parseYmd(ex.date);
    const wd = WEEK_CN[(dObj.getDay() + 6) % 7];
    const dur = (ex.start && ex.end && hm2min(ex.end) > hm2min(ex.start))
      ? `（${hm2min(ex.end) - hm2min(ex.start)} 分钟）` : '';
    timeLine = `${ex.date}（周${wd}）${ex.start ? (' ' + ex.start + (ex.end ? ' – ' + ex.end : '')) : ''}${dur}`;
  }
  const campusBadge = examCampusBadgeHtml(ex.examCampus);
  const kvs = [];
  kvs.push(`<span class="exam-kv">座位 <b>${esc(ex.seatNo || '待排座')}</b></span>`);
  if (ex.sessionCode) kvs.push(`<span class="exam-kv">场次 <b>${esc(ex.sessionCode)}</b></span>`);
  if (ex.teacher) kvs.push(`<span class="exam-kv">教师 <b>${esc(ex.teacher)}</b></span>`);
  if (ex.ticketNo) kvs.push(`<span class="exam-kv">准考证 <b>${esc(ex.ticketNo)}</b></span>`);
  if (ex.kind === 'inclass' && ex.examType) kvs.push(`<span class="exam-kv">类型 <b>${esc(ex.examType)}</b></span>`);

  return `<div class="exam-card ${st.cls}" data-exam-detail="${esc(ex.id)}">
    <div class="exam-head">
      <div class="exam-title">${esc(ex.name)}</div>
      <span class="exam-cd ${st.cls}">${esc(st.label)}</span>
    </div>
    <div class="exam-time">${esc(timeLine)}</div>
    <div class="exam-loc">
      ${campusBadge}
      <span>${esc(ex.room || '具体考场待教务公布')}</span>
    </div>
    <div class="exam-tags">${kvs.join('')}</div>
  </div>`;
}

function renderExamSubView() {
  const curTerm = data.examTerm || defaultAcademicTerm();
  const termList = (Array.isArray(data.examTerms) && data.examTerms.length)
    ? data.examTerms.slice() : recentAcademicTerms(curTerm);
  if (termList.indexOf(curTerm) < 0) termList.unshift(curTerm);

  const showExamGrid = !data.prefs || data.prefs.examInGrid !== false;
  const exams = Array.isArray(data.exams) ? data.exams : [];
  const enriched = exams.map(ex => ({ ex, st: examStatusInfo(ex) }));
  const upcoming = enriched.filter(x => !x.st.finished);
  const finished = enriched.filter(x => x.st.finished);

  let html = `<div class="card">
    <div style="display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap">
      <div style="display:flex;align-items:center;gap:8px">
        <select id="exam-term-sel" class="exam-term-sel" aria-label="选择学年学期">
          ${termList.map(t => `<option value="${esc(t)}" ${t === curTerm ? 'selected' : ''}>${esc(t)}</option>`).join('')}
        </select>
        <button class="chip sm ${showExamGrid ? 'on' : ''}" id="btn-toggle-examgrid" title="在考试周的周课表网格上自动标出考试">周表联动</button>
      </div>
      <button class="btn primary" id="btn-sync-exams" style="width:auto;padding:0 14px;height:34px;font-size:13px" ${state.examSyncing ? 'disabled' : ''}>
        ${state.examSyncing ? '查询中…' : '同步教务'}
      </button>
    </div>
    <div style="display:flex;align-items:center;justify-content:space-between;margin-top:8px;font-size:11.5px;color:var(--sub)">
      <span>${data.examUpdatedAt ? ('上次同步：' + esc(data.examUpdatedAt) + ' · 共 ' + exams.length + ' 场') : '通过学校 WebVPN 自动单点登录强智教务查询'}</span>
      <button style="color:var(--accent);font-size:11.5px;font-weight:500" id="btn-open-exam-web">重新登录抓取 ›</button>
    </div>
  </div>`;

  if (upcoming.length && upcoming[0].ex.date) {
    const nx = upcoming[0];
    const loc = [formatCampusLabel(nx.ex.examCampus), nx.ex.room || '考场待定'].filter(Boolean).join(' · ');
    const heroTone = nx.st.daysLeft <= 2 ? 'hero-warn' : '';
    html += `<div class="hero ${heroTone}" data-exam-detail="${esc(nx.ex.id)}" style="cursor:pointer">
      <div class="h-day">
        <span>最近一场考试 · ${esc(nx.ex.date)}${nx.ex.start ? (' ' + esc(nx.ex.start) + '–' + esc(nx.ex.end || '')) : ''}</span>
        <span class="ck-pill">${esc(nx.st.label)}</span>
      </div>
      <div class="h-main">${esc(nx.ex.name)}</div>
      <div class="h-sub">${esc(loc)}${nx.ex.seatNo ? (' · 座位号 ' + esc(nx.ex.seatNo)) : ' · 考前可点「同步教务」刷新排座号'}</div>
    </div>`;
  }

  if (!exams.length) {
    html += `<div class="card empty">
      <span class="big">📝</span>
      ${data.examUpdatedAt ? '该学期暂未查到已发布的考试安排' : '还没有同步教务考试信息'}
      <div class="muted" style="margin-top:6px">
        点击上方「同步教务」，若尚未登录会自动打开学校 WebVPN 统一身份认证，登录一次即可校内外免密拉取本学期统考与随堂考试安排。
      </div>
    </div>`;
  } else {
    if (upcoming.length) {
      html += `<div class="section-label">待考科目（${upcoming.length} 场）</div>`;
      html += upcoming.map(x => renderSingleExamCard(x.ex, x.st)).join('');
    }
    if (finished.length) {
      html += `<div class="section-label">已结束（${finished.length} 场）</div>`;
      html += finished.map(x => renderSingleExamCard(x.ex, x.st)).join('');
    }
  }

  html += `<div class="section-label">说明</div>
  <div class="card muted" style="font-size:12px;line-height:1.65">
    数据同步自强智教务「考试安排查询」与「随堂考试查询」并保存在本机离线可用。开启「周表联动」后，考试会自动以红色「考试」角标显示在对应考试周的周课表与系统日历导出（.ics）中。
  </div>`;
  return html;
}
