/* ================= 04. 「今天」视图与「日程」视图 ================= */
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

function renderToday() {
  const d = new Date();
  const ds = ymd(d);
  const day = d.getDay() === 0 ? 7 : d.getDay();
  const list = coursesOfDay(day).filter(c => courseOnDate(c, d));
  const evs = data.events.filter(e => eventOnDate(e, d)).sort((a, b) => (a.start || '').localeCompare(b.start || ''));
  const nx = nextClassInfo();
  const tomorrow = addDays(d, 1);
  const td = tomorrow.getDay() === 0 ? 7 : tomorrow.getDay();
  // 修复：明天第一节同样必须按真实日期过滤 courseOnDate，防止结课/假期误报
  const tl = coursesOfDay(td).filter(c => courseOnDate(c, tomorrow));

  let heroMain, heroSub;
  if (nx) {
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
    heroSub = tl.length ? `明天第一节：${tl[0].name} · ${periodRange(tl[0].start, tl[0].span).s}` : '好好休息一下';
  }

  const tw = teachingWeekOf(0);
  let html = `<div class="hero">
    <div class="h-day">${d.getFullYear()}年${d.getMonth() + 1}月${d.getDate()}日 · 周${WEEK_CN[day - 1]}${tw ? ' · 第 ' + tw + ' 周' : ''}</div>
    <div class="h-main">${esc(heroMain)}</div>
    <div class="h-sub">${esc(heroSub)}</div>
  </div>`;

  html += `<div class="section-label">今天的安排</div>`;
  if (!list.length) {
    html += `<div class="card empty"><span class="big">🎉</span>今天没有课程或自建任务</div>`;
  } else {
    html += `<div class="card">` + list.map(c => {
      const r = periodRange(c.start, c.span);
      // 修复：使用 courseHue(c)，保留自建任务的自定义颜色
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
  $('#todayBody').innerHTML = html;
}

function renderAgenda() {
  const start = new Date();
  const todayStr = ymd(start);
  const end7Str = ymd(addDays(start, 6));
  const days = [];
  for (let i = 0; i < 7; i++) days.push(addDays(start, i));

  const showInGrid = !!(data.prefs && data.prefs.agendaInGrid);
  let html = `<div class="card" style="display:flex;align-items:center;justify-content:space-between;gap:10px">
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

  // 7 天以后的远期日程（如期末考试、报名截止）不再隐藏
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

  // 早于今天但尚未打勾完成的单次日程（如本周前几天的通知/待办），归入「过往未完成」防止漏看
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
    html += `<div class="card empty"><span class="big">📅</span>近期还没有日程<br><span class="muted">点右上「+ 新建」添加考试、DDL、社团活动；带时间的日程可同步显示在周课表中</span></div>`;
  }

  html += `<div class="section-label">说明</div><div class="card muted" style="font-size:12px">
    日程保存在本机，可随时打勾完成。开启「周表联动」后，填写了具体开始时间的日程会自动映射显示在对应周课表网格上。</div>`;
  $('#agendaBody').innerHTML = html;
}

