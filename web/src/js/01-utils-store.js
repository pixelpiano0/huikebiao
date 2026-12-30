/* ================= 01. 基础工具与状态存储 ================= */
const APP_VERSION = '__APP_VERSION__';
const $ = (s, r = document) => r.querySelector(s);
const $$ = (s, r = document) => Array.from(r.querySelectorAll(s));
const pad = n => String(n).padStart(2, '0');
const ymd = d => d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate());
const parseYmd = s => { const [y, m, d] = String(s || '').split('-').map(Number); return new Date(y, (m || 1) - 1, d || 1); };
const addDays = (d, n) => { const x = new Date(d); x.setDate(x.getDate() + n); return x; };
const mondayOf = d => { const x = new Date(d.getFullYear(), d.getMonth(), d.getDate()); x.setDate(x.getDate() - ((x.getDay() + 6) % 7)); return x; };
const sameDay = (a, b) => ymd(a) === ymd(b);
const WEEK_CN = ['一', '二', '三', '四', '五', '六', '日'];
const hm2min = s => { const a = String(s || '0:0').split(':').map(Number); return (a[0] || 0) * 60 + (a[1] || 0); };
const min2hm = m => pad(Math.floor(m / 60) % 24) + ':' + pad(m % 60);
const nowMin = () => { const d = new Date(); return d.getHours() * 60 + d.getMinutes(); };
const hue = str => { let h = 0; const s = String(str || ''); for (let i = 0; i < s.length; i++) h = (h * 31 + s.charCodeAt(i)) % 360; return 190 + (h % 150); };
const esc = s => String(s == null ? '' : s).replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));

const LS_KEY = 'csuft-timetable-v1';
const CSUFT_DEFAULT_PERIODS = [
  { n: 1, s: '08:00', e: '08:45' }, { n: 2, s: '08:55', e: '09:40' },
  { n: 3, s: '10:00', e: '10:45' }, { n: 4, s: '10:55', e: '11:40' },
  { n: 5, s: '14:00', e: '14:45' }, { n: 6, s: '14:55', e: '15:40' },
  { n: 7, s: '16:00', e: '16:45' }, { n: 8, s: '16:55', e: '17:40' },
  { n: 9, s: '19:00', e: '19:45' }, { n: 10, s: '19:55', e: '20:40' },
  { n: 11, s: '20:50', e: '21:35' }, { n: 12, s: '21:45', e: '22:30' }
];
const DEFAULT_PREFS = {
  reminderMins: 0,          // 0=关闭, 10/15/20/30=课前提前分钟数
  reminderCustom: true,     // 考试与自建任务是否也提醒
  agendaInGrid: true,       // 带具体时间的「日程」映射显示在周课表（常开）
  examInGrid: true,         // 教务「考试信息」自动映射显示在周课表（常开）
  autoSyncPeriods: true,    // 同步课表时自动更新每节课上下课时间（常开）
  widgetTheme: 'light',     // 'light' | 'dark' | 'follow'
  widgetAlpha: 100          // 100 | 85 | 70 | 55
};
const DEFAULT_DATA = {
  version: 2,
  updatedAt: '',
  periods: JSON.parse(JSON.stringify(CSUFT_DEFAULT_PERIODS)),
  courses: [],
  events: [],
  exams: [],
  examTerm: '',
  examTerms: [],
  examUpdatedAt: '',
  prefs: Object.assign({}, DEFAULT_PREFS)
};
const clone = o => JSON.parse(JSON.stringify(o));

function defaultAcademicTerm() {
  const d = new Date(), y = d.getFullYear(), m = d.getMonth() + 1;
  if (m >= 8) return `${y}-${y + 1}-1`;
  if (m === 1) return `${y - 1}-${y}-1`;
  return `${y - 1}-${y}-2`;
}

function recentAcademicTerms(anchorTerm) {
  const set = new Set();
  if (anchorTerm && /^\d{4}-\d{4}-[12]$/.test(anchorTerm)) set.add(anchorTerm);
  const def = defaultAcademicTerm();
  set.add(def);
  const baseY = parseInt((anchorTerm || def).slice(0, 4), 10) || new Date().getFullYear();
  for (let dy = 0; dy >= -3; dy--) {
    const y0 = baseY + dy;
    set.add(`${y0}-${y0 + 1}-2`);
    set.add(`${y0}-${y0 + 1}-1`);
  }
  return Array.from(set).sort().reverse();
}

function load() {
  try {
    const raw = localStorage.getItem(LS_KEY);
    if (!raw) return clone(DEFAULT_DATA);
    const d = JSON.parse(raw);
    if (!d || !Array.isArray(d.courses) || !Array.isArray(d.periods) || !d.periods.length) return clone(DEFAULT_DATA);
    d.events = Array.isArray(d.events) ? d.events : [];
    d.exams = Array.isArray(d.exams) ? d.exams : [];
    d.examTerm = d.examTerm || '';
    d.examTerms = Array.isArray(d.examTerms) ? d.examTerms : [];
    d.examUpdatedAt = d.examUpdatedAt || '';
    d.prefs = Object.assign({}, DEFAULT_PREFS, d.prefs || {}, { agendaInGrid: true, examInGrid: true, autoSyncPeriods: true });
    return d;
  } catch (e) { return clone(DEFAULT_DATA); }
}

let data = load();
const state = {
  tab: 'week',
  weekOffset: 0,
  theme: localStorage.getItem('tt-theme') || 'light',
  syncing: false,
  examSyncing: false,
  courseMgrOpen: false
};
const uid = () => 'x' + Date.now().toString(36) + Math.random().toString(36).slice(2, 6);

function save() {
  data.updatedAt = new Date().toISOString();
  data.prefs = Object.assign({}, DEFAULT_PREFS, data.prefs || {}, { agendaInGrid: true, examInGrid: true, autoSyncPeriods: true });
  try { localStorage.setItem(LS_KEY, JSON.stringify(data)); } catch (e) { toast('保存失败：存储空间不足'); }
  syncWidget();
}

/** 同步课表、小组件样式与本地提醒闹钟给原生层 */
function syncWidget() {
  try {
    if (window.Android && window.Android.saveWidgetData) {
      window.Android.saveWidgetData(JSON.stringify(data));
    }
  } catch (e) {}
}

function toast(msg, dur = 1900) {
  const t = $('#toast');
  if (!t) return;
  t.textContent = msg;
  t.classList.add('show');
  clearTimeout(toast._t);
  toast._t = setTimeout(() => t.classList.remove('show'), dur);
}

async function copyText(text) {
  try { if (window.Android && window.Android.copyText) { window.Android.copyText(text); return true; } } catch (e) {}
  try { await navigator.clipboard.writeText(text); return true; } catch (e) { return false; }
}

function saveOrDownloadFile(filename, mimeType, content) {
  if (window.Android && window.Android.saveOrShareFile) {
    try {
      window.Android.saveOrShareFile(filename, mimeType, content);
      return;
    } catch (e) {}
  }
  const blob = new Blob([content], { type: mimeType });
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(a.href), 3000);
  toast('已触发下载：' + filename);
}

/* ================= 节次、日期与完成状态 ================= */
const TASK_HUES = [215, 275, 325, 25, 150, 190];

function courseHue(c) {
  return (c.hue !== undefined && c.hue !== null) ? c.hue : hue(c.name);
}

function periodRange(start, span) {
  const p = data.periods;
  const a = p[Math.max(0, Math.min(p.length - 1, (start || 1) - 1))];
  const b = p[Math.max(0, Math.min(p.length - 1, (start || 1) + Math.max(1, span || 1) - 2))];
  return { s: a.s, e: b.e, text: a.s + ' – ' + b.e };
}

/** 根据考试起止钟点（如 09:00~11:00、14:30~16:30）精确换算覆盖的课表起始节次与跨度 */
function examTimeToPeriods(startHm, endHm) {
  const p = data.periods || CSUFT_DEFAULT_PERIODS;
  if (!startHm || !/^\d{1,2}:\d{2}$/.test(startHm)) return { start: 1, span: 2 };
  const sMin = hm2min(startHm);
  const eMin = (endHm && /^\d{1,2}:\d{2}$/.test(endHm) && hm2min(endHm) > sMin)
    ? hm2min(endHm) : (sMin + 120);

  let start = p[p.length - 1].n;
  for (let i = 0; i < p.length; i++) {
    if (hm2min(p[i].e) > sMin) { start = p[i].n; break; }
  }
  let endP = start;
  for (let i = 0; i < p.length; i++) {
    if (hm2min(p[i].s) < eMin) endP = Math.max(endP, p[i].n);
  }
  const span = Math.min(p.length - start + 1, Math.max(1, endP - start + 1));
  return { start, span };
}

/**
 * 将教务考试列表（data.exams）以「自建任务（custom: true）」形式同步到主课表 data.courses：
 * - 按具体考试日期写入单周自建任务（dates: [ex.date]），同时在主课表、底部上滑「我的任务」、今天、桌面小组件中生效；
 * - 门户刷新课表时（保留 c.custom）不会被覆盖，且支持像普通自建任务一样标记完成、改色、编辑备注或删除；
 * - 再次同步教务时按 examTaskId 原位更新考场与排座号，不产生重复任务。
 */
function syncExamsToCourseTasks(opts = {}) {
  const forceRestore = !!opts.forceRestore;
  const exams = Array.isArray(data.exams) ? data.exams : [];
  const deletedSet = new Set(Array.isArray(data.deletedExamTasks) ? data.deletedExamTasks : []);
  if (forceRestore) {
    deletedSet.clear();
    data.deletedExamTasks = [];
  }

  const validIds = new Set();
  let added = 0, updated = 0;

  exams.forEach(ex => {
    if (!ex || !ex.id || !ex.date || !/^\d{4}-\d{2}-\d{2}$/.test(ex.date)) return;
    validIds.add(ex.id);
    if (deletedSet.has(ex.id)) return;

    const dObj = parseYmd(ex.date);
    const day = dObj.getDay() === 0 ? 7 : dObj.getDay();
    const { start, span } = examTimeToPeriods(ex.start, ex.end);
    const campTxt = ex.examCampus
      ? (/园$|区$/.test(ex.examCampus) ? ex.examCampus : (ex.examCampus + '校区')) : '';
    const timeTxt = ex.start ? (ex.start + (ex.end ? '–' + ex.end : '')) : '';
    const roomStr = [timeTxt, campTxt, ex.room || '考场待定', ex.seatNo ? ('座' + ex.seatNo) : '']
      .filter(Boolean).join(' ');

    const existing = (data.courses || []).find(c => c.examTaskId === ex.id);
    if (existing) {
      existing.day = day;
      existing.start = start;
      existing.span = span;
      existing.dates = [ex.date];
      existing.exactStart = ex.start || '';
      existing.exactEnd = ex.end || '';
      existing.examCampus = ex.examCampus || '';
      existing.examRoom = ex.room || '';
      existing.examSeat = ex.seatNo || '';
      existing.examSession = ex.sessionCode || '';
      existing.examTerm = ex.term || data.examTerm || '';
      if (ex.teacher) existing.teacher = ex.teacher;
      if (!existing.userEdited) {
        existing.name = ex.name;
        existing.room = roomStr;
      }
      updated++;
    } else {
      data.courses.push({
        id: 'extk_' + ex.id,
        examTaskId: ex.id,
        examTerm: ex.term || data.examTerm || '',
        name: ex.name,
        room: roomStr,
        teacher: ex.teacher || '',
        day,
        start,
        span,
        custom: true,
        hue: 350,
        dates: [ex.date],
        doneDates: [],
        exactStart: ex.start || '',
        exactEnd: ex.end || '',
        examCampus: ex.examCampus || '',
        examRoom: ex.room || '',
        examSeat: ex.seatNo || '',
        examSession: ex.sessionCode || ''
      });
      added++;
    }
  });

  // 清理当前学期在教务端已被撤销的旧考试任务（跨学期历史任务保留）
  const curTerm = data.examTerm || '';
  const beforeClean = data.courses.length;
  data.courses = data.courses.filter(c => {
    if (!c.examTaskId) return true;
    if (curTerm && c.examTerm && c.examTerm !== curTerm) return true;
    return validIds.has(c.examTaskId);
  });
  const removed = beforeClean - data.courses.length;
  data.examTasksBootstrapped = true;
  return { added, updated, removed };
}

function minutesToPeriodStart(min) {
  const p = data.periods || CSUFT_DEFAULT_PERIODS;
  for (let i = 0; i < p.length; i++) {
    if (hm2min(p[i].e) > min) return p[i].n;
  }
  return p[p.length - 1].n;
}

function minutesToPeriodEnd(min) {
  const p = data.periods || CSUFT_DEFAULT_PERIODS;
  let best = p[0].n;
  for (let i = 0; i < p.length; i++) {
    if (hm2min(p[i].s) < min) best = p[i].n;
  }
  return best;
}

function courseInWeek(c, a, b) {
  if (!c.dates || !c.dates.length) return true;
  return c.dates.some(d => d >= a && d <= b);
}

function courseOnDate(c, d) {
  if (!c.dates || !c.dates.length) return true;
  return c.dates.indexOf(ymd(d)) >= 0;
}

function coursesOfDay(day) {
  return data.courses.filter(c => c.day === day).sort((a, b) => a.start - b.start);
}

function eventOnDate(e, d) {
  if (!e || !e.date) return false;
  const base = parseYmd(e.date);
  if (e.repeat === 'weekly') {
    const d0 = new Date(d.getFullYear(), d.getMonth(), d.getDate());
    return base.getDay() === d0.getDay() && d0 >= base;
  }
  return sameDay(base, d);
}

/** 某门课/自建任务在指定日期是否已打勾完成 */
function isCourseDoneOn(c, dateStr) {
  if (!c) return false;
  const arr = c.doneDates || [];
  if (dateStr && arr.indexOf(dateStr) >= 0) return true;
  return !!c.done;
}

function toggleCourseDone(id, dateStr) {
  const c = data.courses.find(x => x.id === id);
  if (!c) return false;
  const ds = dateStr || ymd(new Date());
  if (!Array.isArray(c.doneDates)) c.doneDates = [];
  const idx = c.doneDates.indexOf(ds);
  let nowDone;
  if (idx >= 0) {
    c.doneDates.splice(idx, 1);
    c.done = false;
    nowDone = false;
  } else {
    c.doneDates.push(ds);
    nowDone = true;
  }
  save();
  return nowDone;
}

function isEventDoneOn(ev, dateStr) {
  if (!ev) return false;
  const arr = ev.doneDates || [];
  if (dateStr && arr.indexOf(dateStr) >= 0) return true;
  return !!ev.done;
}

function toggleEventDone(id, dateStr) {
  const ev = data.events.find(x => x.id === id);
  if (!ev) return false;
  const ds = dateStr || ev.date || ymd(new Date());
  if (!Array.isArray(ev.doneDates)) ev.doneDates = [];
  const idx = ev.doneDates.indexOf(ds);
  let nowDone;
  if (idx >= 0) {
    ev.doneDates.splice(idx, 1);
    ev.done = false;
    nowDone = false;
  } else {
    ev.doneDates.push(ds);
    nowDone = true;
  }
  save();
  return nowDone;
}

/** 将某一周内带具体钟点的「日程」转换为周课表可渲染的虚拟块（教务考试已直接作为自建任务写入 data.courses，无需重复虚拟渲染） */
function agendaEventsForWeek(mon) {
  const hasOrphanExams = (data.exams || []).some(ex => ex && ex.date && !(data.courses || []).some(c => c.examTaskId === ex.id)
      && !(Array.isArray(data.deletedExamTasks) && data.deletedExamTasks.indexOf(ex.id) >= 0));
  if (hasOrphanExams) {
    syncExamsToCourseTasks({ forceRestore: false });
  }
  const out = [];
  for (let i = 0; i < 7; i++) {
    const d = addDays(mon, i);
    const ds = ymd(d);
    const day = i + 1;
    (data.events || []).forEach(ev => {
      if (!ev.start || !/^\d{1,2}:\d{2}$/.test(ev.start)) return;
      if (!eventOnDate(ev, d)) return;
      const sMin = hm2min(ev.start);
      const hasValidEnd = !!(ev.end && /^\d{1,2}:\d{2}$/.test(ev.end) && hm2min(ev.end) > sMin);
      const eMin = hasValidEnd ? hm2min(ev.end) : (sMin + 45);
      const exactEnd = hasValidEnd ? ev.end : min2hm(eMin);
      const start = Math.min(Math.max(1, minutesToPeriodStart(sMin)), data.periods.length);
      const endP = Math.max(start, minutesToPeriodEnd(eMin));
      const span = Math.min(data.periods.length - start + 1, Math.max(1, endP - start + 1));
      const timeRangeTxt = ev.start + (hasValidEnd ? '–' + ev.end : '');
      const roomTxt = [timeRangeTxt, ev.note || ''].filter(Boolean).join(' · ');
      out.push({
        id: 'ag:' + ev.id + ':' + ds,
        eventId: ev.id,
        eventDate: ds,
        fromAgenda: true,
        custom: true,
        name: ev.title,
        room: roomTxt,
        note: ev.note || '',
        day,
        start,
        span,
        exactStart: ev.start,
        exactEnd,
        hideEndLabel: !hasValidEnd,
        hue: 35,
        dates: [ds],
        doneDates: Array.isArray(ev.doneDates) ? ev.doneDates.slice() : []
      });
    });
  }
  return out;
}

/* ================= 导出标准 .ics 日历文件 ================= */
function icsEscape(s) {
  return String(s || '').replace(/\\/g, '\\\\').replace(/\n/g, '\\n').replace(/,/g, '\\,').replace(/;/g, '\\;');
}

function toIcsLocalDT(dateStr, hmStr) {
  const d = String(dateStr || '').replace(/-/g, '');
  const parts = String(hmStr || '08:00').split(':');
  return d + 'T' + pad(parts[0] || 0) + pad(parts[1] || 0) + '00';
}

function buildIcsCalendar() {
  const lines = [
    'BEGIN:VCALENDAR',
    'VERSION:2.0',
    'PRODID:-//HuiKeBiao//CSUFT Timetable//CN',
    'CALSCALE:GREGORIAN',
    'X-WR-CALNAME:绘课表',
    'X-WR-TIMEZONE:Asia/Shanghai'
  ];
  const stamp = new Date().toISOString().replace(/[-:]/g, '').replace(/\.\d+/, '');
  const remind = (data.prefs && +data.prefs.reminderMins > 0) ? +data.prefs.reminderMins : 0;
  let count = 0;

  const monNow = mondayOf(new Date());
  const exportedExamIds = new Set();
  (data.courses || []).forEach(c => {
    if (c.examTaskId) exportedExamIds.add(c.examTaskId);
    const r = periodRange(c.start, c.span);
    const sHm = (c.exactStart && /^\d{1,2}:\d{2}$/.test(c.exactStart)) ? c.exactStart : r.s;
    const eHm = (c.exactEnd && /^\d{1,2}:\d{2}$/.test(c.exactEnd)) ? c.exactEnd : r.e;
    let targetDates = (c.dates && c.dates.length) ? c.dates.slice() : [];
    // 对没有具体日期的每周固定任务/手动课程，生成近 16 周实例
    if (!targetDates.length) {
      for (let w = 0; w < 16; w++) {
        const mon = addDays(monNow, w * 7);
        targetDates.push(ymd(addDays(mon, (c.day || 1) - 1)));
      }
    }
    targetDates.forEach(ds => {
      count++;
      lines.push('BEGIN:VEVENT');
      lines.push('UID:' + c.id + '-' + ds + '@huikebiao.local');
      lines.push('DTSTAMP:' + stamp);
      lines.push('DTSTART;TZID=Asia/Shanghai:' + toIcsLocalDT(ds, sHm));
      lines.push('DTEND;TZID=Asia/Shanghai:' + toIcsLocalDT(ds, eHm));
      const prefix = c.examTaskId ? '[考试] ' : (c.custom ? '[任务] ' : '');
      lines.push('SUMMARY:' + icsEscape(prefix + c.name));
      if (c.room) lines.push('LOCATION:' + icsEscape(c.room));
      const desc = [c.exactStart ? ('考试时间：' + sHm + '–' + eHm) : ('第 ' + c.start + '–' + (c.start + c.span - 1) + ' 节')];
      if (c.teacher) desc.push('教师：' + c.teacher);
      lines.push('DESCRIPTION:' + icsEscape(desc.join(' · ')));
      const leadM = c.examTaskId ? Math.max(remind, 30) : remind;
      if (leadM > 0) {
        lines.push('BEGIN:VALARM');
        lines.push('ACTION:DISPLAY');
        lines.push('DESCRIPTION:' + icsEscape((c.examTaskId ? '考试即将开始：' : '即将开始：') + c.name));
        lines.push('TRIGGER:-PT' + leadM + 'M');
        lines.push('END:VALARM');
      }
      lines.push('END:VEVENT');
    });
  });

  (data.events || []).forEach(ev => {
    if (!ev.date) return;
    count++;
    lines.push('BEGIN:VEVENT');
    lines.push('UID:ev-' + ev.id + '@huikebiao.local');
    lines.push('DTSTAMP:' + stamp);
    if (ev.start && /^\d{1,2}:\d{2}$/.test(ev.start)) {
      const endHm = (ev.end && /^\d{1,2}:\d{2}$/.test(ev.end)) ? ev.end : min2hm(hm2min(ev.start) + 60);
      lines.push('DTSTART;TZID=Asia/Shanghai:' + toIcsLocalDT(ev.date, ev.start));
      lines.push('DTEND;TZID=Asia/Shanghai:' + toIcsLocalDT(ev.date, endHm));
    } else {
      const d0 = ev.date.replace(/-/g, '');
      const d1 = ymd(addDays(parseYmd(ev.date), 1)).replace(/-/g, '');
      lines.push('DTSTART;VALUE=DATE:' + d0);
      lines.push('DTEND;VALUE=DATE:' + d1);
    }
    if (ev.repeat === 'weekly') lines.push('RRULE:FREQ=WEEKLY;COUNT=16');
    lines.push('SUMMARY:' + icsEscape('[日程] ' + ev.title));
    if (ev.note) lines.push('DESCRIPTION:' + icsEscape(ev.note));
    lines.push('END:VEVENT');
  });

  (data.exams || []).forEach(ex => {
    if (!ex || !ex.date || exportedExamIds.has(ex.id)) return;
    count++;
    lines.push('BEGIN:VEVENT');
    lines.push('UID:exam-' + ex.id + '@huikebiao.local');
    lines.push('DTSTAMP:' + stamp);
    if (ex.start && /^\d{1,2}:\d{2}$/.test(ex.start)) {
      const endHm = (ex.end && /^\d{1,2}:\d{2}$/.test(ex.end)) ? ex.end : min2hm(hm2min(ex.start) + 120);
      lines.push('DTSTART;TZID=Asia/Shanghai:' + toIcsLocalDT(ex.date, ex.start));
      lines.push('DTEND;TZID=Asia/Shanghai:' + toIcsLocalDT(ex.date, endHm));
    } else {
      const d0 = ex.date.replace(/-/g, '');
      const d1 = ymd(addDays(parseYmd(ex.date), 1)).replace(/-/g, '');
      lines.push('DTSTART;VALUE=DATE:' + d0);
      lines.push('DTEND;VALUE=DATE:' + d1);
    }
    lines.push('SUMMARY:' + icsEscape('[考试] ' + ex.name));
    const campTxt = ex.examCampus ? (/园$|区$/.test(ex.examCampus) ? ex.examCampus : (ex.examCampus + '校区')) : '';
    const loc = [campTxt, ex.room || ''].filter(Boolean).join(' ');
    if (loc) lines.push('LOCATION:' + icsEscape(loc));
    const desc = [];
    if (ex.seatNo) desc.push('座位号：' + ex.seatNo);
    if (ex.sessionCode) desc.push('场次：' + ex.sessionCode);
    if (ex.teacher) desc.push('教师：' + ex.teacher);
    if (ex.courseCode) desc.push('课号：' + ex.courseCode);
    if (ex.remark) desc.push('备注：' + ex.remark);
    if (desc.length) lines.push('DESCRIPTION:' + icsEscape(desc.join(' · ')));
    lines.push('BEGIN:VALARM');
    lines.push('ACTION:DISPLAY');
    lines.push('DESCRIPTION:' + icsEscape('考试即将开始：' + ex.name + (loc ? ' @ ' + loc : '')));
    lines.push('TRIGGER:-PT30M');
    lines.push('END:VALARM');
    lines.push('END:VEVENT');
  });

  lines.push('END:VCALENDAR');
  return { content: lines.join('\r\n'), count };
}

/* ================= 诊断日志 ================= */
function jsDiag(msg) {
  try {
    const arr = JSON.parse(localStorage.getItem('diag-js') || '[]');
    const t = new Date();
    arr.push(pad(t.getHours()) + ':' + pad(t.getMinutes()) + ':' + pad(t.getSeconds()) + ' ' + msg);
    while (arr.length > 50) arr.shift();
    localStorage.setItem('diag-js', JSON.stringify(arr));
  } catch (e) {}
  try { if (window.Android && window.Android.log) window.Android.log(msg); } catch (e) {}
}

