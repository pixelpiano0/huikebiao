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
    .filter(x => !x.st.finished && x.ex.date && x.ex.date > ds && x.st.daysLeft <= 60)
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
      const sTxt = c.exactStart || r.s;
      const eTxt = c.exactEnd || r.e;
      const h = courseHue(c);
      const on = nx && nx.c.id === c.id;
      const done = c.custom && isCourseDoneOn(c, ds);
      const badgeLabel = c.examTaskId ? (done ? '✓ 已考完' : '考试任务') : (done ? '✓ 已完成' : '自建任务');
      return `<div class="rowitem${done ? ' is-done' : ''}" data-tdetail="${c.id}" data-tdate="${ds}" style="cursor:pointer">
        <div class="timebox"><b>${esc(sTxt)}</b>${esc(eTxt)}</div>
        <div class="barwrap" style="--h:${h}"></div>
        <div class="rowmain">
          <div class="rowtitle">${esc(c.name)}</div>
          <div class="rowmeta">第 ${c.start}–${c.start + c.span - 1} 节${c.room ? ' · ' + esc(c.room) : ''}${c.teacher ? ' · ' + esc(c.teacher) : ''}</div>
          ${c.custom ? `<span class="badge" style="--h:${h}">${badgeLabel}</span>` : ''}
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
        <div class="barwrap agenda-bar"></div>
        <div class="rowmain" data-ev-edit="${e.id}" style="cursor:pointer">
          <div class="rowtitle">${esc(e.title)}</div>
          ${e.note ? `<div class="rowmeta">${esc(e.note)}</div>` : ''}
        </div>
        <button class="checkbtn${done ? ' on' : ''}" data-ev-toggle="${e.id}" data-tdate="${ds}" title="标记完成">✓</button>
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
  const quiet = !!options.quiet;
  const stayOnTab = !!options.stayOnTab;
  state.examSyncing = false;
  jsDiag((silent ? 'silentExam ' : 'importExam ') + '收到 ' + (rawText || '').length + ' 字节');
  let payload;
  try {
    payload = JSON.parse(rawText);
  } catch (e) {
    if (quiet) return -1;
    if (silent) return routeToSettingsForRelogin('学校登录状态已过期，请在「设置」最顶端重新登录');
    if (state.tab === 'agenda') renderAgenda();
    toast('学校教务系统返回了异常网页，请检查网络或重新登录', 3000);
    return -1;
  }
  if (payload.needLogin) {
    if (quiet) return -1;
    return routeToSettingsForRelogin('学校登录尚未完成或已过期，请在「设置」最顶端点击登录');
  }
  if (payload.fatal) {
    if (quiet) return -1;
    if (state.tab === 'agenda') renderAgenda();
    const friendly = (typeof humanizeSyncFatal === 'function') ? humanizeSyncFatal(payload.fatal) : payload.fatal;
    toast('同步考试未成功：' + friendly, 3200);
    return -1;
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
  const syncRes = syncExamsToCourseTasks({ forceRestore: true });
  save();
  if (!stayOnTab) {
    if (state.tab !== 'agenda') {
      switchTab('agenda');
    } else {
      updateAgendaHeaderSub();
      renderAgenda();
    }
    setTimeout(() => {
      const sec = $('#my-exams-sec');
      if (sec) sec.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
    }, 50);
  } else if (state.tab === 'agenda') {
    updateAgendaHeaderSub();
    renderAgenda();
  }
  if (!quiet) {
    const taskNote = (syncRes.added + syncRes.updated) > 0 ? '，已作为自建任务写入主课表' : '';
    toast(list.length
      ? `✓ 已更新 ${data.examTerm} 考试（共 ${list.length} 场${taskNote}）`
      : `已查询 ${data.examTerm} 学期：教务暂无已发布考试安排`, 2800);
  }
  return list.length;
}

function triggerExamSync() {
  if (typeof window.Android === 'undefined' || !window.Android.silentSyncExams) {
    toast('教务考试实时查询需在 Android 安装版 App 内使用（可在设置加载示例体验）', 2600);
    return;
  }
  if (state.examSyncing) return;
  state.examSyncing = true;
  if (state.tab === 'agenda') renderAgenda();
  toast('正在连接教务系统刷新考试安排…', 2400);
  try {
    // 始终传空以自动匹配教务系统当前激活的默认学期，换学期后无需手动切换
    window.Android.silentSyncExams('');
  } catch (e) {
    state.examSyncing = false;
    routeToSettingsForRelogin('请在「设置」最顶端点击登录同步教务数据');
  }
}

function updateAgendaHeaderSub() {
  if (state.tab !== 'agenda') return;
  const sub = $('#barSub');
  if (!sub) return;
  sub.textContent = '个人待办日程与教务考试安排';
}

/* ---------- 「日程」主视图（同屏上下直列「我的日程」与「我的考试」，一目了然免切换） ---------- */
function renderAgenda() {
  updateAgendaHeaderSub();

  const start = new Date();
  const todayStr = ymd(start);
  const end7Str = ymd(addDays(start, 6));
  const days = [];
  for (let i = 0; i < 7; i++) days.push(addDays(start, i));

  let html = `<div class="card" style="display:flex;align-items:center;justify-content:space-between;gap:10px">
      <div>
        <div class="li-title">我的日程</div>
        <div class="li-sub">共 ${data.events.length} 条</div>
      </div>
      <button class="btn primary" style="width:auto;padding:0 14px;height:34px;font-size:13px" id="ev-add">+ 新建</button>
    </div>`;

  let any = false;
  days.forEach(d => {
    const ds = ymd(d);
    const evs = data.events.filter(e => eventOnDate(e, d)).sort((a, b) => (a.start || '').localeCompare(b.start || ''));
    if (!evs.length) return;
    any = true;
    const label = sameDay(d, start) ? '今天' : (sameDay(d, addDays(start, 1)) ? '明天' : `周${WEEK_CN[(d.getDay() + 6) % 7]}`);
    html += `<div class="section-label">${label} · ${d.getMonth() + 1}月${d.getDate()}日</div>` +
      evs.map(e => {
        const done = isEventDoneOn(e, ds);
        return `<div class="agenda-card${done ? ' is-done' : ''}">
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
      }).join('');
  });

  const futureOnce = data.events
    .filter(e => e.repeat !== 'weekly' && e.date && e.date > end7Str)
    .sort((a, b) => a.date.localeCompare(b.date) || (a.start || '').localeCompare(b.start || ''));
  if (futureOnce.length) {
    any = true;
    html += `<div class="section-label">7 天以后（${futureOnce.length} 条）</div>` +
      futureOnce.map(e => {
        const done = isEventDoneOn(e, e.date);
        return `<div class="agenda-card${done ? ' is-done' : ''}">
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
      }).join('');
  }

  const pastPending = data.events
    .filter(e => e.repeat !== 'weekly' && e.date && e.date < todayStr && !isEventDoneOn(e, e.date))
    .sort((a, b) => b.date.localeCompare(a.date));
  if (pastPending.length) {
    any = true;
    html += `<div class="section-label">过往未完成（${pastPending.length} 条）</div>` +
      pastPending.map(e => `<div class="agenda-card">
          <button class="checkbtn" data-ev-toggle="${e.id}" data-tdate="${e.date}">✓</button>
          <div class="ev-body" data-ev-edit="${e.id}" style="cursor:pointer">
            <div class="ev-title">${esc(e.title)}</div>
            <div class="ev-meta">${esc(e.date.slice(5).replace('-', '/'))} ${esc(e.start || '全天')}${e.end ? ' – ' + esc(e.end) : ''}${e.note ? ' · ' + esc(e.note) : ''}</div>
          </div>
          <div class="ev-actions">
            <button class="iconbtn" data-ev-edit="${e.id}">✎</button>
            <button class="iconbtn" data-ev-del="${e.id}">✕</button>
          </div>
        </div>`).join('');
  }

  if (!any) {
    html += `<div class="card empty" style="padding:18px 16px"><span class="big" style="font-size:22px;margin-bottom:4px">📅</span>近期还没有个人日程<br><span class="muted">点上方「+ 新建」添加待办、DDL 或社团活动</span></div>`;
  }

  // 下半部分直接同屏展示「我的考试」分区
  html += renderMyExamsSection();

  html += `<div class="section-label">说明</div><div class="card muted" style="font-size:12px;line-height:1.65">
    日程与教务考试信息均保存在本机离线可用。带具体时间的个人日程与教务考试安排均会自动换算节次，同步显示到主课表与桌面小组件。</div>`;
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
  const inTask = (data.courses || []).some(c => c.examTaskId === ex.id);
  if (inTask) kvs.push(`<span class="exam-kv" style="color:var(--ok);background:rgba(22,163,74,.11)">✓ 已加入主课表任务</span>`);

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

function renderMyExamsSection() {
  const curTerm = data.examTerm || defaultAcademicTerm();
  const exams = Array.isArray(data.exams) ? data.exams : [];
  const enriched = exams.map(ex => ({ ex, st: examStatusInfo(ex) }));
  const upcoming = enriched.filter(x => !x.st.finished);
  const finished = enriched.filter(x => x.st.finished);

  let html = `<div id="my-exams-sec" class="card" style="margin-top:14px;display:flex;align-items:center;justify-content:space-between;gap:10px">
    <div>
      <div class="li-title">我的考试</div>
      <div class="li-sub">${esc(curTerm)} · 共 ${exams.length} 场${data.examUpdatedAt ? (' · ' + esc(data.examUpdatedAt)) : ''}</div>
    </div>
    <button class="btn primary" id="btn-sync-exams" style="width:auto;padding:0 14px;height:34px;font-size:13px;flex:0 0 auto" ${state.examSyncing ? 'disabled' : ''}>
      ${state.examSyncing ? '查询中…' : '从教务同步'}
    </button>
  </div>`;

  if (!exams.length) {
    html += `<div class="card empty" style="padding:18px 16px">
      <span class="big" style="font-size:22px;margin-bottom:4px">📝</span>
      ${data.examUpdatedAt ? '本学期暂未查到已发布的考试安排' : '还没有同步教务考试信息'}
      <div class="muted" style="margin-top:4px">
        点上方「从教务同步」即可通过学校 WebVPN 免密单点登录抓取本学期统考与随堂考试安排
      </div>
    </div>`;
  } else {
    if (upcoming.length) {
      html += upcoming.map(x => renderSingleExamCard(x.ex, x.st)).join('');
    }
    if (finished.length) {
      html += `<div class="section-label">已考完（${finished.length} 场）</div>`;
      html += finished.map(x => renderSingleExamCard(x.ex, x.st)).join('');
    }
  }
  return html;
}
