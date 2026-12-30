/* ================= 02. 课表同步（融合门户 + 强智教务一手兜底）、作息校准与调课对比 ================= */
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
  const m = /(?:星期|周)?([一二三四五六日天])/.exec(s);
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

/* ---------- 强智教务系统（jwxt）原生一手 20 周课表兜底解析 ---------- */
function cleanJwxtCourseName(raw) {
  return String(raw || '')
    .replace(/\s+/g, ' ')
    .replace(/\[(?:讲课|课堂讲授|理论|实验|实践|上机|讨论|习题|体育|实训)\]$/g, '')
    .trim();
}

function cleanJwxtRoom(raw) {
  const s = String(raw || '').trim();
  if (!s) return '';
  const m = /^([^(（]+)[(（](.+)[)）]$/.exec(s);
  if (m) {
    const prefix = m[1].trim(), inner = m[2].trim();
    if (inner.indexOf(prefix) === 0) return inner;
  }
  return s;
}

function parseJwxtWeekSpec(specStr, maxWeek) {
  const maxW = Math.max(20, maxWeek || 20);
  const noSec = String(specStr || '').replace(/\[[^\]]*\]/g, '').replace(/\d+\s*[-–~]\s*\d+\s*节/g, '');
  const globalOdd = /单/.test(noSec);
  const globalEven = /双/.test(noSec);
  const set = new Set();
  noSec.split(/[,，、;；]/).forEach(seg => {
    const odd = /单/.test(seg) || globalOdd;
    const even = /双/.test(seg) || globalEven;
    const re = /(\d{1,2})(?:\s*[-–~至]\s*(\d{1,2}))?/g;
    let m;
    while ((m = re.exec(seg))) {
      const a = parseInt(m[1], 10);
      const b = m[2] !== undefined ? parseInt(m[2], 10) : a;
      if (isNaN(a) || isNaN(b)) continue;
      const lo = Math.max(1, Math.min(a, b));
      const hi = Math.min(maxW + 5, Math.max(a, b));
      for (let w = lo; w <= hi; w++) {
        if (odd && !even && w % 2 === 0) continue;
        if (even && !odd && w % 2 === 1) continue;
        set.add(w);
      }
    }
  });
  return Array.from(set).sort((a, b) => a - b);
}

function resolveJwxtWeek1Monday(jwxtObj) {
  // 1) 若门户 getWeekOfTeaching 已写入当前教学周锚点，直接反推第 1 周周一
  if (data.teachWeek && data.teachWeek.week > 0 && data.teachWeek.anchor) {
    return mondayOf(addDays(parseYmd(data.teachWeek.anchor), -(data.teachWeek.week - 1) * 7));
  }
  const term = String((jwxtObj && (jwxtObj.activeTerm || jwxtObj.term)) || defaultAcademicTerm());
  const tm = /^(20\d{2})-(20\d{2})-([12])$/.exec(term);
  const startYear = tm ? (+tm[3] === 1 ? +tm[1] : +tm[2]) : new Date().getFullYear();

  // 2) 从教务 mainV_index_loadkb.htmlx?zc=1 的表头提取第 1 周「周一 MM-DD」
  const w1Html = String((jwxtObj && jwxtObj.kbWeek1Html) || '');
  const hm = /周一\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})/.exec(w1Html);
  if (hm) {
    const m = +hm[1], d = +hm[2];
    let y = startYear;
    if (tm && +tm[3] === 1 && m <= 2) y = +tm[2];
    return mondayOf(new Date(y, m - 1, d));
  }

  // 3) 从教务首页当前周次 kbCurZc 反推
  if (jwxtObj && jwxtObj.kbCurZc > 0) {
    return mondayOf(addDays(mondayOf(new Date()), -(jwxtObj.kbCurZc - 1) * 7));
  }

  // 4) 学期日历安全回退（秋季 9 月首个周一，春季 3 月首个周一）
  const approx = new Date(startYear, (tm && +tm[3] === 2) ? 2 : 8, 1);
  while (approx.getDay() !== 1) approx.setDate(approx.getDate() + 1);
  return approx;
}

/** 从强智教务 xskb_list.do HTML 解析完整学期课程与 1~20 周日期映射 */
function parseJwxtTimetable(jwxtObj) {
  if (!jwxtObj || typeof jwxtObj !== 'object') return null;
  const html = String(jwxtObj.kbHtml || '').trim();
  if (!html || (html.indexOf('qz-weeklyTable') < 0 && html.indexOf('kbcontent') < 0 && html.indexOf('星期一') < 0)) {
    return null;
  }

  const doc = new DOMParser().parseFromString(html, 'text/html');
  const tables = Array.from(doc.querySelectorAll('table'));
  const table = tables.find(tb => /星期一/.test(tb.textContent || '') && /星期五/.test(tb.textContent || ''));
  if (!table) return null;

  const maxW = Math.max(20, parseInt(jwxtObj.kbMaxWeek, 10) || 20);
  const week1Mon = resolveJwxtWeek1Monday(jwxtObj);
  const weekMap = {};
  for (let w = 1; w <= maxW; w++) {
    weekMap[ymd(addDays(week1Mon, (w - 1) * 7))] = w;
  }
  const curMonStr = ymd(mondayOf(new Date()));
  const curWeekNum = weekMap[curMonStr] || (jwxtObj.kbCurZc > 0 ? jwxtObj.kbCurZc : 0);

  // 构建 2D 表格矩阵，精确处理左侧「上午/下午」rowspan 合并列，杜绝星期列偏移
  const trs = Array.from(table.querySelectorAll('tr'));
  const grid = [];
  trs.forEach((tr, r) => {
    if (!grid[r]) grid[r] = [];
    let c = 0;
    Array.from(tr.children).forEach(cell => {
      if (!/^(TD|TH)$/i.test(cell.tagName)) return;
      while (grid[r][c]) c++;
      const rs = Math.max(1, parseInt(cell.getAttribute('rowspan'), 10) || 1);
      const cs = Math.max(1, parseInt(cell.getAttribute('colspan'), 10) || 1);
      for (let dr = 0; dr < rs; dr++) {
        if (!grid[r + dr]) grid[r + dr] = [];
        for (let dc = 0; dc < cs; dc++) {
          grid[r + dr][c + dc] = { cell, origin: dr === 0 && dc === 0 };
        }
      }
      c += cs;
    });
  });

  const colToDay = {};
  grid.slice(0, 3).forEach(row => {
    (row || []).forEach((slot, colIdx) => {
      if (!slot || !slot.origin || colToDay[colIdx]) return;
      const txt = (slot.cell.textContent || '').trim();
      const dm = /(?:星期|周)\s*([一二三四五六日天])/.exec(txt);
      if (dm) colToDay[colIdx] = normDay(dm[1]);
    });
  });

  const maxPeriods = (data.periods && data.periods.length) || 10;
  const byKey = new Map();

  function addParsedEntry(name, room, teacher, day, start, span, weeks) {
    if (!name || !day || !weeks.length) return;
    const s = Math.min(Math.max(1, start || 1), maxPeriods);
    const sp = Math.min(Math.max(1, span || 2), maxPeriods - s + 1);
    const dates = weeks.map(w => ymd(addDays(week1Mon, (w - 1) * 7 + (day - 1))));
    const cObj = { name, room, teacher, day, start: s, span: sp, source: 'portal' };
    const k = courseIdentityKey(cObj);
    let cur = byKey.get(k);
    if (!cur) {
      cur = Object.assign({}, cObj, { dates: [] });
      byKey.set(k, cur);
    }
    dates.forEach(ds => { if (cur.dates.indexOf(ds) < 0) cur.dates.push(ds); });
  }

  let defaultRowSec = 1;
  grid.forEach(row => {
    if (!row || !row.length) return;
    let rowSec = 0;
    row.forEach((slot, colIdx) => {
      if (colToDay[colIdx] || !slot || !slot.origin) return;
      const txt = (slot.cell.textContent || '').trim();
      const sm = /第?\s*0?(\d{1,2})\s*(?:[,，、\-–~]\s*0?(\d{1,2}))?\s*节/.exec(txt);
      if (sm && !rowSec) rowSec = +sm[1];
    });
    const hasCourseCells = row.some((slot, colIdx) => colToDay[colIdx] && slot && slot.origin && slot.cell.tagName === 'TD');
    if (!hasCourseCells) return;
    if (!rowSec) rowSec = defaultRowSec;
    defaultRowSec = Math.min(maxPeriods, rowSec + 2);

    row.forEach((slot, colIdx) => {
      const day = colToDay[colIdx];
      if (!day || !slot || !slot.origin || slot.cell.tagName !== 'TD') return;
      const td = slot.cell;

      // 模式 A：中南林强智新版 Layui 列表项 li.courselists-item
      const items = Array.from(td.querySelectorAll('li.courselists-item'));
      if (items.length) {
        items.forEach(li => {
          const titleEl = li.querySelector('.qz-hasCourse-title');
          const name = cleanJwxtCourseName(titleEl ? titleEl.textContent : '');
          if (!name) return;
          const detail = (li.textContent || '').replace(/\s+/g, ' ');
          const tm = /老师[:：]\s*([^;；]+)/.exec(detail);
          const wm = /时间[:：]\s*([^;；]+)/.exec(detail);
          const rm = /地点[:：]\s*([^;；]+)/.exec(detail);
          const teacher = tm ? tm[1].trim() : '';
          const timeStr = wm ? wm[1].trim() : '';
          const room = rm ? cleanJwxtRoom(rm[1]) : '';
          const secM = /\[0?(\d{1,2})(?:\s*[-–~,、]\s*0?(\d{1,2}))?\s*节\]/.exec(timeStr)
            || /0?(\d{1,2})\s*[-–~]\s*0?(\d{1,2})\s*节/.exec(timeStr);
          const start = secM ? (+secM[1]) : rowSec;
          const endS = secM ? (+(secM[2] || secM[1])) : (start + 1);
          const weeks = parseJwxtWeekSpec(timeStr, maxW);
          addParsedEntry(name, room, teacher, day, start, Math.max(1, endS - start + 1), weeks);
        });
        return;
      }

      // 模式 B：强智经典 div.kbcontent 结构兼容
      const kbDiv = td.querySelector('.kbcontent');
      if (kbDiv && (kbDiv.textContent || '').trim()) {
        const blocks = kbDiv.innerHTML.split(/-----+|<hr[^>]*>/i);
        blocks.forEach(bHtml => {
          const frag = new DOMParser().parseFromString('<div>' + bHtml + '</div>', 'text/html').body.firstChild;
          if (!frag) return;
          const firstText = (frag.childNodes[0] && frag.childNodes[0].textContent) || '';
          const name = cleanJwxtCourseName(firstText);
          if (!name) return;
          const tEl = frag.querySelector('font[title*="老师"],font[title*="教师"]');
          const wEl = frag.querySelector('font[title*="周次"]');
          const rEl = frag.querySelector('font[title*="教室"],font[title*="地点"]');
          const wStr = wEl ? wEl.textContent : (frag.textContent || '');
          const secM = /\[0?(\d{1,2})(?:\s*[-–~,、]\s*0?(\d{1,2}))?\s*节\]/.exec(wStr);
          const start = secM ? (+secM[1]) : rowSec;
          const endS = secM ? (+(secM[2] || secM[1])) : (start + 1);
          const weeks = parseJwxtWeekSpec(wStr, maxW);
          addParsedEntry(
            name,
            cleanJwxtRoom(rEl ? rEl.textContent : ''),
            tEl ? tEl.textContent.trim() : '',
            day,
            start,
            Math.max(1, endS - start + 1),
            weeks
          );
        });
      }
    });
  });

  const courses = Array.from(byKey.values());
  courses.forEach(c => c.dates.sort());
  if (!courses.length) return null;

  return {
    courses,
    weekMap,
    teachWeek: curWeekNum > 0 ? { week: curWeekNum, anchor: curMonStr } : null,
    range: [ymd(week1Mon), ymd(addDays(week1Mon, maxW * 7 - 1))]
  };
}

function courseIdentityKey(c) {
  return [c.name, c.day, c.start, c.span, c.room || ''].join('|');
}

function isPortalCourse(c) {
  if (!c || c.custom || c.manual) return false;
  return c.source === 'portal' || !!(c.dates && c.dates.length);
}

/** 计算新拉取的课表与现有课表在查询区间内的差异（用于调课/停课提示） */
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

function mergeCourses(incomingCourses, portalEvents, range) {
  const rStart = (Array.isArray(range) && range[0]) ? range[0] : '';
  const rEnd = (Array.isArray(range) && range[1]) ? range[1] : '';

  const preserved = (data.courses || []).filter(c => c.custom || c.manual);
  const oldPortalMap = new Map();
  (data.courses || []).filter(isPortalCourse).forEach(c => {
    oldPortalMap.set(courseIdentityKey(c), c);
  });

  const nextPortalMap = new Map();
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

/** 将底层抓取异常翻译为用户能直接看懂的人话原因 */
function humanizeSyncFatal(rawFatal) {
  const s = String(rawFatal || '').trim();
  const low = s.toLowerCase();
  if (!s) return '连接学校服务器时发生未知中断，请稍后再试';
  if (low.indexOf('abort') >= 0 || low.indexOf('timeout') >= 0 || low.indexOf('timed out') >= 0 || s.indexOf('超时') >= 0) {
    return '连接学校服务器超时（可能学校网站当前访问人数较多或网络信号较弱），请稍后再试';
  }
  if (low.indexOf('failed to fetch') >= 0 || low.indexOf('networkerror') >= 0 || low.indexOf('disconnected') >= 0 || s.indexOf('未连接网络') >= 0) {
    return '手机当前未连接网络或无法访问学校网站，请检查 Wi-Fi 或移动数据开关';
  }
  if (low.indexOf('ssl') >= 0 || s.indexOf('安全校验') >= 0 || s.indexOf('校园网') >= 0) {
    return '网络安全校验未通过（若连着校园 Wi-Fi，请先打开手机浏览器完成校园网登录认证）';
  }
  if (low.indexOf('syntaxerror') >= 0 || low.indexOf('json') >= 0) {
    return '学校服务器临时返回了异常页面（可能正在维护），请稍后再试';
  }
  return s;
}

function showPortalError(reason, action, rawDump, opts = {}) {
  window.__lastRawPortal = rawDump || '';
  const needRelogin = !!opts.needRelogin;
  const title = opts.title || '课表同步未完成';
  const summaryHeader = [
    '【绘课表课表同步排查摘要】',
    '时间：' + new Date().toLocaleString('zh-CN', { hour12: false }),
    '问题说明：' + reason,
    '建议操作：' + (action || ''),
    '--- 以下为接口原始返回（供开发者排查） ---',
    String(rawDump || '').slice(0, 16000)
  ].join('\n');

  openSheet(`<h3>${esc(title)}</h3>
    <div class="card" style="font-size:13px;line-height:1.68">
      <div style="font-weight:600;margin-bottom:4px">原因说明</div>
      <div class="muted" style="font-size:13px;line-height:1.65;color:var(--text)">${esc(reason)}</div>
      ${action ? `<div style="font-weight:600;margin:10px 0 4px">解决办法</div>
      <div class="muted" style="font-size:12.5px;line-height:1.65">${esc(action)}</div>` : ''}
    </div>
    <div class="sheet-actions">
      ${needRelogin
        ? `<button class="btn" id="pe-close">关闭</button><button class="btn primary" id="pe-relogin">前往设置重新登录</button>`
        : `<button class="btn primary" id="pe-close">知道了</button>`}
    </div>
    ${rawDump ? `<div style="margin-top:8px;text-align:center"><button class="muted" style="font-size:11.5px;padding:4px 8px;text-decoration:underline" id="pe-copy">复制排查信息（向开发者反馈时使用）</button></div>` : ''}`);
  const c = $('#pe-copy');
  if (c) c.onclick = async () => { const ok = await copyText(summaryHeader); toast(ok ? '已复制排查摘要' : '复制失败'); };
  const rBtn = $('#pe-relogin');
  if (rBtn) {
    rBtn.onclick = () => {
      closeSheet();
      routeToSettingsForRelogin('请点击最顶端的「重新登录学校账号」完成同步');
    };
  }
  const b = $('#pe-close');
  if (b) b.onclick = closeSheet;
}

function openPortalPreview(courses, portalEvents, rawDump, range, diff, silentMode, sourceTag) {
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
      数据源：${esc(sourceTag || '融合门户')}${portalEvents.length ? `（另含 ${portalEvents.length} 条门户日程）` : ''}；你自建的任务与考试任务${customCount ? `（共 ${customCount} 项）` : ''}会完整保留。
    </div>
    <div class="sheet-actions">
      <button class="btn" id="pp-raw">复制诊断数据</button>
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

/** 提取门户原始 JSON 中的作息、教学周与课程列表（不直接写盘，方便空课表时平滑回退教务数据源） */
function extractPortalCoursesAndMeta(payload, rawText) {
  if (!payload || typeof payload !== 'object') return { courses: [], portalEvents: [], range: [], sawAuthErr: false, rawDump: rawText };

  if (payload.section) {
    const secs = parsePortalSections(payload.section);
    if (secs && secs.length >= 8) {
      data.periods = secs;
      jsDiag('已同步学校作息节次 ' + secs.length + ' 节');
    }
  }

  if (payload.weeks && typeof payload.weeks === 'object' && Object.keys(payload.weeks).length) {
    data.weekMap = Object.assign({}, data.weekMap || {}, payload.weeks);
  }

  if (payload.week) {
    try {
      const wj = JSON.parse(payload.week);
      const arr = (wj && wj.code === 0 && wj.data && wj.data.data && wj.data.data.date) || [];
      const nums = arr.map(x => parseInt(x, 10)).filter(n => !isNaN(n) && n > 0);
      if (nums.length) {
        data.teachWeek = { week: nums[0], anchor: ymd(mondayOf(new Date())) };
      }
    } catch (e) {}
  }

  const bodies = [];
  if (Array.isArray(payload.log)) payload.log.forEach(x => { if (x && x.b) bodies.push({ src: x.u || '', body: x.b }); });
  const replay = payload.replay || {};
  Object.keys(replay).forEach(k => { if (replay[k]) bodies.push({ src: k, body: replay[k] }); });

  let items = [], rawDump = rawText || '';
  const itemSeen = new Set();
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
    if (found.length) {
      found.forEach(x => {
        const key = String(x.id || x.calendarId || ((x.title || '') + '|' + (x.startDateStr || x.startTime || '')));
        if (!itemSeen.has(key)) {
          itemSeen.add(key);
          items.push(x);
        }
      });
      if (c.body.length > (rawDump ? 0 : -1) && c.src.indexOf('merged') >= 0) rawDump = c.body;
    }
  });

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

  const courses = Array.from(byKey.values());
  courses.forEach(c => c.dates.sort());
  return {
    courses,
    portalEvents,
    range: payload.range || [],
    sawAuthErr,
    rawDump
  };
}

function applyCoursesWithPolicy(courses, portalEvents, range, rawDump, opts = {}) {
  const silent = !!opts.silent;
  const autoConfirm = !!opts.autoConfirm;
  const sourceTag = opts.sourceTag || '融合门户';
  const diff = computePortalDiff(courses, range);

  if (autoConfirm || diff.isFirstImport) {
    mergeCourses(courses, portalEvents, range);
    save();
    refresh();
    return { appliedDirectly: true, diff };
  }

  if (silent && diff.unchanged && !portalEvents.length) {
    save();
    refresh();
    const total = courses.reduce((n, c) => n + c.dates.length, 0);
    toast(`✓ 已是最新课表（${courses.length} 门 / ${total} 节，无调课变动）`, 2400);
    return { appliedDirectly: true, diff };
  }

  openPortalPreview(courses, portalEvents, rawDump, range, diff, silent, sourceTag);
  return { appliedDirectly: false, diff };
}

function importFromPortal(rawText, options = {}) {
  const silent = !!options.silent;
  jsDiag((silent ? 'silentPortal ' : 'importPortal ') + '收到 ' + (rawText || '').length + ' 字节');
  let payload;
  try { payload = JSON.parse(rawText); } catch (e) {
    if (silent) return routeToSettingsForRelogin('学校登录状态已过期，请在「设置」最顶端重新登录');
    return showPortalError(
      '学校服务器返回了异常网页，未能读取到课表数据（常见于学校网站临时维护，或连着校园 Wi-Fi 但尚未完成校园网认证）。',
      '请先确认手机能正常上网，再点击下方按钮前往「设置」重新登录试一次。',
      rawText,
      { needRelogin: true }
    );
  }

  // 处理后台双源静默回退包（门户返回空数据时，MainActivity 已自动串联拉回强智教务一手课表）
  if (payload && payload.fromJwxtFallback) {
    if (payload.portalRaw) {
      try { extractPortalCoursesAndMeta(JSON.parse(payload.portalRaw), payload.portalRaw); } catch (e) {}
    }
    let jwxtObj = null;
    try { jwxtObj = JSON.parse(payload.jwxtRaw || '{}'); } catch (e) {}
    if (!jwxtObj || jwxtObj.needLogin) {
      return routeToSettingsForRelogin('学校登录已过期，请在「设置」最顶端点击重新登录');
    }
    const jwxtParsed = parseJwxtTimetable(jwxtObj);
    if (jwxtObj.unified || jwxtObj.inclass) {
      applyImportedExams(payload.jwxtRaw, { silent: true, quiet: true, stayOnTab: true });
    }
    if (jwxtParsed && jwxtParsed.courses.length) {
      data.weekMap = Object.assign({}, data.weekMap || {}, jwxtParsed.weekMap);
      if (!data.teachWeek && jwxtParsed.teachWeek) data.teachWeek = jwxtParsed.teachWeek;
      const res = applyCoursesWithPolicy(jwxtParsed.courses, [], jwxtParsed.range, payload.jwxtRaw, {
        silent,
        autoConfirm: false,
        sourceTag: '学校教务系统'
      });
      if (res.appliedDirectly && res.diff.isFirstImport) {
        toast(`✓ 已从教务系统导入 ${jwxtParsed.courses.length} 门课`, 2600);
      }
      return;
    }
    return showPortalError(
      '已成功连上学校融合门户和教务系统，但两个系统里目前都没有查到你本学期的排课记录。',
      '常见于寒暑假期间，或新学期教务处还没正式发布课表。你可以先登录学校教务网页确认是否已排课，排课后再点课表右上角「刷新」即可导入。',
      rawText,
      { title: '暂未查到本学期排课' }
    );
  }

  if (payload.needLogin || payload.token === 'no') {
    return routeToSettingsForRelogin('学校登录尚未完成或已过期，请在「设置」最顶端点击登录');
  }
  if (payload.fatal) {
    const friendlyFatal = humanizeSyncFatal(payload.fatal);
    if (silent) {
      toast('刷新课表未成功：' + friendlyFatal, 3200);
    } else {
      showPortalError(
        friendlyFatal,
        '请检查手机网络连接，或稍等片刻后再试。',
        rawText
      );
    }
    return;
  }

  const ext = extractPortalCoursesAndMeta(payload, rawText);
  if (!ext.courses.length) {
    if (silent && ext.sawAuthErr) return routeToSettingsForRelogin('学校登录已过期，请在「设置」最顶端重新登录');
    return showPortalError(
      '学校「融合门户」里暂时没有显示你的课程表。',
      '请点击下方「前往设置重新登录」，软件会自动改从「学校教务系统」直接导入你的完整课表。',
      rawText,
      { needRelogin: true }
    );
  }

  const res = applyCoursesWithPolicy(ext.courses, ext.portalEvents, ext.range, ext.rawDump, {
    silent,
    autoConfirm: false,
    sourceTag: '融合门户'
  });
  if (res.appliedDirectly && res.diff.isFirstImport) {
    toast(`✓ 已导入 ${ext.courses.length} 门课程`, 2400);
  }
}

/** 统一身份认证单次登录完成后的原子汇总入口（同时落地：门户/教务双源课表 + 期末随堂考试 + 平安打卡状态） */
function handleUnifiedLoginComplete(rawBundle) {
  setSyncBtnBusy(false);
  state.examSyncing = false;
  try { localStorage.setItem('hkb-init-login-done', '1'); } catch (e) {}

  let bundle;
  try { bundle = JSON.parse(rawBundle); } catch (e) {
    toast('读取学校返回的数据时出错，请重新尝试登录同步');
    return;
  }

  let courseCount = 0;
  let courseSource = '融合门户';
  let previewDeferred = false;

  // 1) 先尝试融合门户课表与作息节次
  let portalCourses = [], portalEvents = [], portalRange = [], portalDump = bundle.portalRaw || '';
  if (bundle.portalRaw) {
    try {
      const pObj = JSON.parse(bundle.portalRaw);
      if (pObj && !pObj.needLogin && !pObj.fatal) {
        const ext = extractPortalCoursesAndMeta(pObj, bundle.portalRaw);
        portalCourses = ext.courses;
        portalEvents = ext.portalEvents;
        portalRange = ext.range;
        portalDump = ext.rawDump;
      }
    } catch (e) {}
  }

  // 2) 解析强智教务包（一方面更新考试信息，另一方面在门户空课表时自动兜底提取一手 20 周课表）
  let jwxtObj = null;
  if (bundle.jwxtRaw) {
    try { jwxtObj = JSON.parse(bundle.jwxtRaw); } catch (e) {}
  }

  if (!portalCourses.length && jwxtObj && !jwxtObj.needLogin) {
    const jwxtKb = parseJwxtTimetable(jwxtObj);
    if (jwxtKb && jwxtKb.courses.length) {
      portalCourses = jwxtKb.courses;
      portalRange = jwxtKb.range;
      portalDump = bundle.jwxtRaw;
      courseSource = '教务系统兜底';
      data.weekMap = Object.assign({}, data.weekMap || {}, jwxtKb.weekMap);
      if (!data.teachWeek && jwxtKb.teachWeek) data.teachWeek = jwxtKb.teachWeek;
      jsDiag('门户无课程，已由强智教务一手兜底解析 ' + portalCourses.length + ' 门课');
    }
  }

  // 3) 写入考试安排并映射主课表考试任务（保持当前页，不强行跳页）
  let examCount = -1;
  if (bundle.jwxtRaw && jwxtObj && !jwxtObj.needLogin && !jwxtObj.fatal) {
    examCount = applyImportedExams(bundle.jwxtRaw, { silent: false, quiet: true, stayOnTab: true });
  }

  // 4) 合并落地课表（初次导入无感直存；已有旧课表且存在调课差异时弹对比确认单）
  if (portalCourses.length) {
    courseCount = portalCourses.length;
    const diff = computePortalDiff(portalCourses, portalRange);
    if (diff.isFirstImport || diff.unchanged) {
      mergeCourses(portalCourses, portalEvents, portalRange);
      if (examCount >= 0) syncExamsToCourseTasks({ forceRestore: false });
      save();
    } else {
      previewDeferred = true;
      openPortalPreview(portalCourses, portalEvents, portalDump, portalRange, diff, false, courseSource);
    }
  } else {
    save();
  }

  syncCheckinStateFromNative();
  refresh();

  if (!previewDeferred) {
    const parts = [];
    if (courseCount > 0) parts.push(`课表 ${courseCount} 门` + (courseSource === '教务系统兜底' ? '（教务兜底）' : ''));
    if (examCount >= 0) parts.push(`考试 ${examCount} 场`);
    if (bundle.checkinBound || checkinUi.state.loggedIn) {
      parts.push(checkinUi.state.auto ? '平安打卡已开启' : '打卡账号已就绪');
    }
    toast(parts.length ? ('✓ 登录同步完成：' + parts.join(' · ')) : '登录完成，暂未读取到新学期排课', 3200);
  }
}

function setSyncBtnBusy(busy) {
  state.syncing = busy;
  const b = $('#btnImportTop');
  if (!b) return;
  b.classList.toggle('syncing', busy);
  b.textContent = busy ? '同步中…' : '刷新';
}

/** 全局唯一重新登录引导：全应用仅在初次启动与「设置」最顶端提供登录入口 */
function routeToSettingsForRelogin(msg) {
  setSyncBtnBusy(false);
  state.examSyncing = false;
  switchTab('settings');
  window.scrollTo({ top: 0, behavior: 'smooth' });
  toast(msg || '请点击「设置」最顶端的登录按钮完成统一身份认证', 2800);
}

/** 启动统一身份认证全功能登录（仅由初次启动界面与设置最顶端大按钮调用） */
function openUnifiedLoginEntry() {
  try { localStorage.setItem('hkb-init-login-done', '1'); } catch (e) {}
  if (typeof window.Android === 'undefined') {
    toast('学校统一身份认证需在 Android 安装版 App 内使用（可先加载示例体验）', 2600);
    return;
  }
  if (window.Android.openUnifiedLogin) {
    window.Android.openUnifiedLogin();
  } else if (window.Android.openPortal) {
    window.Android.openPortal();
  }
}

/** 课表顶栏「刷新」按钮：后台静默同步课表（未登录或会话过期时引导至设置顶端大按钮） */
function triggerPortalImport() {
  if (typeof window.Android === 'undefined') {
    toast('实时课表刷新需在安装版 App 内使用');
    return;
  }
  if (window.Android.silentSyncPortal) {
    if (state.syncing) return;
    setSyncBtnBusy(true);
    toast('正在后台刷新课表…', 2200);
    try {
      window.Android.silentSyncPortal();
      return;
    } catch (e) {
      setSyncBtnBusy(false);
    }
  }
  routeToSettingsForRelogin('请点击最顶端的登录按钮同步学校数据');
}
