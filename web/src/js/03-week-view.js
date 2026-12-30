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

function weekItemPriority(c) {
  if (c.fromExam || c.examTaskId) return 40;
  if (c.custom) return 30;
  if (c.fromAgenda) return 20;
  return 10;
}

function weekItemRef(c, cellDate) {
  return {
    kind: c.fromExam ? 'exam' : (c.fromAgenda ? 'agenda' : 'course'),
    id: c.fromExam ? c.examId : (c.fromAgenda ? c.eventId : c.id),
    date: cellDate
  };
}

function openSingleWeekItem(c, cellDate) {
  if (c.fromExam) openExamDetail(c.examId);
  else if (c.fromAgenda) openEventDetail(c.eventId, cellDate);
  else openCourseDetail(c.id, cellDate);
}

/**
 * 构建连续分钟 → 纵轴像素坐标的分段线性映射器：
 * - 每个标准节次行 [p.s .. p.e] 严格线性映射到该行 [rowTopY .. rowBotY]（57px）；
 * - 课间 10 分钟与午休/晚饭行 [prev.e .. next.s] 严格线性映射到两节之间的像素间隙；
 * - 早于首节或晚于末节（如 22:40 晚于第 12 节 22:30）平滑按比例映射至首尾留白带，不越界、不跳变。
 */
function createWeekTimeline(periods, rows, rowH, gapH, gridGap, maxLateMin) {
  const anchors = [];
  const pTop = {}, pBot = {};
  let y = 0;
  rows.forEach((r, idx) => {
    const h = r.gap ? gapH : rowH;
    if (r.p) {
      pTop[r.p.n] = y;
      pBot[r.p.n] = y + h;
      anchors.push({ m: hm2min(r.p.s), y });
      anchors.push({ m: hm2min(r.p.e), y: y + h });
    }
    y += h + (idx < rows.length - 1 ? gridGap : 0);
  });
  const baseTotalH = y;
  const lastEndMin = anchors.length ? anchors[anchors.length - 1].m : 1350;
  const pxPerMin = rowH / 45;
  let tailTrackH = 0;
  let totalH = baseTotalH;
  if (maxLateMin > lastEndMin) {
    const extraPx = Math.min(38, Math.max(6, Math.round((maxLateMin - lastEndMin) * pxPerMin)));
    tailTrackH = Math.max(4, extraPx - gridGap);
    totalH = baseTotalH + gridGap + tailTrackH;
    anchors.push({ m: Math.max(maxLateMin, lastEndMin + 1), y: totalH });
  }

  function timeToY(min) {
    if (!anchors.length) return 0;
    if (min <= anchors[0].m) return 0;
    const last = anchors[anchors.length - 1];
    if (min >= last.m) return last.y;
    for (let i = 0; i < anchors.length - 1; i++) {
      const a = anchors[i], b = anchors[i + 1];
      if (min >= a.m && min <= b.m) {
        if (b.m <= a.m) return a.y;
        return a.y + ((min - a.m) / (b.m - a.m)) * (b.y - a.y);
      }
    }
    return last.y;
  }

  return { pTop, pBot, tailTrackH, totalH, lastEndMin, timeToY };
}

/** 将同一天的一组项按真实像素区间 [__yTop, __yBot] 切分为原子切片（合并 <1.5px 极窄缝隙） */
function buildDayAtomicSlices(list) {
  const rawPts = [];
  list.forEach(c => { rawPts.push(c.__yTop, c.__yBot); });
  rawPts.sort((a, b) => a - b);
  if (!rawPts.length) return [];
  const pts = [rawPts[0]];
  for (let i = 1; i < rawPts.length; i++) {
    if (rawPts[i] - pts[pts.length - 1] >= 1.5) {
      pts.push(rawPts[i]);
    }
  }
  const maxB = rawPts[rawPts.length - 1];
  if (maxB > pts[pts.length - 1]) pts[pts.length - 1] = maxB;

  const slices = [];
  for (let i = 0; i < pts.length - 1; i++) {
    const a = pts[i], b = pts[i + 1];
    if (b - a < 1) continue;
    const mid = (a + b) / 2;
    const active = list.filter(c => c.__yTop <= mid + 0.6 && mid - 0.6 <= c.__yBot);
    slices.push({ a, b, h: b - a, active, count: active.length, claimedBy: null });
  }
  return slices;
}

/**
 * 基于连续纵轴像素区间 [__yTop .. __yBot] 的重叠簇文字净空分配：
 * - 底层色块忠实铺满各自真实时间比例 [__yTop .. __yBot] 自然叠色混色；
 * - 顶层文字严格退守各自独占净空像素带 [__textYTop .. __textYBot]（高度充足时上下均分，空间不足时折叠为 +N），
 *   同时兼顾整节课程、跨节考试（如 09:00–11:00）与任意分钟级日程（如 19:30–22:40）零叠字。
 */
function allocateClusterTextZonesY(cluster, minTextH) {
  if (!cluster.length) return;
  if (cluster.length === 1) {
    const only = cluster[0];
    only.__isOverlap = false;
    only.__textYTop = only.__yTop;
    only.__textYBot = only.__yBot;
    only.__hidden = false;
    only.__badgeExtra = 0;
    only.__splitSub = false;
    only.__splitGroup = false;
    return;
  }

  cluster.forEach(c => {
    c.__isOverlap = true;
    c.__hidden = false;
    c.__badgeExtra = 0;
    c.__splitSub = false;
    c.__splitGroup = false;
  });

  const slices = buildDayAtomicSlices(cluster);
  if (!slices.length) return;
  const unplaced = [];

  // 第一阶段：拥有高度 >= minTextH 的独占纯净色带的项优先退守自己的纯净区，留空交叠混色区
  cluster.forEach(c => {
    const runs = [];
    let rs = -1;
    for (let i = 0; i < slices.length; i++) {
      const sl = slices[i];
      const mine = sl.count === 1 && sl.active[0] === c;
      if (mine) {
        if (rs < 0) rs = i;
      } else if (rs >= 0) {
        runs.push([rs, i - 1]);
        rs = -1;
      }
    }
    if (rs >= 0) runs.push([rs, slices.length - 1]);

    const validRuns = runs
      .map(r => ({ i0: r[0], i1: r[1], a: slices[r[0]].a, b: slices[r[1]].b, h: slices[r[1]].b - slices[r[0]].a }))
      .filter(r => r.h >= minTextH);

    if (validRuns.length) {
      validRuns.sort((x, y) => y.h - x.h || x.a - y.a);
      const best = validRuns[0];
      c.__textYTop = best.a;
      c.__textYBot = best.b;
      for (let i = best.i0; i <= best.i1; i++) slices[i].claimedBy = c;
    } else {
      unplaced.push(c);
    }
  });

  if (!unplaced.length) return;

  // 第二阶段：无足够独占区的项（完全嵌套、被前后夹击或同起止双生项）按跨度从小到大认领剩余净空
  const groups = [];
  unplaced.slice().sort((a, b) => a.__yTop - b.__yTop || a.__yBot - b.__yBot).forEach(c => {
    const hit = groups.find(g => Math.abs(g[0].__yTop - c.__yTop) <= 4 && Math.abs(g[0].__yBot - c.__yBot) <= 4);
    if (hit) hit.push(c);
    else groups.push([c]);
  });
  groups.sort((ga, gb) => ((ga[0].__yBot - ga[0].__yTop) - (gb[0].__yBot - gb[0].__yTop)) || (ga[0].__yTop - gb[0].__yTop));

  groups.forEach(grp => {
    grp.sort((a, b) => weekItemPriority(b) - weekItemPriority(a));
    const gTop = Math.min.apply(null, grp.map(x => x.__yTop));
    const gBot = Math.max.apply(null, grp.map(x => x.__yBot));

    const findFreeRuns = () => {
      const fr = [];
      let rs = -1;
      for (let i = 0; i < slices.length; i++) {
        const sl = slices[i];
        const inRange = sl.b > gTop + 1 && sl.a < gBot - 1;
        if (inRange && !sl.claimedBy) {
          if (rs < 0) rs = i;
        } else if (rs >= 0) {
          const a = Math.max(gTop, slices[rs].a), b = Math.min(gBot, slices[i - 1].b);
          if (b - a >= minTextH * 0.78) fr.push({ i0: rs, i1: i - 1, a, b, h: b - a });
          rs = -1;
        }
      }
      if (rs >= 0) {
        const a = Math.max(gTop, slices[rs].a), b = Math.min(gBot, slices[slices.length - 1].b);
        if (b - a >= minTextH * 0.78) fr.push({ i0: rs, i1: slices.length - 1, a, b, h: b - a });
      }
      return fr;
    };

    let runs = findFreeRuns();

    // 若区间已被长课占满，且宿主文字区高度充裕（>= 2 * minTextH），从宿主边缘借出一段净空
    if (!runs.length) {
      for (let i = 0; i < slices.length; i++) {
        const sl = slices[i];
        if (sl.b <= gTop + 1 || sl.a >= gBot - 1) continue;
        const host = sl.claimedBy;
        if (host && (host.__textYBot - host.__textYTop) >= minTextH * 1.95) {
          const hTop = host.__textYTop, hBot = host.__textYBot;
          const need = Math.min(gBot - gTop, Math.max(minTextH, (hBot - hTop) * 0.45));
          if (Math.abs(gTop - hTop) <= Math.abs(hBot - gBot)) {
            const cut = Math.min(hBot - minTextH, Math.max(hTop + minTextH * 0.85, hTop + need));
            host.__textYTop = cut;
            slices.forEach(s => { if (s.claimedBy === host && s.b <= cut + 0.5) s.claimedBy = null; });
          } else {
            const cut = Math.max(hTop + minTextH, Math.min(hBot - minTextH * 0.85, hBot - need));
            host.__textYBot = cut;
            slices.forEach(s => { if (s.claimedBy === host && s.a >= cut - 0.5) s.claimedBy = null; });
          }
          runs = findFreeRuns();
          if (runs.length) break;
        }
      }
    }

    if (!runs.length) {
      let host = null;
      for (let i = 0; i < slices.length; i++) {
        const sl = slices[i];
        if (sl.b > gTop + 1 && sl.a < gBot - 1 && sl.claimedBy) {
          if (!host || weekItemPriority(sl.claimedBy) >= weekItemPriority(host)) host = sl.claimedBy;
        }
      }
      if (host) {
        const topItem = grp[0];
        if ((host.__textYBot - host.__textYTop) < minTextH * 1.85
            && host.__textYTop >= gTop - 3 && host.__textYBot <= gBot + 3
            && weekItemPriority(topItem) > weekItemPriority(host)) {
          topItem.__textYTop = host.__textYTop;
          topItem.__textYBot = host.__textYBot;
          topItem.__badgeExtra = (host.__badgeExtra || 0) + grp.length;
          slices.forEach(s => { if (s.claimedBy === host) s.claimedBy = topItem; });
          host.__hidden = true;
          host.__badgeExtra = 0;
          for (let i = 1; i < grp.length; i++) grp[i].__hidden = true;
        } else {
          grp.forEach(item => { item.__hidden = true; });
          host.__badgeExtra = (host.__badgeExtra || 0) + grp.length;
        }
      } else {
        grp[0].__textYTop = gTop;
        grp[0].__textYBot = gBot;
        grp[0].__badgeExtra = grp.length - 1;
        for (let i = 1; i < grp.length; i++) grp[i].__hidden = true;
      }
      return;
    }

    const totalCap = runs.reduce((n, r) => n + Math.max(1, Math.floor(r.h / (minTextH * 0.88))), 0);
    const k = Math.min(grp.length, Math.max(1, totalCap));
    const boxes = runs.map(r => ({ a: r.a, b: r.b, h: r.b - r.a }));
    while (boxes.length < k) {
      let bestIdx = 0, bestH = 0;
      boxes.forEach((bx, idx) => { if (bx.h > bestH) { bestH = bx.h; bestIdx = idx; } });
      if (bestH < minTextH * 1.7) break;
      const target = boxes[bestIdx];
      const mid = (target.a + target.b) / 2;
      boxes.splice(bestIdx, 1,
        { a: target.a, b: mid, h: mid - target.a },
        { a: mid, b: target.b, h: target.b - mid });
    }
    let chosenBoxes = boxes;
    if (chosenBoxes.length > k) {
      chosenBoxes.sort((x, y) => y.h - x.h || x.a - y.a);
      chosenBoxes = chosenBoxes.slice(0, k);
    }
    chosenBoxes.sort((x, y) => x.a - y.a);

    const usedK = Math.min(k, chosenBoxes.length);
    for (let i = 0; i < usedK; i++) {
      const item = grp[i], bx = chosenBoxes[i];
      item.__textYTop = bx.a;
      item.__textYBot = bx.b;
      if (usedK > 1) {
        item.__splitGroup = true;
        if (i > 0 && Math.abs(bx.a - chosenBoxes[i - 1].b) <= 3) item.__splitSub = true;
      }
      slices.forEach(s => {
        const sm = (s.a + s.b) / 2;
        if (sm >= bx.a && sm <= bx.b) s.claimedBy = item;
      });
    }
    if (grp.length > usedK) {
      for (let i = usedK; i < grp.length; i++) grp[i].__hidden = true;
      grp[usedK - 1].__badgeExtra = (grp[usedK - 1].__badgeExtra || 0) + (grp.length - usedK);
    }
  });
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
      <div class="muted" style="margin-top:6px">可在「设置」最顶端登录一键导入，或先加载示例数据体验</div>
      <div style="display:flex;gap:10px;margin-top:18px">
        <button class="btn primary" id="empty-go-settings">前往设置登录</button>
        <button class="btn" id="empty-add">手动添加</button>
      </div>
      <div style="margin-top:10px">
        <button class="btn" id="empty-demo" style="height:34px;font-size:12.5px;color:var(--sub)">✨ 加载示例课表与日程（体验用）</button>
      </div>
    </div>`;
    pane.appendChild(box);
    return pane;
  }

  const ROW_H = 57, GAP_H = 20, GRID_GAP = 2, MIN_BLOCK_H = 26, MIN_TEXT_H = 38;
  const maxP = data.periods.length || 12;
  const weekStartStr = ymd(mon), weekEndStr = ymd(addDays(mon, 6));
  const rawWeekItems = data.courses
    .filter(c => courseInWeek(c, weekStartStr, weekEndStr))
    .map((c, idx) => Object.assign({}, c, {
      __uid: 'w' + idx + '_' + (c.id || idx),
      __end: Math.min(maxP, Math.max(c.start, c.start + c.span - 1))
    }))
    .concat(agendaItems.map((c, idx) => Object.assign({}, c, {
      __uid: 'a' + idx + '_' + (c.id || idx),
      __end: Math.min(maxP, Math.max(c.start, c.start + c.span - 1))
    })));

  let maxLateMin = 0;
  rawWeekItems.forEach(c => {
    if (c.exactEnd && /^\d{1,2}:\d{2}$/.test(c.exactEnd)) {
      const em = hm2min(c.exactEnd);
      if (em > maxLateMin) maxLateMin = em;
    }
  });

  // 按真实钟点排版：每节 57px 格子，午休 / 晚饭压成 20px 细带；若有晚于末节结束的日程（如 22:40）自动追加比例尾带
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

  const tl = createWeekTimeline(data.periods, rows, ROW_H, GAP_H, GRID_GAP, maxLateMin);
  const trackHeights = rows.map(r => (r.gap ? GAP_H + 'px' : ROW_H + 'px'));
  if (tl.tailTrackH > 0) trackHeights.push(tl.tailTrackH + 'px');
  const totalTracks = trackHeights.length;

  const g = document.createElement('div');
  g.className = 'grid';
  g.style.gridTemplateRows = trackHeights.join(' ');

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

  // 为所有课程与精确时间项（日程/考试）计算统一连续纵轴像素区间 [__yTop, __yBot]
  const weekItems = [];
  rawWeekItems.forEach(c => {
    const hasExact = !!(c.exactStart && /^\d{1,2}:\d{2}$/.test(c.exactStart));
    let yTop, yBot;
    if (hasExact) {
      const sM = hm2min(c.exactStart);
      const eM = (c.exactEnd && /^\d{1,2}:\d{2}$/.test(c.exactEnd) && hm2min(c.exactEnd) > sM)
        ? hm2min(c.exactEnd) : (sM + 45);
      yTop = tl.timeToY(sM);
      yBot = Math.max(yTop + MIN_BLOCK_H, tl.timeToY(eM));
      if (yBot > tl.totalH) {
        yBot = tl.totalH;
        yTop = Math.max(0, Math.min(yTop, yBot - MIN_BLOCK_H));
      }
      c.__durMin = eM - sM;
    } else {
      if (tl.pTop[c.start] === undefined || tl.pBot[c.__end] === undefined) return;
      yTop = tl.pTop[c.start];
      yBot = tl.pBot[c.__end];
      const r0 = periodRange(c.start, c.span);
      c.__durMin = hm2min(r0.e) - hm2min(r0.s);
    }
    c.__yTop = yTop;
    c.__yBot = yBot;
    weekItems.push(c);
  });

  let shownCount = 0;
  const byDay = {};
  weekItems.forEach(c => { (byDay[c.day] = byDay[c.day] || []).push(c); });

  Object.keys(byDay).forEach(function (day) {
    const list = byDay[day].sort((a, b) => a.__yTop - b.__yTop || (b.__yBot - b.__yTop) - (a.__yBot - a.__yTop));
    let cluster = [], clusterMaxY = -1;
    const flush = function () {
      if (!cluster.length) return;
      allocateClusterTextZonesY(cluster, MIN_TEXT_H);
      cluster = [];
    };
    list.forEach(function (c) {
      // 仅当两块在纵轴上实质交叠 > 1.5px 时归为重叠簇（前后首尾相接如 19:00-20:00 与 20:00-21:00 互不冲突）
      if (cluster.length && c.__yTop >= clusterMaxY - 1.5) flush();
      if (!cluster.length) clusterMaxY = -1;
      clusterMaxY = Math.max(clusterMaxY, c.__yBot);
      cluster.push(c);
    });
    flush();
  });

  const domByUid = {};
  const spanAllRows = `1 / span ${totalTracks}`;

  // 第 1 层 & 第 2 层：底层全跨度比例混色色块（.course-bg） + 顶层专属净空像素区文字盒（.course-fg）
  weekItems.forEach(c => {
    shownCount++;
    const r0 = periodRange(c.start, c.span);
    const dur = c.__durMin || (hm2min(r0.e) - hm2min(r0.s));
    const h = courseHue(c);
    const cellDate = ymd(addDays(mon, (c.day || 1) - 1));
    const isDone = c.fromAgenda
      ? isEventDoneOn({ doneDates: c.doneDates }, cellDate)
      : (c.custom && isCourseDoneOn(c, cellDate));
    const isExamTask = !!(c.fromExam || c.examTaskId);

    const bgEl = document.createElement('div');
    bgEl.className = 'course-bg' +
      (c.custom ? ' custom' : '') +
      (c.fromAgenda ? ' from-agenda' : '') +
      (isExamTask ? ' from-exam' : '') +
      (isDone ? ' is-done' : '');
    bgEl.style.setProperty('--h', h);
    bgEl.style.gridColumn = c.day + 1;
    bgEl.style.gridRow = spanAllRows;
    bgEl.style.alignSelf = 'start';
    bgEl.style.marginTop = c.__yTop.toFixed(1) + 'px';
    bgEl.style.height = Math.max(16, c.__yBot - c.__yTop).toFixed(1) + 'px';
    g.appendChild(bgEl);

    let fgEl = null;
    if (!c.__hidden) {
      const tyTop = c.__textYTop !== undefined ? c.__textYTop : c.__yTop;
      const tyBot = c.__textYBot !== undefined ? c.__textYBot : c.__yBot;
      const textH = Math.max(16, tyBot - tyTop);
      const isTinyZone = textH < 44;
      const isShortZone = textH < 78;

      fgEl = document.createElement('div');
      fgEl.className = 'course-fg' +
        (isShortZone ? ' short' : '') +
        (isTinyZone ? ' tiny' : '') +
        (isDone ? ' is-done' : '') +
        (c.__splitSub ? ' split-sub' : '');
      fgEl.style.setProperty('--h', h);
      fgEl.style.gridColumn = c.day + 1;
      fgEl.style.gridRow = spanAllRows;
      fgEl.style.alignSelf = 'start';
      fgEl.style.marginTop = tyTop.toFixed(1) + 'px';
      fgEl.style.height = textH.toFixed(1) + 'px';

      let tagHtml = '';
      if (isDone) tagHtml = '<span class="ctag done-tag">✓ 完成</span>';
      else if (isExamTask) tagHtml = '<span class="ctag exam-tag">考试</span>';
      else if (c.fromAgenda) tagHtml = '<span class="ctag agenda-tag">日程</span>';
      else if (c.custom) tagHtml = '<span class="ctag">任务</span>';

      const moreHtml = c.__badgeExtra > 0 ? `<span class="cmore">+${c.__badgeExtra}</span>` : '';
      const rawEnd = c.hideEndLabel ? '' : (c.exactEnd || ((c.fromExam && c.examId)
        ? ((data.exams.find(x => x.id === c.examId) || {}).end || r0.e)
        : r0.e));
      // 若文字净空区早于色块真实底边提前收束（下方让给了混色重叠带），加 ~ 前缀提示延续至该时刻
      const endLabel = (tyBot < c.__yBot - 3 && rawEnd) ? `~${rawEnd}` : rawEnd;
      const dotHtml = c.__splitGroup ? '<i class="csdot"></i>' : '';

      const badgesHtml = tagHtml + moreHtml;
      if (isShortZone) {
        fgEl.innerHTML = `<div class="cbody"><div class="cname">${dotHtml}${esc(c.name)}</div>` +
          (c.room ? `<div class="croom">${esc(c.room)}</div>` : '') +
          `</div><div class="cfoot">${badgesHtml}${endLabel ? `<span class="cend">${esc(endLabel)}</span>` : ''}</div>`;
      } else {
        fgEl.innerHTML = `<div class="cbody"><div class="cname">${dotHtml}${esc(c.name)}</div>` +
          (c.room ? `<div class="croom">${esc(c.room)}</div>` : '') +
          (textH >= 148 && !isExamTask ? `<div class="cdur">${dur} 分钟</div>` : '') +
          (badgesHtml ? `<div class="ctags">${badgesHtml}</div>` : '') +
          `</div>${endLabel ? `<div class="cend">${esc(endLabel)}</div>` : ''}`;
      }
      g.appendChild(fgEl);
    }
    domByUid[c.__uid] = { bgEl, fgEl };
  });

  // 第 3 层：按连续纵轴实际混色与否切分独立像素热区——点单课纯净处直接开对应项，点双色混合处弹多卡并列对比
  Object.keys(byDay).forEach(function (dayKey) {
    const dayNum = +dayKey;
    const list = byDay[dayKey];
    if (!list || !list.length) return;
    const cellDate = ymd(addDays(mon, dayNum - 1));
    const slices = buildDayAtomicSlices(list).filter(sl => sl.count > 0);

    let segTop = -1, segBot = -1, segSig = '', segItems = null;
    const emitHitSeg = function () {
      if (segTop < 0 || !segItems || !segItems.length || (segBot - segTop) < 3) return;
      const itemsSnap = segItems.slice();
      const hit = document.createElement('div');
      hit.className = 'course-hit';
      hit.style.gridColumn = dayNum + 1;
      hit.style.gridRow = spanAllRows;
      hit.style.alignSelf = 'start';
      hit.style.marginTop = segTop.toFixed(1) + 'px';
      hit.style.height = (segBot - segTop).toFixed(1) + 'px';

      const setPress = function (on) {
        itemsSnap.forEach(it => {
          const dom = domByUid[it.__uid];
          if (!dom) return;
          if (dom.bgEl) dom.bgEl.classList.toggle('pressing', on);
          if (dom.fgEl) dom.fgEl.classList.toggle('pressing', on);
        });
      };
      hit.addEventListener('pointerdown', () => setPress(true), { passive: true });
      hit.addEventListener('pointerup', () => setPress(false), { passive: true });
      hit.addEventListener('pointercancel', () => setPress(false), { passive: true });
      hit.addEventListener('pointerleave', () => setPress(false), { passive: true });

      hit.addEventListener('click', () => {
        setPress(false);
        if (window.__lastSwipe && Date.now() - window.__lastSwipe < 350) return;
        if (itemsSnap.length === 1) {
          openSingleWeekItem(itemsSnap[0], cellDate);
        } else {
          openGroupDetail(itemsSnap.map(it => weekItemRef(it, cellDate)));
        }
      });
      g.appendChild(hit);
    };

    slices.forEach(sl => {
      const sig = sl.active.map(x => x.__uid).join('|');
      if (segTop >= 0 && sig === segSig && Math.abs(sl.a - segBot) <= 1.5) {
        segBot = sl.b;
      } else {
        if (segTop >= 0) emitHitSeg();
        segTop = sl.a;
        segBot = sl.b;
        segSig = sig;
        segItems = sl.active;
      }
    });
    if (segTop >= 0) emitHitSeg();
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
    line.__tl = tl;
    line.__spanAll = spanAllRows;
    g.appendChild(line);
    placeNowLine(line);
    nowLineEl = line;
  }

  pane.appendChild(g);
  const hint = document.createElement('div');
  hint.className = 'pullhint';
  hint.textContent = '↑ 上滑查看本周我的任务';
  hint.addEventListener('click', function () {
    if (window.__lastSwipe && Date.now() - window.__lastSwipe < 350) return;
    openTaskSheet();
  });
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
  if (!line || !line.__tl || !data.periods.length) return;
  const t = nowMin();
  const firstS = hm2min(data.periods[0].s);
  const lastE = Math.max(hm2min(data.periods[data.periods.length - 1].e), line.__tl.lastEndMin || 0);
  if (t < firstS || t > lastE) { line.style.display = 'none'; return; }
  line.style.display = '';
  line.style.gridRow = line.__spanAll || '1 / -1';
  line.style.marginTop = line.__tl.timeToY(t).toFixed(1) + 'px';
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

  const courseTasks = data.courses.filter(c => c.custom && courseInWeek(c, wStart, wEnd));
  const agendaTasks = agendaEventsForWeek(mon);
  const rawTasks = courseTasks.concat(agendaTasks);

  const allDayEvents = [];
  for (let i = 0; i < 7; i++) {
    const d = addDays(mon, i);
    const ds = ymd(d);
    (data.events || []).forEach(ev => {
      if (ev.start && /^\d{1,2}:\d{2}$/.test(ev.start)) return;
      if (eventOnDate(ev, d)) {
        allDayEvents.push({ ev, ds, day: i + 1 });
      }
    });
  }

  const body = $('#tsBody');
  if (!rawTasks.length && !allDayEvents.length) {
    body.innerHTML = '<div class="empty" style="padding:24px 0">这一周还没有自建任务或日程<br>' +
      '<span class="muted">点右上角「新建」添加自建课程或个人日程</span></div>';
    return;
  }

  const parts = [];
  if (allDayEvents.length) {
    parts.push('<div class="ts-allday">');
    allDayEvents.forEach(x => {
      const done = isEventDoneOn(x.ev, x.ds);
      parts.push(`<div class="ts-ad-item${done ? ' is-done' : ''}" data-tevdetail="${esc(x.ev.id)}" data-tdate="${esc(x.ds)}">
        <span class="ts-ad-day">周${WEEK_CN[x.day - 1]} · 全天</span>
        <span class="ts-ad-title">${done ? '✓ ' : '[日] '}${esc(x.ev.title)}</span>
        ${x.ev.note ? `<span class="ts-ad-note">${esc(x.ev.note)}</span>` : ''}
      </div>`);
    });
    parts.push('</div>');
  }

  if (rawTasks.length) {
    const ROW_H = 26, GAP_H = 8, HEAD_H = 18, GAP = 2, MIN_MINI_H = 15;
    let maxTaskLateMin = 0;
    rawTasks.forEach(c => {
      if (c.exactEnd && /^\d{1,2}:\d{2}$/.test(c.exactEnd)) {
        const em = hm2min(c.exactEnd);
        if (em > maxTaskLateMin) maxTaskLateMin = em;
      }
    });
    const rows = [];
    data.periods.forEach((p, i) => {
      if (i > 0) {
        const gap = hm2min(p.s) - hm2min(data.periods[i - 1].e);
        if (gap >= 60) rows.push({ gap: gap >= 100 ? '午休' : '晚饭' });
      }
      rows.push({ p });
    });

    const miniTl = createWeekTimeline(data.periods, rows, ROW_H, GAP_H, GAP, maxTaskLateMin);
    const heights = [HEAD_H].concat(rows.map(r => r.gap ? GAP_H : ROW_H));
    if (miniTl.tailTrackH > 0) heights.push(miniTl.tailTrackH);
    const totalMiniTracks = heights.length;
    const miniOffsetTop = HEAD_H + GAP;
    const spanMiniRows = `2 / span ${totalMiniTracks - 1}`;

    const miniItems = [];
    rawTasks.forEach((src, idx) => {
      const c = Object.assign({}, src, { __uid: 'mt_' + idx });
      const last = Math.min(c.start + c.span - 1, data.periods.length);
      let yTop, yBot;
      if (c.exactStart && /^\d{1,2}:\d{2}$/.test(c.exactStart)) {
        const sM = hm2min(c.exactStart);
        const eM = (c.exactEnd && /^\d{1,2}:\d{2}$/.test(c.exactEnd) && hm2min(c.exactEnd) > sM) ? hm2min(c.exactEnd) : (sM + 45);
        yTop = miniTl.timeToY(sM);
        yBot = Math.max(yTop + MIN_MINI_H, miniTl.timeToY(eM));
        if (yBot > miniTl.totalH) {
          yBot = miniTl.totalH;
          yTop = Math.max(0, Math.min(yTop, yBot - MIN_MINI_H));
        }
      } else {
        if (miniTl.pTop[c.start] === undefined || miniTl.pBot[last] === undefined) return;
        yTop = miniTl.pTop[c.start];
        yBot = miniTl.pBot[last];
      }
      c.__yTop = yTop;
      c.__yBot = yBot;
      miniItems.push(c);
    });

    const miniByDay = {};
    miniItems.forEach(c => { (miniByDay[c.day] = miniByDay[c.day] || []).push(c); });
    Object.keys(miniByDay).forEach(day => {
      const list = miniByDay[day].sort((a, b) => a.__yTop - b.__yTop || (b.__yBot - b.__yTop) - (a.__yBot - a.__yTop));
      let cluster = [], clusterMaxY = -1;
      const flush = () => {
        if (!cluster.length) return;
        allocateClusterTextZonesY(cluster, 14);
        cluster = [];
      };
      list.forEach(c => {
        if (cluster.length && c.__yTop >= clusterMaxY - 1.5) flush();
        if (!cluster.length) clusterMaxY = -1;
        clusterMaxY = Math.max(clusterMaxY, c.__yBot);
        cluster.push(c);
      });
      flush();
    });

    parts.push('<div class="miniwrap"><div class="minigrid" style="grid-template-rows:' +
      heights.map(h => h + 'px').join(' ') + '">');
    parts.push('<div class="minisp"></div>' +
      WEEK_CN.map((w, i) => `<div class="miniday" style="grid-row:1;grid-column:${i + 2}">${w}</div>`).join(''));
    for (let d = 2; d <= 8; d++) {
      parts.push(`<div class="minivline" style="grid-column:${d};grid-row:1 / span ${totalMiniTracks}"></div>`);
    }
    rows.forEach((r, i) => {
      if (r.gap) parts.push(`<div class="minigap" style="grid-row:${i + 2}">${r.gap}</div>`);
      else parts.push(`<div class="minip" style="grid-row:${i + 2}">${r.p.n}</div>`);
    });

    miniItems.forEach(c => {
      const r0 = periodRange(c.start, c.span);
      const timeTxt = (c.fromAgenda && c.hideEndLabel)
        ? c.exactStart
        : ((c.exactStart && c.exactEnd) ? `${c.exactStart}–${c.exactEnd}` : `${r0.s}–${r0.e}`);
      const ds = c.eventDate || ymd(addDays(mon, (c.day || 1) - 1));
      const done = c.fromAgenda
        ? isEventDoneOn({ doneDates: c.doneDates }, ds)
        : isCourseDoneOn(c, ds);
      const isExam = !!(c.fromExam || c.examTaskId);
      const h = courseHue(c);
      const modCls = (c.fromAgenda ? ' from-agenda' : '') + (isExam ? ' from-exam' : '') + (done ? ' is-done' : '');

      parts.push(`<div class="minib${modCls}" style="--h:${h};grid-column:${c.day + 1};grid-row:${spanMiniRows};align-self:start;margin-top:${c.__yTop.toFixed(1)}px;height:${Math.max(14, c.__yBot - c.__yTop).toFixed(1)}px"></div>`);

      if (!c.__hidden) {
        const tyTop = c.__textYTop !== undefined ? c.__textYTop : c.__yTop;
        const tyBot = c.__textYBot !== undefined ? c.__textYBot : c.__yBot;
        const textH = Math.max(14, tyBot - tyTop);
        const subRoom = c.fromAgenda ? (c.note || '') : (c.examRoom || c.room || '');
        const prefix = done ? '✓ ' : (isExam ? '[考] ' : (c.fromAgenda ? '[日] ' : ''));
        const extraTxt = c.__badgeExtra > 0 ? ` +${c.__badgeExtra}` : '';
        parts.push(`<div class="minib-fg${done ? ' is-done' : ''}${c.__splitSub ? ' split-sub' : ''}" style="--h:${h};grid-column:${c.day + 1};grid-row:${spanMiniRows};align-self:start;margin-top:${tyTop.toFixed(1)}px;height:${textH.toFixed(1)}px">
          <div class="mb-n">${c.__splitGroup ? '<i class="csdot"></i>' : ''}${prefix}${esc(c.name)}${extraTxt}</div>
          ${textH >= 23 ? `<div class="mb-t">${esc(timeTxt)}</div>` : ''}
          ${(textH >= 36 && subRoom) ? `<div class="mb-r">${esc(subRoom)}</div>` : ''}
        </div>`);
      }
    });

    Object.keys(miniByDay).forEach(dayKey => {
      const dayNum = +dayKey;
      const list = miniByDay[dayKey];
      if (!list || !list.length) return;
      const cellDate = ymd(addDays(mon, dayNum - 1));
      const slices = buildDayAtomicSlices(list).filter(sl => sl.count > 0);
      let segTop = -1, segBot = -1, segSig = '', segItems = null;
      const emitMiniHit = () => {
        if (segTop < 0 || !segItems || !segItems.length || (segBot - segTop) < 3) return;
        let attr = '';
        if (segItems.length === 1) {
          const it = segItems[0];
          const ds = it.eventDate || cellDate;
          attr = it.fromAgenda
            ? `data-tevdetail="${esc(it.eventId)}" data-tdate="${esc(ds)}"`
            : `data-tdetail="${esc(it.id)}" data-tdate="${esc(ds)}"`;
        } else {
          const refs = segItems.map(it => it.fromAgenda
            ? { kind: 'agenda', id: it.eventId, date: it.eventDate || cellDate }
            : { kind: 'course', id: it.id, date: cellDate });
          attr = `data-tgroup="${esc(JSON.stringify(refs))}"`;
        }
        parts.push(`<div class="minib-hit" ${attr} style="grid-column:${dayNum + 1};grid-row:${spanMiniRows};align-self:start;margin-top:${segTop.toFixed(1)}px;height:${(segBot - segTop).toFixed(1)}px"></div>`);
      };
      slices.forEach(sl => {
        const sig = sl.active.map(it => it.__uid).join('|');
        if (segTop >= 0 && sig === segSig && Math.abs(sl.a - segBot) <= 1.5) {
          segBot = sl.b;
        } else {
          if (segTop >= 0) emitMiniHit();
          segTop = sl.a;
          segBot = sl.b;
          segSig = sig;
          segItems = sl.active;
        }
      });
      if (segTop >= 0) emitMiniHit();
    });

    parts.push('</div>');

    // 仅在浏览本周时显示当前时间红线
    if (state.weekOffset === 0 && data.periods.length) {
      const t = nowMin();
      const firstS = hm2min(data.periods[0].s);
      const lastE = Math.max(hm2min(data.periods[data.periods.length - 1].e), miniTl.lastEndMin || 0);
      if (t >= firstS && t <= lastE) {
        const lineY = miniOffsetTop + miniTl.timeToY(t);
        parts.push(`<div class="mininow" style="top:${lineY.toFixed(1)}px"></div>`);
      }
    }
    parts.push('</div>');
  }

  parts.push('<div class="muted" style="text-align:center;font-size:11px;margin-top:10px">点任务或日程色块可标记完成或编辑</div>');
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
  let sy = 0, sx = 0, dy = 0, dragging = false, axis = null, dragRendered = false;
  const atBottom = () => {
    const docH = Math.max(document.documentElement.scrollHeight || 0, document.body.scrollHeight || 0);
    return (window.innerHeight + window.scrollY) >= (docH - 12);
  };

  stage.addEventListener('touchstart', function (e) {
    if (e.touches.length !== 1 || taskSheetOpen) { dragging = false; return; }
    dragging = true; axis = null; dragRendered = false;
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
    if (!dragRendered) {
      dragRendered = true;
      renderTaskSheet();
    }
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

