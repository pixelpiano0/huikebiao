/* ================= 02. 学校门户导入、作息校准与静默调课对比 ================= */
const PORTAL_KEYS = {
  name: ['title', 'name', 'courseName', 'scheduleTitle', 'calendarName', 'subject'],
  room: ['location', 'place', 'address', 'room', 'classroom', 'coursePlace', 'site', 'venue'],
  start: ['startTime', 'startDate', 'start', 'beginTime', 'startDateTime'],
  end: ['endTime', 'endDate', 'end', 'endDateTime'],
  day: ['dayOfWeek', 'weekDay', 'weekday', 'day'],
  sectionStart: ['startSection', 'sectionStart', 'section'],
  sectionEnd: ['endSection', 'sectionEnd']
};

function pickField(o, keys) {
  for (const k of keys) if (o[k] !== undefined && o[k] !== null && o[k] !== '') return o[k];
  const lower = {};
  Object.keys(o).forEach(k => { lower[k.toLowerCase()] = o[k]; });
  for (const k of keys) {
    const v = lower[k.toLowerCase()];
    if (v !== undefined && v !== null && v !== '') return v;
  }
  return '';
}

function normDay(v, date) {
  if (date) return date.getDay() === 0 ? 7 : date.getDay();
  const s = String(v == null ? '' : v).trim();
  if (/^[1-7]$/.test(s)) return +s;
  const m = /周?([一二三四五六日天])/.exec(s);
  if (m) { const i = '一二三四五六日'.indexOf(m[1]); return i >= 0 ? i + 1 : 7; }
  const en = { mon: 1, tue: 2, wed: 3, thu: 4, fri: 5, sat: 6, sun: 7 };
  const low = s.toLowerCase();
  for (const k in en) if (low.indexOf(k) === 0) return en[k];
  return 0;
}

/** 识别单条门户记录：区分标准课程与非课表个人日程/全天事件 */
function classifyPortalItem(it) {
  const name = String(pickField(it, PORTAL_KEYS.name) || '').trim();
  if (!name) return null;
  const remark = String(pickField(it, ['remark', 'description', 'memo']) || '');
  const calName = String(it.calendarName || '').trim();
  const wholeDay = String(it.isWholeDay || '') === '1' || it.isWholeDay === true;
  // 支持单节次（如「节次:9节」）与多节次（如「节次:5-8节」）
  const sec = /节次[:：]\s*(\d+)(?:\s*[-–~至]\s*(\d+))?\s*节/.exec(remark);

  const sds = String(pickField(it, ['startDateStr', 'startDate', 'startTime', 'start']) || '');
  let dateObj = null, startMin = null;
  let m = /(\d{4})-(\d{1,2})-(\d{1,2})[ T](\d{1,2}):(\d{2})/.exec(sds);
  if (m) {
    dateObj = new Date(+m[1], +m[2] - 1, +m[3]);
    startMin = (+m[4]) * 60 + (+m[5]);
  } else {
    m = /(\d{4})-(\d{1,2})-(\d{1,2})/.exec(sds);
    if (m) dateObj = new Date(+m[1], +m[2] - 1, +m[3]);
    const st = /(\d{1,2}):(\d{2})/.exec(String(pickField(it, ['startTime']) || ''));
    if (st) startMin = (+st[1]) * 60 + (+st[2]);
  }
  let endMin = null;
  const eds = String(pickField(it, ['endDateStr', 'endDate', 'endTime', 'end']) || '');
  const et = /(\d{1,2}):(\d{2})/.exec(eds);
  if (et) endMin = (+et[1]) * 60 + (+et[2]);

  // 全天事项，或明确非「课程表」且备注无「节次」的个人日程，归入日程 events，避免污染第1-2节课表网格
  const isNonCourseEvent = wholeDay || (calName && calName !== '课程表' && !sec && !pickField(it, PORTAL_KEYS.sectionStart));
  if (isNonCourseEvent) {
    if (!dateObj) return null;
    const room = String(pickField(it, ['address', 'location', 'place', 'room']) || '').trim();
    return {
      kind: 'event',
      event: {
        portalKey: String(it.id || it.calendarId || (name + '|' + ymd(dateObj))),
        title: name,
        date: ymd(dateObj),
        start: (!wholeDay && startMin != null) ? min2hm(startMin) : '',
        end: (!wholeDay && endMin != null) ? min2hm(endMin) : '',
        note: [room, remark].filter(Boolean).join(' · '),
        repeat: 'none',
        fromPortal: true
      }
    };
  }

  const room = String(pickField(it, ['address', 'location', 'place', 'room', 'classroom', 'coursePlace']) || '').trim();
  const teacher = (function () {
    const tm = /任课教师[:：]\s*([^;；]+)/.exec(remark);
    return tm ? tm[1].trim() : '';
  })();

  let start = 0, span = 0;
  if (sec) {
    start = +sec[1];
    const endSec = sec[2] !== undefined ? +sec[2] : start;
    span = Math.max(1, endSec - start + 1);
  } else {
    const ss = pickField(it, PORTAL_KEYS.sectionStart);
    const se = pickField(it, PORTAL_KEYS.sectionEnd);
    if (/^\d+$/.test(String(ss))) {
      start = +ss;
      span = Math.max(1, (/^\d+$/.test(String(se)) ? +se : start) - start + 1);
    }
  }

  let day = normDay(pickField(it, PORTAL_KEYS.day), dateObj);
  if (!day) day = 1;

  if (!start && startMin != null) start = minutesToPeriodStart(startMin);
  if (!span) {
    span = (startMin != null && endMin != null && endMin > startMin)
      ? Math.max(1, minutesToPeriodEnd(endMin) - start + 1) : 2;
  }
  start = Math.min(Math.max(1, start || 1), data.periods.length);
  span = Math.min(span, data.periods.length - start + 1);

  return {
    kind: 'course',
    course: {
      name,
      room,
      day,
      start,
      span,
      teacher,
      source: 'portal',
      date: dateObj ? ymd(dateObj) : ''
    }
  };
}

/** 解析门户 getSection 接口返回的节次作息时间表 */
function parsePortalSections(rawSection) {
  if (!rawSection) return null;
  let j = rawSection;
  if (typeof rawSection === 'string') {
    try { j = JSON.parse(rawSection); } catch (e) { return null; }
  }
  if (!j || (j.code !== undefined && j.code !== 0)) return null;
  const cands = [];
  const walk = (o, d) => {
    if (!o || typeof o !== 'object' || d > 6) return;
    if (Array.isArray(o)) {
      if (o.length >= 6 && o.length <= 16 && o.every(x => x && typeof x === 'object')) cands.push(o);
      o.forEach(x => walk(x, d + 1));
      return;
    }
    Object.keys(o).forEach(k => walk(o[k], d + 1));
  };
  walk(j, 0);
  for (const arr of cands) {
    const parsed = [];
    arr.forEach((it, idx) => {
      const nRaw = pickField(it, ['section', 'sectionNum', 'num', 'index', 'sort', 'id', 'jc']);
      const sRaw = String(pickField(it, ['startTime', 'beginTime', 'start', 'kssj']) || '');
      const eRaw = String(pickField(it, ['endTime', 'finishTime', 'end', 'jssj']) || '');
      const sm = /(\d{1,2}):(\d{2})/.exec(sRaw);
      const em = /(\d{1,2}):(\d{2})/.exec(eRaw);
      if (sm && em) {
        const n = /^\d+$/.test(String(nRaw)) ? +nRaw : (idx + 1);
        parsed.push({ n, s: pad(+sm[1]) + ':' + pad(+sm[2]), e: pad(+em[1]) + ':' + pad(+em[2]) });
      }
    });
    if (parsed.length >= 8) {
      parsed.sort((a, b) => a.n - b.n);
      return parsed;
    }
  }
  return null;
}

function findScheduleItems(root) {
  const out = [], seen = new Set();
  const walk = (o, depth) => {
    if (!o || typeof o !== 'object' || depth > 8) return;
    if (Array.isArray(o)) {
      o.forEach(x => {
        if (!x || typeof x !== 'object' || Array.isArray(x)) return;
        const hasName = !!pickField(x, PORTAL_KEYS.name);
        const hasTime = !!(pickField(x, ['startDateStr', 'startDate', 'startTime', 'start']) ||
                           pickField(x, PORTAL_KEYS.sectionStart) || pickField(x, PORTAL_KEYS.day));
        if (hasName && hasTime) {
          const key = x.id || x.calendarId || (x.title + '|' + (x.startDateStr || x.startTime));
          if (!seen.has(key)) { seen.add(key); out.push(x); }
        }
        walk(x, depth + 1);
      });
      return;
    }
    Object.keys(o).forEach(k => walk(o[k], depth + 1));
  };
  walk(root, 0);
  return out;
}

function courseIdentityKey(c) {
  return [c.name, c.day, c.start, c.span, c.room || ''].join('|');
}

function isPortalCourse(c) {
  if (!c || c.custom || c.manual) return false;
  return c.source === 'portal' || !!(c.dates && c.dates.length);
}

/** 计算新拉取的门户课表与现有门户课表在查询区间内的差异（用于调课/停课提示） */
function computePortalDiff(incomingCourses, range) {
  const rStart = (Array.isArray(range) && range[0]) ? range[0] : '0000-00-00';
  const rEnd = (Array.isArray(range) && range[1]) ? range[1] : '9999-12-31';

  const oldSet = new Set();
  const oldByKey = new Map();
  (data.courses || []).filter(isPortalCourse).forEach(c => {
    const k = courseIdentityKey(c);
    oldByKey.set(k, c);
    (c.dates || []).forEach(d => {
      if (d >= rStart && d <= rEnd) oldSet.add(k + '@' + d);
    });
  });

  const newSet = new Set();
  const addedByCourse = new Map();
  const removedByCourse = new Map();

  incomingCourses.forEach(c => {
    const k = courseIdentityKey(c);
    (c.dates || []).forEach(d => {
      if (d >= rStart && d <= rEnd) {
        const inst = k + '@' + d;
        newSet.add(inst);
        if (!oldSet.has(inst)) {
          if (!addedByCourse.has(k)) addedByCourse.set(k, { c, dates: [] });
          addedByCourse.get(k).dates.push(d);
        }
      }
    });
  });

  oldSet.forEach(inst => {
    if (!newSet.has(inst)) {
      const idx = inst.lastIndexOf('@');
      const k = inst.slice(0, idx), d = inst.slice(idx + 1);
      const c = oldByKey.get(k);
      if (c) {
        if (!removedByCourse.has(k)) removedByCourse.set(k, { c, dates: [] });
        removedByCourse.get(k).dates.push(d);
      }
    }
  });

  let addedCount = 0, removedCount = 0;
  addedByCourse.forEach(v => { addedCount += v.dates.length; });
  removedByCourse.forEach(v => { removedCount += v.dates.length; });

  return {
    isFirstImport: oldByKey.size === 0,
    unchanged: addedCount === 0 && removedCount === 0 && oldByKey.size > 0,
    addedCount,
    removedCount,
    addedList: Array.from(addedByCourse.values()),
    removedList: Array.from(removedByCourse.values())
  };
}

/**
 * 合并门户课表：
 * 1) 100% 保留用户自建任务（c.custom，含每周重复 dates=[]）与手动添加课程（c.manual）
 * 2) 在查询区间 [rStart, rEnd] 内以门户最新数据为准（支持调课、停课自动消去旧课），区间外历史周次保留
 */
function mergeCourses(incomingCourses, portalEvents, range) {
  const rStart = (Array.isArray(range) && range[0]) ? range[0] : '';
  const rEnd = (Array.isArray(range) && range[1]) ? range[1] : '';

  const preserved = (data.courses || []).filter(c => c.custom || c.manual);
  const oldPortalMap = new Map();
  (data.courses || []).filter(isPortalCourse).forEach(c => {
    oldPortalMap.set(courseIdentityKey(c), c);
  });

  const nextPortalMap = new Map();
  // 先保留查询区间外的历史门户上课日期
  if (rStart && rEnd) {
    oldPortalMap.forEach((c, k) => {
      const outside = (c.dates || []).filter(d => d < rStart || d > rEnd);
      if (outside.length) {
        nextPortalMap.set(k, Object.assign({}, c, { dates: outside, source: 'portal' }));
      }
    });
  }

  let added = 0, updated = 0;
  incomingCourses.forEach(c => {
    const k = courseIdentityKey(c);
    const prev = oldPortalMap.get(k);
    const cur = nextPortalMap.get(k);
    if (cur) {
      const set = new Set(cur.dates || []);
      (c.dates || []).forEach(d => set.add(d));
      cur.dates = Array.from(set).sort();
      if (c.teacher && !cur.teacher) cur.teacher = c.teacher;
      updated++;
    } else {
      const base = prev ? Object.assign({}, prev, c, {
        id: prev.id,
        hue: prev.hue,
        doneDates: prev.doneDates || [],
        dates: (c.dates || []).slice().sort(),
        source: 'portal'
      }) : Object.assign({ id: uid(), source: 'portal' }, c, {
        dates: (c.dates || []).slice().sort()
      });
      nextPortalMap.set(k, base);
      if (prev) updated++; else added++;
    }
  });

  data.courses = preserved.concat(Array.from(nextPortalMap.values()));

  // 非课表类的门户个人日程按 portalKey 去重合并到 events
  let evAdded = 0;
  if (Array.isArray(portalEvents) && portalEvents.length) {
    const existingKeys = new Set((data.events || []).map(e => e.portalKey || (e.title + '|' + e.date)));
    portalEvents.forEach(ev => {
      const ek = ev.portalKey || (ev.title + '|' + ev.date);
      if (!existingKeys.has(ek)) {
        existingKeys.add(ek);
        data.events.push(Object.assign({ id: uid() }, ev));
        evAdded++;
      }
    });
  }

  return { added, updated, preservedCount: preserved.length, evAdded };
}

function showPortalError(msg, rawDump) {
  window.__lastRawPortal = rawDump || '';
  openSheet(`<h3>导入失败</h3>
    <div class="card muted" style="font-size:13px;line-height:1.7">${esc(msg)}</div>
    <div class="sheet-actions">
      ${rawDump ? '<button class="btn" id="pe-copy">复制原始数据</button>' : ''}
      <button class="btn primary" id="pe-close">知道了</button>
    </div>`);
  const c = $('#pe-copy');
  if (c) c.onclick = async () => { const ok = await copyText(rawDump); toast(ok ? '已复制原始数据' : '复制失败'); };
  const b = $('#pe-close');
  if (b) b.onclick = closeSheet;
}

function openPortalPreview(courses, portalEvents, rawDump, range, diff, silentMode) {
  window.__lastRawPortal = rawDump;
  const total = courses.reduce((n, c) => n + ((c.dates && c.dates.length) || 0), 0);
  const allDates = [];
  courses.forEach(c => (c.dates || []).forEach(d => allDates.push(d)));
  allDates.sort();
  const rangeTxt = allDates.length ? `（${allDates[0].slice(5)} – ${allDates[allDates.length - 1].slice(5)}）` : '';

  let diffHtml = '';
  if (diff && !diff.isFirstImport) {
    if (diff.unchanged) {
      diffHtml = `<div class="card" style="border-color:rgba(22,163,74,.35);background:rgba(22,163,74,.06);font-size:12.5px">
        ✓ 与本机现有课表比对一致，近期无调课或停课变动。
      </div>`;
    } else {
      const changeRows = [];
      diff.addedList.slice(0, 12).forEach(x => {
        const r = periodRange(x.c.start, x.c.span);
        changeRows.push(`<div style="padding:4px 0"><span class="dtag add">+新增 ${x.dates.length} 节</span><b>${esc(x.c.name)}</b> · 周${WEEK_CN[x.c.day - 1]} ${r.s}${x.c.room ? ' · ' + esc(x.c.room) : ''}</div>`);
      });
      diff.removedList.slice(0, 12).forEach(x => {
        const r = periodRange(x.c.start, x.c.span);
        changeRows.push(`<div style="padding:4px 0"><span class="dtag del">-调走/停课 ${x.dates.length} 节</span><b>${esc(x.c.name)}</b> · 周${WEEK_CN[x.c.day - 1]} ${r.s}</div>`);
      });
      diffHtml = `<div class="card" style="font-size:12.5px">
        <div class="card-title"><span>检测到课表变动</span><span class="muted">+${diff.addedCount} / -${diff.removedCount} 节</span></div>
        ${changeRows.join('')}
      </div>`;
    }
  }

  const rows = courses.slice().sort((a, b) => a.day - b.day || a.start - b.start).slice(0, 40).map(c => {
    const r = periodRange(c.start, c.span);
    return `<div class="rowitem">
      <div class="timebox"><b>周${WEEK_CN[c.day - 1]}</b>${r.s}</div>
      <div class="rowmain"><div class="rowtitle">${esc(c.name)}</div>
        <div class="rowmeta">第 ${c.start}–${c.start + c.span - 1} 节${c.room ? ' · ' + esc(c.room) : ''}${c.dates && c.dates.length ? ' · ' + c.dates.length + ' 次' : ''}</div></div>
    </div>`;
  }).join('');

  const customCount = (data.courses || []).filter(c => c.custom || c.manual).length;
  openSheet(`<h3>${silentMode ? '同步结果：' : '识别到 '}${courses.length} 门课${total ? ' / ' + total + ' 节课' + rangeTxt : ''}</h3>
    ${diffHtml}
    <div class="card" style="max-height:38vh;overflow:auto">${rows}</div>
    <div class="muted" style="margin:6px 0 0;font-size:11.5px">
      确认后将同步门户课程${portalEvents.length ? `（另含 ${portalEvents.length} 条门户日程）` : ''}；你自建的任务与手动添加的课程${customCount ? `（共 ${customCount} 项）` : ''}会完整保留。
    </div>
    <div class="sheet-actions">
      <button class="btn" id="pp-raw">复制原始数据</button>
      <button class="btn primary" id="pp-ok">确认同步</button>
    </div>`);

  $('#pp-ok').onclick = () => {
    const r = mergeCourses(courses, portalEvents, range);
    save();
    closeSheet();
    refresh();
    toast(`同步完成：课程 ${courses.length} 门，保留自建 ${r.preservedCount} 项`);
  };
  $('#pp-raw').onclick = async () => {
    const ok = await copyText(rawDump);
    toast(ok ? '已复制' : '复制失败');
  };
}

function importFromPortal(rawText, options = {}) {
  const silent = !!options.silent;
  jsDiag((silent ? 'silentPortal ' : 'importPortal ') + '收到 ' + (rawText || '').length + ' 字节');
  let payload;
  try { payload = JSON.parse(rawText); } catch (e) {
    if (silent) return fallbackToInteractivePortal('返回非 JSON');
    return showPortalError('返回的数据不是 JSON', rawText);
  }
  if (payload.needLogin || payload.token === 'no') {
    if (silent) return fallbackToInteractivePortal(payload.reason || '登录态已过期');
    return showPortalError('还没有登录门户，请先在页面中登录一次', rawText);
  }
  if (payload.fatal) {
    if (silent) return fallbackToInteractivePortal(payload.fatal);
    return showPortalError('读取失败：' + payload.fatal, rawText);
  }

  // 1) 可选：自动同步门户节次时间表 getSection
  if (payload.section && (!data.prefs || data.prefs.autoSyncPeriods !== false)) {
    const secs = parsePortalSections(payload.section);
    if (secs && secs.length >= 8) {
      data.periods = secs;
      jsDiag('已同步门户作息节次 ' + secs.length + ' 节');
    }
  }

  // 2) 教学周映射
  if (payload.weeks && typeof payload.weeks === 'object' && Object.keys(payload.weeks).length) {
    data.weekMap = Object.assign({}, data.weekMap || {}, payload.weeks);
    jsDiag('周号映射 ' + Object.keys(payload.weeks).length + ' 周');
  }

  if (payload.week) {
    try {
      const wj = JSON.parse(payload.week);
      const arr = (wj && wj.code === 0 && wj.data && wj.data.data && wj.data.data.date) || [];
      const nums = arr.map(x => parseInt(x, 10)).filter(n => !isNaN(n) && n > 0);
      if (nums.length) {
        data.teachWeek = { week: nums[0], anchor: ymd(mondayOf(new Date())) };
        jsDiag('教学周=' + nums[0] + ' anchor=' + data.teachWeek.anchor);
      }
    } catch (e) { jsDiag('教学周解析失败: ' + e); }
  }

  // 3) 提取事件列表
  const bodies = [];
  if (Array.isArray(payload.log)) payload.log.forEach(x => { if (x && x.b) bodies.push({ src: x.u || '', body: x.b }); });
  const replay = payload.replay || {};
  Object.keys(replay).forEach(k => { if (replay[k]) bodies.push({ src: k, body: replay[k] }); });

  let items = [], rawDump = rawText;
  let sawAuthErr = false;
  bodies.forEach(c => {
    let j = null;
    try { j = JSON.parse(c.body); } catch (e) { return; }
    if (!j) return;
    if (j.code !== undefined && j.code !== 0) {
      if (String(j.message || '').indexOf('权限') >= 0 || j.code === 401 || j.code === -1) sawAuthErr = true;
      return;
    }
    const found = findScheduleItems(j);
    if (found.length > items.length) { items = found; rawDump = c.body; }
  });

  if (!items.length) {
    if (silent && sawAuthErr) return fallbackToInteractivePortal('门户登录已过期');
    if (silent) {
      toast('静默同步未读到课程，正在打开门户页面…');
      return fallbackToInteractivePortal('空课表响应');
    }
    return showPortalError('接口通了，但没认出课表结构（看到 ' + bodies.length + ' 个接口响应）。可复制原始数据排查。', rawText);
  }

  const byKey = new Map();
  const portalEvents = [];
  items.map(classifyPortalItem).filter(Boolean).forEach(res => {
    if (res.kind === 'event') {
      portalEvents.push(res.event);
      return;
    }
    const c = res.course;
    const k = courseIdentityKey(c);
    let t = byKey.get(k);
    if (!t) { t = Object.assign({}, c, { dates: [] }); byKey.set(k, t); }
    if (c.date && t.dates.indexOf(c.date) < 0) t.dates.push(c.date);
  });

  const uniq = Array.from(byKey.values());
  uniq.forEach(c => c.dates.sort());
  jsDiag('识别到 ' + uniq.length + ' 门课，日程 ' + portalEvents.length + ' 条');

  const range = payload.range || [];
  const diff = computePortalDiff(uniq, range);

  // 静默同步且完全无调课变动时：直接更新时间锚点并轻提示，无需弹窗打扰！
  if (silent && diff.unchanged && !portalEvents.length) {
    save();
    refresh();
    const total = uniq.reduce((n, c) => n + c.dates.length, 0);
    toast(`✓ 已是最新课表（${uniq.length} 门 / ${total} 节，无调课变动）`, 2400);
    return;
  }

  openPortalPreview(uniq, portalEvents, rawDump, range, diff, silent);
}

function setSyncBtnBusy(busy) {
  state.syncing = busy;
  const b = $('#btnImportTop');
  if (!b) return;
  b.classList.toggle('syncing', busy);
  b.textContent = busy ? '同步中…' : '导入/刷新';
}

function fallbackToInteractivePortal(reason) {
  jsDiag('静默同步回退登录页: ' + reason);
  setSyncBtnBusy(false);
  if (window.Android && window.Android.openPortal) {
    window.Android.openPortal();
  } else {
    toast('这个功能需要在安装版 App 里使用');
  }
}

/** 触发门户导入或静默刷新 */
function triggerPortalImport(forceInteractive) {
  if (typeof window.Android === 'undefined') {
    toast('门户导入需要在安装版 App 里使用（可先在设置加载示例体验）');
    return;
  }
  if (!forceInteractive && data.prefs && data.prefs.silentRefresh !== false && window.Android.silentSyncPortal) {
    if (state.syncing) return;
    setSyncBtnBusy(true);
    toast('正在后台同步门户课表…', 2500);
    try {
      window.Android.silentSyncPortal();
      return;
    } catch (e) {
      setSyncBtnBusy(false);
    }
  }
  if (window.Android.openPortal) window.Android.openPortal();
}

