/* ================= 03. 周课表视图、跟手翻页与上滑任务小表 ================= */
function courseDateRange() {
  const ds = [];
  data.courses.forEach(c => (c.dates || []).forEach(d => ds.push(d)));
  if (!ds.length) return null;
  ds.sort();
  return { from: ds[0], to: ds[ds.length - 1] };
}

function maxTeachingWeek() {
  let m = 20; // 标准学期含第 19–20 考试周，确保结课后的期末考试周在跳周面板中始终可见
  if (data.weekMap) {
    Object.keys(data.weekMap).forEach(k => { const v = +data.weekMap[k]; if (v > m) m = v; });
  }
  if (data.teachWeek && data.teachWeek.week > m) m = data.teachWeek.week;
  return m || 25;
}

function weekStartFor(offset) {
  return addDays(mondayOf(new Date()), offset * 7);
}

/** 门户有记录优先查表；否则按锚点推算并限制在 1..本学期最大周 */
function teachingWeekOf(offset) {
  const mon = ymd(weekStartFor(offset));
  if (data.weekMap && data.weekMap[mon]) return +data.weekMap[mon];
  if (!data.teachWeek || !data.teachWeek.week) return null;
  const diff = Math.round((weekStartFor(offset) - parseYmd(data.teachWeek.anchor)) / (7 * 86400000));
  const n = data.teachWeek.week + diff;
  if (n < 1 || n > maxTeachingWeek()) return null;
  return n;
}

function updateWeekBar() {
  const mon = weekStartFor(state.weekOffset);
  const tw = teachingWeekOf(state.weekOffset);
  $('#barTitle').textContent = tw ? `第 ${tw} 周`
    : (state.weekOffset === 0 ? '本周课表'
      : (state.weekOffset < 0 ? `前 ${-state.weekOffset} 周` : `后 ${state.weekOffset} 周`));
  $('#btnThisWeek').classList.toggle('hidden', state.weekOffset === 0);
  const e = addDays(mon, 6);
  $('#barSub').textContent = `${mon.getMonth() + 1}/${mon.getDate()} – ${e.getMonth() + 1}/${e.getDate()}` +
    (state.weekOffset === 0 ? ' · 今天' : '');
}

function buildWeekPane(offset) {
  const mon = weekStartFor(offset);
  const today = new Date();
  const pane = document.createElement('div');
  pane.className = 'weekpane';

  const head = document.createElement('div');
  head.className = 'weekhead';
  head.innerHTML = '<div class="wh-spacer"></div>' + WEEK_CN.map((w, i) => {
    const d = addDays(mon, i);
    return `<div class="wh-day ${sameDay(d, today) ? 'today' : ''}"><b>${w}</b><span>${d.getMonth() + 1}/${d.getDate()}</span></div>`;
  }).join('');
  pane.appendChild(head);

  const agendaItems = agendaEventsForWeek(mon);
  if (!data.courses.length && !agendaItems.length) {
    const box = document.createElement('div');
    box.className = 'wrap';
    box.innerHTML = `<div class="card empty" style="padding:32px 18px 26px">
      <span class="big">📚</span>
      还没有课表
      <div class="muted" style="margin-top:6px">从学校门户自动导入，或先加载示例数据体验新功能</div>
      <div style="display:flex;gap:10px;margin-top:18px">
        <button class="btn primary" id="empty-import">从门户导入</button>
        <button class="btn" id="empty-add">手动添加</button>
      </div>
      <div style="margin-top:10px">
        <button class="btn" id="empty-demo" style="height:34px;font-size:12.5px;color:var(--sub)">✨ 加载示例课表与日程（体验用）</button>
      </div>
    </div>`;
    pane.appendChild(box);
    return pane;
  }

  // 按真实钟点排版：每节 57px 格子，午休 / 晚饭压成 20px 细带
  const rows = [];
  data.periods.forEach((p, i) => {
    if (i > 0) {
      const gap = hm2min(p.s) - hm2min(data.periods[i - 1].e);
      if (gap >= 60) rows.push({ gap, label: gap >= 100 ? '午休' : '晚饭' });
    }
    rows.push({ p });
  });
  const rowOf = {};
  rows.forEach((r, i) => { if (r.p) rowOf[r.p.n] = i + 1; });

  const g = document.createElement('div');
  g.className = 'grid';
  g.style.gridTemplateRows = rows.map(r => (r.gap ? '20px' : '57px')).join(' ');

  rows.forEach((r, i) => {
    if (r.gap) {
      const el = document.createElement('div');
      el.className = 'gaprow';
      el.style.gridRow = i + 1;
      el.innerHTML = `<span>${r.label}</span>`;
      g.appendChild(el);
      return;
    }
    const p = r.p;
    if (i > 0) {
      const line = document.createElement('div');
      line.className = 'rowline';
      line.style.gridRow = i + 1;
      g.appendChild(line);
    }
    const t = document.createElement('div');
    t.className = 'tcell';
    t.style.gridRow = i + 1;
    t.innerHTML = `<b>${p.n}</b><i>${p.s}</i>`;
    g.appendChild(t);
  });

  const weekStartStr = ymd(mon), weekEndStr = ymd(addDays(mon, 6));
  // 浅拷贝本页课程项，避免三页预渲染时互相覆盖 __group / __n 闭包属性
  const weekItems = data.courses
    .filter(c => courseInWeek(c, weekStartStr, weekEndStr))
    .map(c => Object.assign({}, c))
    .concat(agendaItems);

  let shownCount = 0;
  const byDay = {};
  weekItems.forEach(c => { (byDay[c.day] = byDay[c.day] || []).push(c); });

  Object.keys(byDay).forEach(function (day) {
    const list = byDay[day].sort((a, b) => a.start - b.start || b.span - a.span);
    let cluster = [], clusterEnd = -1, lanes = [];
    const flush = function () {
      if (!cluster.length) return;
      const L = lanes.length;
      const groupRefs = cluster.map(c => ({
        kind: c.fromExam ? 'exam' : (c.fromAgenda ? 'agenda' : 'course'),
        id: c.fromExam ? c.examId : (c.fromAgenda ? c.eventId : c.id),
        date: ymd(addDays(mon, (c.day || 1) - 1))
      }));
      // 仅当「起始节次相同」时文字位置重合，才合并显示为「xxx 等n个」
      const byStart = {};
      cluster.forEach(c => { (byStart[c.start] = byStart[c.start] || []).push(c); });
      Object.keys(byStart).forEach(function (k) {
        const grp = byStart[k];
        let top = grp[grp.length - 1];
        for (let i = grp.length - 1; i >= 0; i--) {
          if (grp[i].fromExam || grp[i].custom || grp[i].fromAgenda) { top = grp[i]; break; }
        }
        grp.forEach(c => { c.__n = grp.length; c.__isTop = (c === top); });
      });
      cluster.forEach(c => {
        c.__lanes = L;
        c.__group = groupRefs;
      });
      cluster = [];
      lanes = [];
    };
    list.forEach(function (c) {
      const end = c.start + c.span - 1;
      if (cluster.length && c.start > clusterEnd) flush();
      if (!cluster.length) clusterEnd = -1;
      clusterEnd = Math.max(clusterEnd, end);
      let lane = -1;
      for (let i = 0; i < lanes.length; i++) {
        if (lanes[i].end < c.start) { lane = i; break; }
      }
      if (lane === -1) { lane = lanes.length; lanes.push({ end }); }
      lanes[lane].end = Math.max(lanes[lane].end, end);
      c.__lane = lane;
      cluster.push(c);
    });
    flush();
  });

  weekItems.forEach(c => {
    shownCount++;
    const startRow = rowOf[c.start];
    const lastN = Math.min(c.start + c.span - 1, data.periods.length);
    const endRow = rowOf[lastN];
    if (!startRow || !endRow) return;
    const span = endRow - startRow + 1;
    const r0 = periodRange(c.start, c.span);
    const dur = hm2min(r0.e) - hm2min(r0.s);
    const h = courseHue(c);
    const cellDate = ymd(addDays(mon, (c.day || 1) - 1));
    const isDone = c.fromAgenda
      ? isEventDoneOn({ doneDates: c.doneDates }, cellDate)
      : (c.custom && isCourseDoneOn(c, cellDate));

    const el = document.createElement('div');
    const isExamTask = !!(c.fromExam || c.examTaskId);
    el.className = 'course' +
      (span <= 1 ? ' short' : '') +
      (c.custom ? ' custom' : '') +
      (c.fromAgenda ? ' from-agenda' : '') +
      (isExamTask ? ' from-exam' : '') +
      (isDone ? ' is-done' : '');
    el.style.setProperty('--h', h);
    el.style.gridColumn = c.day + 1;
    el.style.gridRow = `${startRow} / span ${span}`;
    if (isExamTask) el.style.zIndex = '22';
    else if (c.custom || c.fromAgenda) el.style.zIndex = '20';
    const merged = c.__n > 1;
    if (merged) {
      el.classList.add('stacked');
      if (!c.__isTop) el.classList.add('mute');
    }
    el.dataset.id = c.id;
    const shownName = (merged && c.__isTop) ? `${c.name} 等${c.__n}个` : c.name;
    let tagHtml = '';
    if (isDone) tagHtml = '<div class="ctag done-tag">✓ 完成</div>';
    else if (isExamTask) tagHtml = '<div class="ctag exam-tag">考试</div>';
    else if (c.fromAgenda) tagHtml = '<div class="ctag agenda-tag">日程</div>';
    else if (c.custom) tagHtml = '<div class="ctag">任务</div>';

    const endLabel = c.exactEnd || ((c.fromExam && c.examId)
      ? ((data.exams.find(x => x.id === c.examId) || {}).end || r0.e)
      : r0.e);
    el.innerHTML = `<div class="cbody"><div class="cname">${esc(shownName)}</div>` +
      (c.room ? `<div class="croom">${esc(c.room)}</div>` : '') +
      (span >= 3 && !isExamTask ? `<div class="cdur">${dur} 分钟</div>` : '') +
      tagHtml +
      `</div><div class="cend">${esc(endLabel)}</div>`;

    el.addEventListener('click', () => {
      if (window.__lastSwipe && Date.now() - window.__lastSwipe < 350) return;
      if (c.__group && c.__group.length > 1) openGroupDetail(c.__group);
      else if (c.fromExam) openExamDetail(c.examId);
      else if (c.fromAgenda) openEventDetail(c.eventId, cellDate);
      else openCourseDetail(c.id, cellDate);
    });
    g.appendChild(el);
  });

  const dated = data.courses.filter(c => c.dates && c.dates.length);
  if (!shownCount && dated.length) {
    const all = dated.reduce((acc, c) => acc.concat(c.dates), []).sort();
    const el = document.createElement('div');
    el.className = 'weekempty';
    el.style.gridRow = '2 / span 3';
    el.textContent = `这一周没有课 · 已导入 ${all[0].slice(5)} 至 ${all[all.length - 1].slice(5)} 的课表`;
    g.appendChild(el);
  }

  if (offset === 0) {
    const line = document.createElement('div');
    line.className = 'nowrow';
    line.title = '现在';
    line.__rowOf = rowOf;
    g.appendChild(line);
    placeNowLine(line);
    nowLineEl = line;
  }

  pane.appendChild(g);
  const hint = document.createElement('div');
  hint.className = 'pullhint';
  hint.textContent = '↑ 上滑查看本周我的任务';
  pane.appendChild(hint);
  return pane;
}

/* ---------- rAF 可打断三页轨道翻页 ---------- */
let pagerTx = 0;
let pagerW = 0;
let pagerAnim = null;

function applyTx(v) {
  pagerTx = v;
  const track = $('#weekTrack');
  if (track) track.style.transform = 'translateX(' + v.toFixed(2) + 'px)';
}

function cancelAnim() {
  if (pagerAnim) { cancelAnimationFrame(pagerAnim); pagerAnim = null; }
}

function animateTx(to, dur, done) {
  cancelAnim();
  const from = pagerTx;
  const t0 = performance.now();
  const step = function (now) {
    const p = Math.min(1, (now - t0) / dur);
    const e = 1 - Math.pow(1 - p, 3);
    applyTx(from + (to - from) * e);
    if (p < 1) {
      pagerAnim = requestAnimationFrame(step);
    } else {
      pagerAnim = null;
      if (done) done();
    }
  };
  pagerAnim = requestAnimationFrame(step);
}

function buildPager() {
  const track = $('#weekTrack');
  const stage = $('#weekStage');
  pagerW = stage.clientWidth || window.innerWidth;
  track.innerHTML = '';
  [-1, 0, 1].forEach(function (d) {
    track.appendChild(buildWeekPane(state.weekOffset + d));
  });
  applyTx(-pagerW);
}

let nowLineEl = null;
let nowTimer = null;

function placeNowLine(line) {
  if (!line || !line.__rowOf) return;
  const t = nowMin();
  const idx = data.periods.findIndex(p => t >= hm2min(p.s) && t <= hm2min(p.e));
  if (idx < 0) { line.style.display = 'none'; return; }
  const p = data.periods[idx];
  const frac = (t - hm2min(p.s)) / Math.max(1, hm2min(p.e) - hm2min(p.s));
  line.style.display = '';
  line.style.gridRow = line.__rowOf[p.n];
  line.style.marginTop = (frac * 57).toFixed(1) + 'px';
}

function tickNowLine() {
  if (nowLineEl && document.body.contains(nowLineEl)) placeNowLine(nowLineEl);
}

function startNowClock() {
  if (nowTimer) return;
  nowTimer = setInterval(tickNowLine, 20000);
  document.addEventListener('visibilitychange', function () {
    if (!document.hidden) tickNowLine();
  });
}

function renderWeek() {
  updateWeekBar();
  buildPager();
  if (taskSheetOpen) renderTaskSheet();
  if (window.__syncBar) setTimeout(window.__syncBar, 0);
}

function commitPage(target) {
  const track = $('#weekTrack');
  if (!track) return;
  if (target === 2) {
    track.removeChild(track.firstElementChild);
    track.appendChild(buildWeekPane(state.weekOffset + 1));
  } else if (target === 0) {
    track.removeChild(track.lastElementChild);
    track.insertBefore(buildWeekPane(state.weekOffset - 1), track.firstElementChild);
  }
  applyTx(-pagerW);
  const centerLine = track.children[1] && track.children[1].querySelector('.nowrow');
  if (centerLine) nowLineEl = centerLine;
}

function initPager() {
  const stage = $('#weekStage');
  let dragging = false, axis = null;
  let sx = 0, sy = 0, dx = 0, baseTx = 0;

  stage.addEventListener('touchstart', function (e) {
    if (e.touches.length !== 1) { dragging = false; return; }
    cancelAnim();
    dragging = true;
    axis = null;
    sx = e.touches[0].clientX;
    sy = e.touches[0].clientY;
    dx = 0;
    baseTx = pagerTx;
  }, { passive: true });

  stage.addEventListener('touchmove', function (e) {
    if (!dragging) return;
    const t = e.touches[0];
    const mx = t.clientX - sx, my = t.clientY - sy;
    if (!axis) {
      if (Math.abs(mx) < 6 && Math.abs(my) < 6) return;
      axis = Math.abs(mx) > Math.abs(my) ? 'x' : 'y';
      if (axis === 'y') { dragging = false; animateTx(-pagerW, 160); return; }
    }
    if (axis !== 'x') return;
    dx = mx;
    let v = baseTx + dx;
    const minTx = -2 * pagerW, maxTx = 0;
    if (v > maxTx) v = maxTx + (v - maxTx) * 0.3;
    if (v < minTx) v = minTx + (v - minTx) * 0.3;
    applyTx(v);
  }, { passive: true });

  stage.addEventListener('touchend', function () {
    if (!dragging) return;
    dragging = false;
    if (axis !== 'x') return;
    let target = Math.round(-pagerTx / pagerW);
    target = Math.max(0, Math.min(2, target));
    if (Math.abs(dx) < 25) target = 1;
    else if (target === 1) target = dx < 0 ? 2 : 0;
    window.__lastSwipe = Date.now();
    if (target !== 1) {
      state.weekOffset += (target - 1);
      updateWeekBar();
    }
    animateTx(-target * pagerW, 200, function () { commitPage(target); });
  }, { passive: true });

  window.addEventListener('resize', function () {
    cancelAnim();
    buildPager();
  });
}

/* ---------- 21 周快速跳周面板（自动纳入含考试任务的周次并标注「考试」） ---------- */
function weekHasExam(off) {
  const mon = weekStartFor(off);
  const a = ymd(mon), b = ymd(addDays(mon, 6));
  const inCourses = (data.courses || []).some(c => c.examTaskId && courseInWeek(c, a, b));
  if (inCourses) return true;
  return (data.exams || []).some(ex => ex && ex.date && ex.date >= a && ex.date <= b);
}

function openWeekPicker() {
  const cur = state.weekOffset;
  const set = new Set([cur]);
  for (let i = 1; i <= 12; i++) {
    if (teachingWeekOf(cur - i) !== null || weekHasExam(cur - i)) set.add(cur - i);
    if (teachingWeekOf(cur + i) !== null || weekHasExam(cur + i)) set.add(cur + i);
  }
  const items = Array.from(set);
  if (!items.length) { toast('这一周没有对应的教学周'); return; }
  items.sort((a, b) => a - b);
  const cells = items.map(off => {
    const mon = weekStartFor(off);
    const tw = teachingWeekOf(off);
    const hasEx = weekHasExam(off);
    const cls = 'wk' + (off === cur ? ' on' : '') + (off === 0 ? ' now' : '');
    const sub = tw ? `第${tw}周` : (off === 0 ? '本周' : `${off > 0 ? '+' : ''}${off}周`);
    const topTag = off === 0
      ? '<i class="nowtag">本周</i>'
      : (hasEx ? '<i class="nowtag" style="color:var(--danger);opacity:.85">考试</i>' : '');
    return `<button class="${cls}" data-week="${off}">
      <b>${mon.getMonth() + 1}/${mon.getDate()}</b><span>${sub}</span>
      ${topTag}</button>`;
  }).join('');
  openSheet(`<h3>跳到哪一周</h3>
    <div class="wkgrid">${cells}</div>
    <div class="sheet-actions">
      ${cur !== 0 ? '<button class="btn" id="wk-today">回到本周</button>' : ''}
      <button class="btn primary" id="wk-close">关闭</button>
    </div>`);
  const t = $('#wk-today');
  if (t) t.onclick = () => { state.weekOffset = 0; closeSheet(); renderWeek(); };
  $('#wk-close').onclick = closeSheet;
}

/* ---------- 底部阻尼上滑：我的任务缩略课表（按当前浏览周过滤） ---------- */
let taskSheetOpen = false;
let pageOverflow = '';

function renderTaskSheet() {
  const mon = weekStartFor(state.weekOffset);
  const wStart = ymd(mon), wEnd = ymd(addDays(mon, 6));
  const tw = teachingWeekOf(state.weekOffset);
  const titleEl = $('#tsTitle');
  if (titleEl) {
    titleEl.textContent = '我的任务 · ' + (tw ? `第 ${tw} 周` : (state.weekOffset === 0 ? '本周' : `${mon.getMonth() + 1}/${mon.getDate()}周`));
  }

  const tasks = data.courses.filter(c => c.custom && courseInWeek(c, wStart, wEnd));
  const body = $('#tsBody');
  if (!tasks.length) {
    body.innerHTML = '<div class="empty" style="padding:24px 0">这一周还没有自建任务<br>' +
      '<span class="muted">点右上角「新建」添加作业、自习或实验安排</span></div>';
    return;
  }

  const ROW_H = 26, GAP_H = 8, HEAD_H = 18, GAP = 2;
  const rows = [];
  data.periods.forEach((p, i) => {
    if (i > 0) {
      const gap = hm2min(p.s) - hm2min(data.periods[i - 1].e);
      if (gap >= 60) rows.push({ gap: gap >= 100 ? '午休' : '晚饭' });
    }
    rows.push({ p });
  });

  const heights = [HEAD_H].concat(rows.map(r => r.gap ? GAP_H : ROW_H));
  const rowOf = {};
  rows.forEach((r, i) => { if (r.p) rowOf[r.p.n] = i + 2; });
  const yTopOfRow = function (row) {
    let y = 0;
    for (let i = 0; i < row - 1; i++) y += heights[i] + GAP;
    return y;
  };

  const parts = ['<div class="miniwrap"><div class="minigrid" style="grid-template-rows:' +
    heights.map(h => h + 'px').join(' ') + '">'];
  parts.push('<div class="minisp"></div>' +
    WEEK_CN.map((w, i) => `<div class="miniday" style="grid-row:1;grid-column:${i + 2}">${w}</div>`).join(''));
  for (let d = 2; d <= 8; d++) {
    parts.push(`<div class="minivline" style="grid-column:${d};grid-row:1 / -1"></div>`);
  }
  rows.forEach((r, i) => {
    if (r.gap) parts.push(`<div class="minigap" style="grid-row:${i + 2}">${r.gap}</div>`);
    else parts.push(`<div class="minip" style="grid-row:${i + 2}">${r.p.n}</div>`);
  });
  tasks.forEach(c => {
    const last = Math.min(c.start + c.span - 1, data.periods.length);
    const rs = rowOf[c.start], re = rowOf[last];
    if (!rs || !re) return;
    const r0 = periodRange(c.start, c.span);
    const timeTxt = (c.exactStart && c.exactEnd) ? `${c.exactStart}–${c.exactEnd}` : `${r0.s}–${r0.e}`;
    const ds = ymd(addDays(mon, (c.day || 1) - 1));
    const done = isCourseDoneOn(c, ds);
    parts.push(`<div class="minib${done ? ' is-done' : ''}" data-tdetail="${c.id}" data-tdate="${ds}"
      style="--h:${courseHue(c)};grid-column:${c.day + 1};grid-row:${rs}/span ${re - rs + 1}">
      <div class="mb-n">${done ? '✓ ' : (c.examTaskId ? '[考] ' : '')}${esc(c.name)}</div>
      <div class="mb-t">${esc(timeTxt)}</div>
      ${c.room ? `<div class="mb-r">${esc(c.examRoom || c.room)}</div>` : ''}
    </div>`);
  });
  parts.push('</div>');

  // 仅在浏览本周时显示当前时间红线
  if (state.weekOffset === 0) {
    const t = nowMin();
    let lineY = null;
    for (let i = 0; i < data.periods.length; i++) {
      const p = data.periods[i];
      const s0 = hm2min(p.s), e0 = hm2min(p.e);
      if (t >= s0 && t <= e0) {
        const row = rowOf[p.n];
        lineY = yTopOfRow(row) + (t - s0) / Math.max(1, e0 - s0) * ROW_H;
        break;
      }
    }
    if (lineY !== null) parts.push(`<div class="mininow" style="top:${lineY.toFixed(1)}px"></div>`);
  }
  parts.push('</div>');
  parts.push('<div class="muted" style="text-align:center;font-size:11px;margin-top:10px">点任务色块可标记完成或编辑</div>');
  body.innerHTML = parts.join('');
}

function openTaskSheet() {
  renderTaskSheet();
  taskSheetOpen = true;
  pageOverflow = document.body.style.overflow;
  document.body.style.overflow = 'hidden';
  const sheet = $('#taskSheet');
  sheet.style.transition = '';
  sheet.style.transform = '';
  sheet.classList.add('open');
  $('#tsBackdrop').classList.remove('hidden');
  requestAnimationFrame(() => $('#tsBackdrop').classList.add('show'));
}

function closeTaskSheet() {
  taskSheetOpen = false;
  document.body.style.overflow = pageOverflow || '';
  const sheet = $('#taskSheet');
  sheet.classList.remove('open', 'dragging');
  sheet.style.transform = '';
  const bd = $('#tsBackdrop');
  bd.classList.remove('show');
  bd.style.opacity = '';
  setTimeout(() => { if (!taskSheetOpen) bd.classList.add('hidden'); }, 220);
}

function initTaskSheet() {
  const stage = $('#weekStage');
  const sheet = $('#taskSheet');
  let sy = 0, sx = 0, dy = 0, dragging = false, axis = null;
  const atBottom = () => (window.innerHeight + window.scrollY) >= (document.body.scrollHeight - 4);

  stage.addEventListener('touchstart', function (e) {
    if (e.touches.length !== 1 || taskSheetOpen) { dragging = false; return; }
    dragging = true; axis = null;
    sx = e.touches[0].clientX;
    sy = e.touches[0].clientY;
    dy = 0;
  }, { passive: true });

  stage.addEventListener('touchmove', function (e) {
    if (!dragging || taskSheetOpen) return;
    const t = e.touches[0];
    const mx = t.clientX - sx, my = t.clientY - sy;
    if (!axis) {
      if (Math.abs(mx) < 8 && Math.abs(my) < 8) return;
      axis = Math.abs(my) >= Math.abs(mx) ? 'y' : 'x';
    }
    if (axis !== 'y' || my >= 0 || !atBottom()) return;
    dy = my;
    const lift = Math.min(window.innerHeight * 0.28, (-dy) * 0.45);
    sheet.classList.add('dragging');
    sheet.style.transition = 'none';
    sheet.style.transform = 'translateY(calc(100% - ' + lift.toFixed(0) + 'px))';
  }, { passive: true });

  stage.addEventListener('touchend', function () {
    if (!dragging || taskSheetOpen) { dragging = false; return; }
    dragging = false;
    if (axis !== 'y' || dy >= 0) return;
    sheet.classList.remove('dragging');
    sheet.style.transition = '';
    sheet.style.transform = '';
    if (-dy > 90) openTaskSheet();
    else sheet.classList.remove('open');
  }, { passive: true });

  $('#tsClose').addEventListener('click', closeTaskSheet);
  $('#tsBackdrop').addEventListener('click', closeTaskSheet);

  let cy = 0, pulling = false, pAxis = null;
  const tsBody = $('#tsBody');
  sheet.addEventListener('touchstart', function (e) {
    if (e.touches.length !== 1) { pulling = false; return; }
    if (tsBody.scrollTop > 2) { pulling = false; return; }
    pulling = true; pAxis = null; cy = e.touches[0].clientY;
  }, { passive: true });

  sheet.addEventListener('touchmove', function (e) {
    if (!pulling) return;
    const d = e.touches[0].clientY - cy;
    if (!pAxis) {
      if (Math.abs(d) < 8) return;
      pAxis = 'y';
    }
    if (d <= 0) { sheet.style.transition = ''; sheet.style.transform = ''; return; }
    const drop = Math.min(window.innerHeight * 0.3, d * 0.45);
    sheet.style.transition = 'none';
    sheet.style.transform = 'translateY(' + drop.toFixed(0) + 'px)';
    $('#tsBackdrop').style.opacity = String(Math.max(0, 1 - drop / 240));
  }, { passive: true });

  sheet.addEventListener('touchend', function (e) {
    if (!pulling) return;
    pulling = false;
    const d = e.changedTouches[0].clientY - cy;
    sheet.style.transition = '';
    sheet.style.transform = '';
    $('#tsBackdrop').style.opacity = '';
    if (d > 8) window.__lastSheetDrag = Date.now();
    if (d > 90) closeTaskSheet();
  }, { passive: true });
}

