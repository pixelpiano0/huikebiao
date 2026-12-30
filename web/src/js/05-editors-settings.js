/* ================= 05. 弹窗详情、专属编辑器与设置中心 ================= */
function openSheet(html) {
  $('#sheetBody').innerHTML = html;
  $('#sheet').classList.add('show');
  $('#backdrop').classList.add('show');
}

function closeSheet() {
  $('#sheet').classList.remove('show');
  $('#backdrop').classList.remove('show');
}

/* ---------- 重叠组合详情（同时支持课程、自建任务与联动日程） ---------- */
function openGroupDetail(groupRefs) {
  const resolved = (groupRefs || []).map(ref => {
    if (typeof ref === 'string') {
      const c = data.courses.find(x => x.id === ref);
      return c ? { kind: 'course', item: c, date: ymd(new Date()) } : null;
    }
    if (ref.kind === 'exam') {
      const ex = (data.exams || []).find(x => x.id === ref.id);
      return ex ? { kind: 'exam', item: ex, date: ref.date } : null;
    }
    if (ref.kind === 'agenda') {
      const ev = data.events.find(x => x.id === ref.id);
      return ev ? { kind: 'agenda', item: ev, date: ref.date } : null;
    }
    const c = data.courses.find(x => x.id === ref.id);
    return c ? { kind: 'course', item: c, date: ref.date } : null;
  }).filter(Boolean);

  if (!resolved.length) return;
  if (resolved.length === 1) {
    const one = resolved[0];
    if (one.kind === 'exam') return openExamDetail(one.item.id);
    return one.kind === 'agenda'
      ? openEventDetail(one.item.id, one.date)
      : openCourseDetail(one.item.id, one.date);
  }

  const n = resolved.length;
  const cards = resolved.map(entry => {
    if (entry.kind === 'exam') {
      const ex = entry.item;
      const badge = typeof examCampusBadgeHtml === 'function' ? examCampusBadgeHtml(ex.examCampus) : '';
      return `<div class="gcard" style="border-left:3.5px solid var(--danger)">
        <div class="gname">${esc(ex.name)}</div>
        <div class="gmeta">${esc(ex.date.slice(5).replace('-', '/'))} ${esc(ex.start || '')}${ex.end ? '–' + esc(ex.end) : ''}</div>
        <div class="gmeta" style="display:flex;align-items:center;gap:5px;flex-wrap:wrap">${badge}<span>${esc(ex.room || '考场待定')}${ex.seatNo ? ' · 座' + esc(ex.seatNo) : ''}</span></div>
        <span class="gtag" style="border-color:var(--danger);color:var(--danger)">考试</span>
        <div class="gacts">
          <button class="btn primary" data-exam-detail="${esc(ex.id)}">查看考场详情</button>
        </div>
      </div>`;
    }
    if (entry.kind === 'agenda') {
      const ev = entry.item;
      const done = isEventDoneOn(ev, entry.date);
      return `<div class="gcard${done ? ' is-done' : ''}" style="border-left:3px dotted hsl(35 72% 50%)">
        <div class="gname">${esc(ev.title)}</div>
        <div class="gmeta">${esc(entry.date.slice(5).replace('-', '/'))} ${esc(ev.start || '全天')}${ev.end ? '–' + esc(ev.end) : ''}</div>
        ${ev.note ? `<div class="gmeta">${esc(ev.note)}</div>` : ''}
        <span class="gtag">${done ? '✓ 已完成' : '日程'}</span>
        <div class="gacts">
          <button class="btn ${done ? '' : 'ok'}" data-gev-done="${ev.id}" data-gdate="${entry.date}">${done ? '撤销' : '✓ 完成'}</button>
          <button class="btn" data-gev-edit="${ev.id}">编辑</button>
          <button class="btn danger" data-gev-del="${ev.id}">删除</button>
        </div>
      </div>`;
    }
    const c = entry.item;
    const r = periodRange(c.start, c.span);
    const done = c.custom && isCourseDoneOn(c, entry.date);
    const isEx = !!c.examTaskId;
    const timeStr = (c.exactStart && c.exactEnd) ? `${c.exactStart}–${c.exactEnd}` : `${r.s}–${r.e}`;
    let tagBadge = '';
    if (done) tagBadge = '<span class="gtag" style="border-style:solid;border-color:var(--ok);color:var(--ok)">✓ 已完成</span>';
    else if (isEx) tagBadge = '<span class="gtag" style="border-style:solid;border-color:var(--danger);color:var(--danger)">考试</span>';
    else if (c.custom) tagBadge = '<span class="gtag">任务</span>';
    return `<div class="gcard${done ? ' is-done' : ''}" style="border-left:3px ${isEx || !c.custom ? 'solid' : 'dashed'} hsl(${courseHue(c)} ${isEx ? '78%' : '62%'} 52%)">
      <div class="gname">${esc(c.name)}</div>
      <div class="gmeta">周${WEEK_CN[c.day - 1]} ${esc(timeStr)}（第 ${c.start}–${c.start + c.span - 1} 节）</div>
      <div class="gmeta">${esc(c.examRoom || c.room || '地点未填')}${c.teacher ? ' · ' + esc(c.teacher) : ''}</div>
      ${tagBadge}
      <div class="gacts">
        ${c.custom ? `<button class="btn ${done ? '' : 'ok'}" data-gdone="${c.id}" data-gdate="${entry.date}">${done ? '撤销' : '✓ 完成'}</button>` : ''}
        <button class="btn" data-gedit="${c.id}">编辑</button>
        <button class="btn danger" data-gdel="${c.id}">删除</button>
      </div>
    </div>`;
  }).join('');

  openSheet(`<h3>这一时段有 ${n} 个安排</h3>
    <div class="gscroll" id="gscroll">${cards}</div>
    <div class="gbar"><i id="gfill" style="width:${(100 / n).toFixed(2)}%"></i></div>
    <div class="muted" style="margin-top:8px;font-size:11.5px">左右滑动查看其余 ${n - 1} 个安排</div>`);
  const sc = $('#gscroll'), fill = $('#gfill');
  const upd = function () {
    const max = sc.scrollWidth - sc.clientWidth;
    const p = max > 0 ? sc.scrollLeft / max : 1;
    fill.style.transform = 'translateX(' + (p * (n - 1) * 100).toFixed(2) + '%)';
  };
  sc.addEventListener('scroll', upd, { passive: true });
  upd();
}

/* ---------- 课程 / 自建任务详情 ---------- */
function openCourseDetail(id, dateStr) {
  const c = data.courses.find(x => x.id === id);
  if (!c) return;
  const r = periodRange(c.start, c.span);
  const h = courseHue(c);
  const ds = dateStr || ymd(addDays(weekStartFor(state.weekOffset), (c.day || 1) - 1));
  const done = c.custom && isCourseDoneOn(c, ds);
  const typeLabel = c.examTaskId
    ? `教务考试自建任务（${ds}）`
    : (c.custom ? (c.dates && c.dates.length ? '自建任务（单周）' : '自建任务（每周）')
      : (c.manual ? '手动添加课程' : '门户导入课程'));
  const timeText = (c.exactStart && c.exactEnd)
    ? `周${WEEK_CN[c.day - 1]} ${c.exactStart} – ${c.exactEnd}`
    : `周${WEEK_CN[c.day - 1]} ${r.text}`;

  openSheet(`
    <h3 style="display:flex;align-items:center;gap:8px">
      <span class="dot" style="--h:${h};width:10px;height:10px;border-radius:5px"></span>
      <span style="${done ? 'text-decoration:line-through;opacity:.65' : ''}">${esc(c.name)}</span>
    </h3>
    <div class="kg">
      <div class="kv"><div class="k">时间</div><div class="v">${esc(timeText)}</div></div>
      <div class="kv"><div class="k">占用节次</div><div class="v">第 ${c.start}–${c.start + c.span - 1} 节</div></div>
      <div class="kv" style="grid-column:1/-1"><div class="k">${c.examTaskId ? '考场与时间备注' : '地点'}</div><div class="v">${esc(c.room || '未填写')}</div></div>
      ${c.examSession ? `<div class="kv"><div class="k">考试场次</div><div class="v">${esc(c.examSession)}</div></div>` : ''}
      ${c.examSeat ? `<div class="kv"><div class="k">座位号</div><div class="v">${esc(c.examSeat)}</div></div>` : ''}
      ${c.teacher ? `<div class="kv" style="grid-column:1/-1"><div class="k">任课教师</div><div class="v">${esc(c.teacher)}</div></div>` : ''}
      <div class="kv" style="grid-column:1/-1"><div class="k">来源 / 状态</div><div class="v">${esc(typeLabel)}${c.dates && c.dates.length > 1 ? ` · 共 ${c.dates.length} 次课` : ''}${done ? ' · ✓ 本次已完成' : ''}</div></div>
    </div>
    <div class="sheet-actions">
      ${c.custom ? `<button class="btn ${done ? '' : 'ok'}" id="sd-done">${done ? '撤销完成' : '✓ 标记完成'}</button>` : ''}
      <button class="btn" id="sd-edit">编辑</button>
      <button class="btn danger" id="sd-del">删除</button>
    </div>
  `);

  const doneBtn = $('#sd-done');
  if (doneBtn) {
    doneBtn.onclick = () => {
      const nowDone = toggleCourseDone(c.id, ds);
      closeSheet();
      refresh();
      toast(nowDone ? '✓ 已标记完成' : '已恢复未完成');
    };
  }
  // 修复：自建任务进入专属 openTaskEditor，保留配色与多节次/重复类型
  $('#sd-edit').onclick = () => c.custom ? openTaskEditor(c.id) : openCourseEditor(c.id);
  $('#sd-del').onclick = () => {
    if (!confirm(`删除「${c.name}」？`)) return;
    if (c.examTaskId) {
      if (!Array.isArray(data.deletedExamTasks)) data.deletedExamTasks = [];
      if (data.deletedExamTasks.indexOf(c.examTaskId) < 0) data.deletedExamTasks.push(c.examTaskId);
    }
    data.courses = data.courses.filter(x => x.id !== c.id);
    save(); closeSheet(); refresh(); toast('已删除');
  };
}

/* ---------- 联动日程详情（周课表点击日程块弹出） ---------- */
function openEventDetail(id, dateStr) {
  const ev = data.events.find(x => x.id === id);
  if (!ev) return;
  const ds = dateStr || ev.date || ymd(new Date());
  const done = isEventDoneOn(ev, ds);
  openSheet(`
    <h3 style="${done ? 'text-decoration:line-through;opacity:.65' : ''}">${esc(ev.title)}</h3>
    <div class="kg">
      <div class="kv"><div class="k">日期</div><div class="v">${esc(ds)}${ev.repeat === 'weekly' ? '（每周）' : ''}</div></div>
      <div class="kv"><div class="k">时间</div><div class="v">${esc(ev.start || '全天')}${ev.end ? ' – ' + esc(ev.end) : ''}</div></div>
      ${ev.note ? `<div class="kv" style="grid-column:1/-1"><div class="k">备注</div><div class="v">${esc(ev.note)}</div></div>` : ''}
    </div>
    <div class="sheet-actions">
      <button class="btn ${done ? '' : 'ok'}" id="ed-done">${done ? '撤销完成' : '✓ 标记完成'}</button>
      <button class="btn" id="ed-edit">编辑</button>
      <button class="btn danger" id="ed-del">删除</button>
    </div>
  `);
  $('#ed-done').onclick = () => {
    const nowDone = toggleEventDone(ev.id, ds);
    closeSheet(); refresh();
    toast(nowDone ? '✓ 日程已完成' : '已恢复未完成');
  };
  $('#ed-edit').onclick = () => openEventEditor(ev.id);
  $('#ed-del').onclick = () => {
    if (!confirm('删除这条日程？')) return;
    data.events = data.events.filter(x => x.id !== ev.id);
    save(); closeSheet(); refresh(); toast('已删除');
  };
}

/* ---------- 教务考试详情抽屉 ---------- */
function openExamDetail(examId) {
  const ex = (data.exams || []).find(x => x.id === examId);
  if (!ex) return;
  const st = examStatusInfo(ex);
  let dateLabel = ex.date || '待定';
  if (ex.date) {
    const dObj = parseYmd(ex.date);
    dateLabel = `${ex.date}（周${WEEK_CN[(dObj.getDay() + 6) % 7]}）`;
  }
  const timeLabel = ex.start ? `${ex.start}${ex.end ? ' – ' + ex.end : ''}` : (ex.rawTime || ex.weekInfo || '待定');
  const campusBadge = typeof examCampusBadgeHtml === 'function' ? examCampusBadgeHtml(ex.examCampus) : '';

  openSheet(`
    <h3 style="display:flex;align-items:center;justify-content:space-between;gap:8px">
      <span>${esc(ex.name)}</span>
      <span class="exam-cd ${st.cls}">${esc(st.label)}</span>
    </h3>
    <div class="kg">
      <div class="kv"><div class="k">考试日期</div><div class="v">${esc(dateLabel)}</div></div>
      <div class="kv"><div class="k">考试时间</div><div class="v">${esc(timeLabel)}</div></div>
      <div class="kv"><div class="k">考试考场</div><div class="v" style="display:flex;align-items:center;gap:6px;flex-wrap:wrap">${campusBadge}<span>${esc(ex.room || '待公布')}</span></div></div>
      <div class="kv"><div class="k">座位号</div><div class="v">${esc(ex.seatNo || '待排座')}</div></div>
      ${ex.sessionCode ? `<div class="kv"><div class="k">考试场次</div><div class="v">${esc(ex.sessionCode)}</div></div>` : ''}
      ${ex.teacher ? `<div class="kv"><div class="k">${ex.kind === 'inclass' ? '监考/任课' : '授课教师'}</div><div class="v">${esc(ex.teacher)}</div></div>` : ''}
      ${ex.courseCode ? `<div class="kv"><div class="k">课程编号</div><div class="v">${esc(ex.courseCode)}</div></div>` : ''}
      ${ex.ticketNo ? `<div class="kv"><div class="k">准考证号</div><div class="v">${esc(ex.ticketNo)}</div></div>` : ''}
      ${ex.remark ? `<div class="kv" style="grid-column:1/-1"><div class="k">教务备注</div><div class="v">${esc(ex.remark)}</div></div>` : ''}
    </div>
    <div class="sheet-actions">
      ${ex.date ? '<button class="btn" id="exd-jump-week">在周课表中查看</button>' : ''}
      <button class="btn primary" id="exd-close">知道了</button>
    </div>
  `);
  $('#exd-close').onclick = closeSheet;
  const btnJump = $('#exd-jump-week');
  if (btnJump && ex.date) {
    btnJump.onclick = () => {
      if (Array.isArray(data.deletedExamTasks)) {
        data.deletedExamTasks = data.deletedExamTasks.filter(id => id !== ex.id);
      }
      syncExamsToCourseTasks({ forceRestore: false });
      save();
      const targetMon = mondayOf(parseYmd(ex.date));
      const curMon = mondayOf(new Date());
      state.weekOffset = Math.round((targetMon - curMon) / (7 * 86400000));
      closeSheet();
      switchTab('week');
    };
  }
}

/* ---------- 普通课程编辑器（支持手动添加保护标记） ---------- */
function openCourseEditor(id) {
  const existing = id ? data.courses.find(x => x.id === id) : null;
  const c = existing || { day: 1, start: 1, span: 2, name: '', room: '', teacher: '' };
  const dayOpts = WEEK_CN.map((w, i) => `<option value="${i + 1}" ${c.day === i + 1 ? 'selected' : ''}>周${w}</option>`).join('');
  const startOpts = data.periods.map(p => `<option value="${p.n}" ${c.start === p.n ? 'selected' : ''}>第 ${p.n} 节 ${p.s}</option>`).join('');
  const spanOpts = [1, 2, 3, 4, 5].map(n => `<option value="${n}" ${c.span === n ? 'selected' : ''}>连上 ${n} 节</option>`).join('');
  openSheet(`
    <h3>${existing ? '编辑课程' : '手动添加课程'}</h3>
    <div class="field"><label>课程名称</label><input id="ce-name" value="${esc(c.name)}" placeholder="如：线性代数"></div>
    <div class="field-row">
      <div class="field"><label>上课地点</label><input id="ce-room" value="${esc(c.room || '')}" placeholder="如：教学楼A101"></div>
      <div class="field"><label>任课教师（选填）</label><input id="ce-teacher" value="${esc(c.teacher || '')}" placeholder="可留空"></div>
    </div>
    <div class="field-row">
      <div class="field"><label>星期</label><select id="ce-day">${dayOpts}</select></div>
      <div class="field"><label>开始节次</label><select id="ce-start">${startOpts}</select></div>
      <div class="field"><label>节数</label><select id="ce-span">${spanOpts}</select></div>
    </div>
    <div class="sheet-actions">
      ${existing ? '<button class="btn danger" id="ce-del">删除</button>' : ''}
      <button class="btn" id="ce-cancel">取消</button>
      <button class="btn primary" id="ce-save">保存</button>
    </div>
  `);
  $('#ce-cancel').onclick = closeSheet;
  const delBtn = $('#ce-del');
  if (delBtn) {
    delBtn.onclick = () => {
      if (!confirm(`删除「${c.name}」？`)) return;
      data.courses = data.courses.filter(x => x.id !== c.id);
      save(); closeSheet(); refresh(); toast('已删除');
    };
  }
  $('#ce-save').onclick = () => {
    const name = $('#ce-name').value.trim();
    if (!name) { toast('请填写课程名称'); return; }
    const newDay = +$('#ce-day').value;
    const obj = {
      name,
      room: $('#ce-room').value.trim(),
      teacher: $('#ce-teacher').value.trim(),
      day: newDay,
      start: +$('#ce-start').value,
      span: +$('#ce-span').value
    };
    if (existing) {
      // 若修改了门户课程的星期几，同步平移其具体上课日期，避免日期与星期不一致
      if (existing.dates && existing.dates.length && existing.day !== newDay) {
        const delta = newDay - existing.day;
        obj.dates = existing.dates.map(ds => ymd(addDays(parseYmd(ds), delta)));
      }
      obj.manual = true;
      Object.assign(existing, obj);
    } else {
      data.courses.push(Object.assign({ id: uid(), manual: true, dates: [] }, obj));
    }
    save(); closeSheet(); refresh(); toast(existing ? '已保存' : '已添加');
  };
}

/* ---------- 课表页「新建」半屏双格引导弹窗（上 2/3 左右双选 + 下 1/3 时间选择方式对比说明） ---------- */
function openNewCreateChooser() {
  openSheet(`
    <div class="nc-chooser">
      <div class="nc-top">
        <button type="button" class="nc-card nc-course" id="nc-pick-course">
          <div class="nc-icon">
            <svg viewBox="0 0 24 24"><rect x="3.5" y="4" width="17" height="16" rx="3"/><path d="M3.5 9.5h17M9 4v16M9 14.8h11.5"/></svg>
          </div>
          <div class="nc-title">新建课程</div>
          <div class="nc-sub">按第 1–12 节点选</div>
        </button>
        <button type="button" class="nc-card nc-event" id="nc-pick-event">
          <div class="nc-icon">
            <svg viewBox="0 0 24 24"><circle cx="12" cy="12.5" r="8"/><path d="M12 8.2v4.5l3 1.8M8 3.2h8"/></svg>
          </div>
          <div class="nc-title">新建日程</div>
          <div class="nc-sub">按几点几分自由定时</div>
        </button>
      </div>
      <div class="nc-bottom">
        <div class="nc-exp-row"><b class="nc-tag-c">新建课程</b><span>按学校<b>第 1–12 节</b>点选占用节次，整格对齐上下课时间。</span></div>
        <div class="nc-exp-row"><b class="nc-tag-e">新建日程</b><span>按<b>具体几点几分</b>（或全天）自由设起止时间，按比例落在时间轴对应位置。</span></div>
      </div>
    </div>
  `);
  $('#nc-pick-course').onclick = () => openTaskEditor(null);
  $('#nc-pick-event').onclick = () => openEventEditor(null);
}

/* ---------- 新建课程（按节次跨节多选，同时支持新建与完整编辑） ---------- */
function openTaskEditor(editId) {
  const existing = editId ? data.courses.find(x => x.id === editId) : null;
  const today = new Date();
  const defaultDay = existing ? existing.day : (today.getDay() === 0 ? 7 : today.getDay());
  const isOnce = existing ? !!(existing.dates && existing.dates.length) : false;
  let pickedHue = (existing && existing.hue !== undefined) ? existing.hue : TASK_HUES[0];

  const picked = new Set();
  if (existing) {
    for (let p = existing.start; p < existing.start + existing.span; p++) picked.add(p);
  }

  const dayOpts = WEEK_CN.map((w, i) => `<option value="${i + 1}" ${i + 1 === defaultDay ? 'selected' : ''}>周${w}</option>`).join('');
  const periodChips = data.periods.map(p => `<button type="button" class="pchip${picked.has(p.n) ? ' on' : ''}" data-p="${p.n}">${p.n}</button>`).join('');

  openSheet(`<h3>${existing ? '编辑课程' : '新建课程'}</h3>
    <div class="field"><label>课程名称</label><input id="tk-name" value="${esc(existing ? existing.name : '')}" placeholder="如：线性代数 / 图书馆自习"></div>
    <div class="field"><label>地点（可留空）</label><input id="tk-room" value="${esc(existing ? (existing.room || '') : '')}" placeholder="如：图书馆3楼"></div>
    <div class="field"><label>星期</label><select id="tk-day">${dayOpts}</select></div>
    <div class="field"><label>节次（可跨节多选）</label>
      <div class="pgrid" id="tk-periods">${periodChips}</div>
      <div class="muted" id="tk-hint" style="margin-top:7px;font-size:11px">点选节次，可跨节多选</div>
    </div>
    <div class="field"><label>颜色</label>
      <div class="chips" id="tk-colors">${TASK_HUES.map(h =>
        `<button type="button" class="swatch${h === pickedHue ? ' on' : ''}" data-h="${h}" style="--h:${h}"></button>`).join('')}</div>
    </div>
    <div class="field"><label>重复方式</label>
      <select id="tk-repeat">
        <option value="weekly" ${!isOnce ? 'selected' : ''}>每周重复（门户刷新时也会保留）</option>
        <option value="once" ${isOnce ? 'selected' : ''}>只在当前浏览的这一周</option>
      </select>
    </div>
    <div class="sheet-actions">
      ${existing ? '<button class="btn danger" id="tk-del">删除</button>' : ''}
      <button class="btn" id="tk-cancel">取消</button>
      <button class="btn primary" id="tk-save">${existing ? '保存修改' : '添加到课表'}</button>
    </div>`);

  const refreshHint = () => {
    const arr = Array.from(picked).sort((a, b) => a - b);
    const hint = $('#tk-hint');
    if (!arr.length) { hint.textContent = '点选节次，可跨节多选'; return; }
    const r = periodRange(arr[0], arr[arr.length - 1] - arr[0] + 1);
    hint.textContent = `第 ${arr.join('、')} 节 · ${r.s} – ${r.e}`;
  };
  refreshHint();

  $$('#tk-periods .pchip').forEach(btn => {
    btn.onclick = () => {
      const n = +btn.dataset.p;
      if (picked.has(n)) { picked.delete(n); btn.classList.remove('on'); }
      else { picked.add(n); btn.classList.add('on'); }
      refreshHint();
    };
  });

  $$('#tk-colors .swatch').forEach(btn => {
    btn.onclick = () => {
      $$('#tk-colors .swatch').forEach(x => x.classList.remove('on'));
      btn.classList.add('on');
      pickedHue = +btn.dataset.h;
    };
  });

  const delBtn = $('#tk-del');
  if (delBtn) {
    delBtn.onclick = () => {
      if (!confirm(`删除「${existing.name}」？`)) return;
      if (existing.examTaskId) {
        if (!Array.isArray(data.deletedExamTasks)) data.deletedExamTasks = [];
        if (data.deletedExamTasks.indexOf(existing.examTaskId) < 0) data.deletedExamTasks.push(existing.examTaskId);
      }
      data.courses = data.courses.filter(x => x.id !== existing.id);
      save(); closeSheet(); refresh(); toast('已删除');
    };
  }

  $('#tk-cancel').onclick = closeSheet;
  $('#tk-save').onclick = () => {
    const name = $('#tk-name').value.trim();
    if (!name) { toast('请填写课程名称'); return; }
    const arr = Array.from(picked).sort((a, b) => a - b);
    if (!arr.length) { toast('请至少选一个节次'); return; }
    const day = +$('#tk-day').value;
    let dates = [];
    if ($('#tk-repeat').value === 'once') {
      const mon = weekStartFor(state.weekOffset);
      dates = [ymd(addDays(mon, day - 1))];
    }
    const runs = [];
    let a = arr[0], b = arr[0];
    for (let i = 1; i < arr.length; i++) {
      if (arr[i] === b + 1) { b = arr[i]; continue; }
      runs.push([a, b]); a = arr[i]; b = arr[i];
    }
    runs.push([a, b]);

    const roomVal = $('#tk-room').value.trim();
    if (existing) {
      const keepDates = ($('#tk-repeat').value === 'once' && existing.examTaskId && existing.dates && existing.dates.length)
        ? existing.dates.slice()
        : dates.slice();
      Object.assign(existing, {
        name, room: roomVal, day,
        start: runs[0][0], span: runs[0][1] - runs[0][0] + 1,
        custom: true, hue: pickedHue, dates: keepDates,
        userEdited: true
      });
      for (let rIdx = 1; rIdx < runs.length; rIdx++) {
        data.courses.push({
          id: uid(), name, room: roomVal, day,
          start: runs[rIdx][0], span: runs[rIdx][1] - runs[rIdx][0] + 1,
          custom: true, hue: pickedHue, dates: dates.slice(), doneDates: []
        });
      }
      save(); closeSheet(); refresh();
      toast('任务已更新');
      return;
    }

    runs.forEach(function (run) {
      data.courses.push({
        id: uid(), name, room: roomVal,
        day, start: run[0], span: run[1] - run[0] + 1,
        custom: true, hue: pickedHue, dates: dates.slice(), doneDates: []
      });
    });
    save(); closeSheet(); refresh();
    toast(runs.length > 1 ? `已添加 ${runs.length} 段任务` : '已添加到课表');
  };
}

/* ---------- 日程编辑器 ---------- */
function openEventEditor(id) {
  const hh = new Date().getHours();
  const existing = id ? data.events.find(x => x.id === id) : null;
  const e = existing || {
    title: '', date: ymd(new Date()),
    start: pad((hh + 1) % 24) + ':00', end: pad((hh + 2) % 24) + ':00',
    note: '', repeat: 'none'
  };
  openSheet(`
    <h3>${existing ? '编辑日程' : '新建日程'}</h3>
    <div class="field"><label>日程标题</label><input id="ev-title" value="${esc(e.title)}" placeholder="如：高数期中考试 / 社团例会"></div>
    <div class="field-row">
      <div class="field"><label>日期</label><input id="ev-date" type="date" value="${esc(e.date)}"></div>
      <div class="field"><label>重复</label>
        <select id="ev-repeat"><option value="none" ${e.repeat !== 'weekly' ? 'selected' : ''}>不重复</option>
        <option value="weekly" ${e.repeat === 'weekly' ? 'selected' : ''}>每周同一天</option></select>
      </div>
    </div>
    <div class="field-row">
      <div class="field"><label>开始时间（留空为全天）</label><input id="ev-start" type="time" value="${esc(e.start || '')}"></div>
      <div class="field"><label>结束时间</label><input id="ev-end" type="time" value="${esc(e.end || '')}"></div>
    </div>
    <div class="field"><label>地点 / 备注</label><input id="ev-note" value="${esc(e.note || '')}" placeholder="如：德润楼302"></div>
    <div class="sheet-actions">
      ${existing ? '<button class="btn danger" id="ev-del-in">删除</button>' : ''}
      <button class="btn" id="ev-cancel">取消</button>
      <button class="btn primary" id="ev-save">保存</button>
    </div>
  `);
  $('#ev-cancel').onclick = closeSheet;
  const delIn = $('#ev-del-in');
  if (delIn) {
    delIn.onclick = () => {
      if (!confirm('删除这条日程？')) return;
      data.events = data.events.filter(x => x.id !== existing.id);
      save(); closeSheet(); refresh(); toast('已删除');
    };
  }
  $('#ev-save').onclick = () => {
    const title = $('#ev-title').value.trim();
    if (!title) { toast('请填写日程标题'); return; }
    const obj = {
      title,
      date: $('#ev-date').value || ymd(new Date()),
      start: $('#ev-start').value,
      end: $('#ev-end').value,
      note: $('#ev-note').value.trim(),
      repeat: $('#ev-repeat').value
    };
    if (existing) Object.assign(existing, obj);
    else data.events.push(Object.assign({ id: uid(), doneDates: [] }, obj));
    save(); closeSheet(); refresh(); toast(existing ? '已保存' : '已添加日程');
  };
}

/* ---------- 节次作息时间查看与微调 ---------- */
function openPeriodsEditor() {
  const rows = data.periods.map((p, idx) => `
    <div class="field-row" style="align-items:center;margin-bottom:8px">
      <div style="width:54px;font-size:12.5px;font-weight:600;color:var(--sub)">第 ${p.n} 节</div>
      <div class="field" style="margin:0"><input type="time" class="pe-s" data-idx="${idx}" value="${esc(p.s)}" style="height:36px"></div>
      <span class="muted">–</span>
      <div class="field" style="margin:0"><input type="time" class="pe-e" data-idx="${idx}" value="${esc(p.e)}" style="height:36px"></div>
    </div>`).join('');
  openSheet(`<h3>每节课上下课时间</h3>
    <div class="muted" style="margin:-4px 0 10px">同步学校课表时会自动匹配学校作息，你也可以在这里手动微调</div>
    <div style="max-height:48vh;overflow-y:auto;padding-right:2px">${rows}</div>
    <div class="sheet-actions">
      <button class="btn" id="pe-reset">恢复默认</button>
      <button class="btn primary" id="pe-save">保存作息</button>
    </div>`);
  $('#pe-reset').onclick = () => {
    data.periods = clone(CSUFT_DEFAULT_PERIODS);
    save(); closeSheet(); refresh(); toast('已恢复中南林默认作息');
  };
  $('#pe-save').onclick = () => {
    const starts = $$('.pe-s'), ends = $$('.pe-e');
    const next = data.periods.map((p, i) => ({
      n: p.n,
      s: (starts[i] && starts[i].value) || p.s,
      e: (ends[i] && ends[i].value) || p.e
    }));
    data.periods = next;
    save(); closeSheet(); refresh(); toast('作息时间已更新');
  };
}

/* ---------- 示例数据加载（方便电脑或空课表直接体验全部新特性） ---------- */
function loadDemoExperienceData() {
  if (typeof closeStartupLoginModal === 'function') closeStartupLoginModal(true);
  const mon = mondayOf(new Date());
  const dTue = ymd(addDays(mon, 1));
  const dWed = ymd(addDays(mon, 2));
  const wDates = dow => {
    const arr = [];
    for (let w = -2; w <= 8; w++) arr.push(ymd(addDays(mon, w * 7 + dow - 1)));
    return arr;
  };
  data.periods = clone(CSUFT_DEFAULT_PERIODS);
  data.teachWeek = { week: 14, anchor: ymd(mon) };
  const map = {};
  for (let w = -13; w <= 6; w++) map[ymd(addDays(mon, w * 7))] = 14 + w;
  data.weekMap = map;
  data.courses = [
    { id: uid(), name: '机器学习导论', room: '博明楼 201', teacher: '示例教师', day: 1, start: 3, span: 2, source: 'portal', dates: wDates(1) },
    { id: uid(), name: '大学英语精读', room: '博文楼南 304', teacher: '示例教师', day: 2, start: 1, span: 2, source: 'portal', dates: wDates(2) },
    { id: uid(), name: '高等数学', room: '德润楼 605', teacher: '示例教师', day: 2, start: 5, span: 2, source: 'portal', dates: wDates(2) },
    { id: uid(), name: '程序设计实验', room: '至善楼 407', teacher: '示例教师', day: 4, start: 5, span: 4, source: 'portal', dates: wDates(4) },
    { id: uid(), name: '思想道德与法治', room: '德润楼 215', teacher: '示例教师', day: 5, start: 1, span: 2, source: 'portal', dates: wDates(5) },
    { id: uid(), name: '交高数作业', room: '学习通提交', day: 2, start: 5, span: 2, custom: true, hue: 325, dates: [], doneDates: [] },
    { id: uid(), name: '图书馆整理笔记', room: '图书馆三楼', day: 3, start: 7, span: 2, custom: true, hue: 150, dates: [dWed], doneDates: [dWed] }
  ];
  data.events = [
    { id: uid(), title: '学术讲座：AI前沿', date: dWed, start: '19:00', end: '20:30', note: '树人楼报告厅', repeat: 'none', doneDates: [] },
    { id: uid(), title: '英语四六级模考', date: ymd(addDays(mon, 11)), start: '09:00', end: '11:20', note: '带耳机与证件', repeat: 'none', doneDates: [] }
  ];
  const exDay1 = ymd(addDays(mon, 7));
  const exDay2 = ymd(addDays(mon, 9));
  data.examTerm = defaultAcademicTerm();
  data.examTerms = recentAcademicTerms(data.examTerm);
  data.examUpdatedAt = '示例数据';
  data.exams = [
    { id: 'demo-ex-1', kind: 'unified', term: data.examTerm, courseCode: 'DEMO101', name: '高等数学（期末示例）', rawTime: `${exDay1} 09:00~11:00`, date: exDay1, start: '09:00', end: '11:00', room: '树人楼南405', examCampus: '东园', homeCampus: '东园', teacher: '示例教师', seatNo: '28', ticketNo: '', sessionCode: '1201', examType: '统考安排', weekInfo: '', remark: '' },
    { id: 'demo-ex-2', kind: 'unified', term: data.examTerm, courseCode: 'DEMO102', name: '大学英语精读（期末示例）', rawTime: `${exDay2} 14:30~16:30`, date: exDay2, start: '14:30', end: '16:30', room: '诚意楼204', examCampus: '西园', homeCampus: '西园', teacher: '示例教师', seatNo: '', ticketNo: '', sessionCode: '1402', examType: '统考安排', weekInfo: '', remark: '' }
  ];
  syncExamsToCourseTasks({ forceRestore: true });
  save();
  switchTab('week');
  toast('✨ 已载入体验课表与日程（随时可在设置清空或覆盖导入）', 2600);
}

/* ---------- 备份导出 / 导入 / 诊断 ---------- */
function exportData() {
  const json = JSON.stringify(data, null, 2);
  openSheet(`<h3>导出 JSON 备份</h3>
    <div class="field"><textarea id="ex-text" readonly>${esc(json)}</textarea></div>
    <div class="sheet-actions">
      <button class="btn" id="ex-copy">复制 JSON</button>
      <button class="btn primary" id="ex-dl">保存备份文件</button>
    </div>`);
  $('#ex-copy').onclick = async () => {
    const ok = await copyText(json);
    toast(ok ? '已复制到剪贴板' : '请长按文本框手动复制');
  };
  $('#ex-dl').onclick = () => {
    saveOrDownloadFile('绘课表备份-' + ymd(new Date()) + '.json', 'application/json', json);
  };
}

function exportIcsDialog() {
  const { content, count } = buildIcsCalendar();
  if (!count) { toast('当前还没有课程或日程可导出'); return; }
  openSheet(`<h3>导出 .ics 系统日历</h3>
    <div class="card muted" style="font-size:12.5px;line-height:1.7">
      已生成 <b>${count}</b> 个标准日历事件（含上课教室、任课教师${data.prefs.reminderMins > 0 ? `及课前 ${data.prefs.reminderMins} 分钟提醒` : ''}）。<br>
      保存后用系统「日历」打开，即可同步到小米日历、iOS 日历或运动手环提醒。
    </div>
    <div class="sheet-actions">
      <button class="btn" id="ics-cancel">取消</button>
      <button class="btn primary" id="ics-save">保存 .ics 文件</button>
    </div>`);
  $('#ics-cancel').onclick = closeSheet;
  $('#ics-save').onclick = () => {
    closeSheet();
    saveOrDownloadFile('绘课表-' + ymd(new Date()) + '.ics', 'text/calendar', content);
  };
}

function importData() {
  openSheet(`<h3>导入 JSON 备份</h3>
    <div class="field"><label>粘贴之前导出的 JSON 内容</label><textarea id="im-text" placeholder='{"version":2,...}'></textarea></div>
    <div class="sheet-actions">
      <button class="btn" id="im-cancel">取消</button>
      <button class="btn primary" id="im-ok">导入恢复</button>
    </div>`);
  $('#im-cancel').onclick = closeSheet;
  $('#im-ok').onclick = () => {
    try {
      const d = JSON.parse($('#im-text').value);
      if (!Array.isArray(d.courses) || !Array.isArray(d.periods)) throw new Error('格式不对');
      d.events = Array.isArray(d.events) ? d.events : [];
      d.exams = Array.isArray(d.exams) ? d.exams : [];
      d.examTerm = d.examTerm || '';
      d.examTerms = Array.isArray(d.examTerms) ? d.examTerms : [];
      d.examUpdatedAt = d.examUpdatedAt || '';
      d.prefs = Object.assign({}, DEFAULT_PREFS, d.prefs || {});
      data = d; save(); closeSheet(); refresh(); toast('备份恢复成功');
    } catch (e) { toast('备份内容格式不正确，请确认粘贴的是之前导出的完整备份内容'); }
  };
}

function openDiagnostics() {
  let native = '';
  try { if (window.Android && window.Android.getDiag) native = window.Android.getDiag(); } catch (e) { native = '(读取原生日志失败: ' + e + ')'; }
  const text = [
    '版本: 绘课表 v' + APP_VERSION,
    '时间: ' + new Date().toString(),
    '平台: ' + (typeof window.Android !== 'undefined' ? 'Android App' : 'Web 浏览器'),
    'UA: ' + navigator.userAgent,
    '课程数: ' + data.courses.length + '（自建 ' + data.courses.filter(c => c.custom).length + '）/ 日程: ' + data.events.length,
    '偏好开关: ' + JSON.stringify(data.prefs || {}),
    '本地数据大小: ' + (localStorage.getItem(LS_KEY) || '').length + ' 字节',
    '',
    '== 前端日志 ==',
    localStorage.getItem('diag-js') || '[]',
    '',
    '== 原生日志 ==',
    native || '(浏览器模式无原生日志)'
  ].join('\n');
  openSheet(`<h3>诊断日志</h3>
    <div class="field"><textarea id="dg" readonly style="height:42vh">${esc(text)}</textarea></div>
    <div class="sheet-actions">
      <button class="btn" id="dg-copy">复制日志</button>
      <button class="btn" id="dg-clear">清空日志</button>
    </div>`);
  $('#dg-copy').onclick = async () => { const ok = await copyText(text); toast(ok ? '已复制' : '复制失败'); };
  $('#dg-clear').onclick = () => {
    try { localStorage.removeItem('diag-js'); } catch (e) {}
    try { if (window.Android && window.Android.clearDiag) window.Android.clearDiag(); } catch (e) {}
    closeSheet(); toast('已清空日志');
  };
}

/* ---------- 设置中心（最顶端设置唯一大按钮登录窗口，不展示任何用户信息） ---------- */
function renderSettings() {
  if (typeof syncCheckinStateFromNative === 'function') syncCheckinStateFromNative();
  const prefs = Object.assign({}, DEFAULT_PREFS, data.prefs || {});
  const byDay = {};
  data.courses.forEach(c => { (byDay[c.day] = byDay[c.day] || []).push(c); });
  const courseCount = data.courses.filter(c => !c.custom).length;
  const taskCount = data.courses.filter(c => c.custom).length;
  const hasEverLogged = !!(typeof checkinUi !== 'undefined' && checkinUi.state && (checkinUi.state.everLogged || checkinUi.state.loggedIn))
    || data.courses.some(c => !c.custom && !c.manual);

  let html = `<button type="button" class="settings-login-bigbtn" id="btn-settings-top-login">
    <div class="slb-icon">
      <svg viewBox="0 0 24 24"><path d="M12 3l7 3v5.5c0 4.6-3 8.4-7 9.5-4-1.1-7-4.9-7-9.5V6l7-3z"/><path d="M9 12.2l2.1 2.1 4-4.2"/></svg>
    </div>
    <div class="slb-body">
      <div class="slb-title">${hasEverLogged ? '重新登录学校账号' : '登录学校统一身份认证'}</div>
      <div class="slb-sub">登录一次即可自动同步课表、考试安排与平安打卡</div>
    </div>
    <span class="slb-arrow">›</span>
  </button>
  ${typeof renderSettingsUpdateEntryHtml === 'function' ? renderSettingsUpdateEntryHtml() : ''}

  <div class="section-label" style="margin-top:4px">我的课表</div>
  <div class="card" style="display:flex;gap:14px">
    <div style="flex:1"><div class="muted">正课</div><div style="font-size:20px;font-weight:700">${courseCount}</div></div>
    <div style="flex:1"><div class="muted">自建任务</div><div style="font-size:20px;font-weight:700">${taskCount}</div></div>
    <div style="flex:1"><div class="muted">日程</div><div style="font-size:20px;font-weight:700">${data.events.length}</div></div>
    <div style="flex:1"><div class="muted">考试</div><div style="font-size:20px;font-weight:700">${(data.exams || []).length}</div></div>
  </div>`;

  (function () {
    const ds = [];
    data.courses.forEach(c => (c.dates || []).forEach(d => ds.push(d)));
    if (!ds.length) return;
    ds.sort();
    const fmt = x => x.slice(5).replace('-', '/');
    html += `<div class="muted" style="margin:-2px 2px 12px">已同步课表范围：${fmt(ds[0])} – ${fmt(ds[ds.length - 1])}，共 ${ds.length} 节课</div>`;
  })();

  const remOpts = [
    { v: 0, t: '关闭' }, { v: 10, t: '10分钟' }, { v: 15, t: '15分钟' }, { v: 20, t: '20分钟' }, { v: 30, t: '30分钟' }
  ];
  html += `<div class="section-label">提醒与上课时间</div>
  <div class="list">
    <div class="list-item" style="flex-direction:column;align-items:stretch;gap:8px">
      <div style="display:flex;justify-content:space-between;align-items:center">
        <div>
          <div class="li-title">上课前发通知提醒</div>
          <div class="li-sub">按所选时间提前发手机通知，提醒下节课的教室与节次</div>
        </div>
        ${typeof window.Android !== 'undefined' ? '<button class="chip sm" id="btn-test-remind" style="flex:0 0 auto;white-space:nowrap">测试通知</button>' : ''}
      </div>
      <div class="chips">
        ${remOpts.map(o => `<button class="chip sm ${+prefs.reminderMins === o.v ? 'on' : ''}" data-remind-min="${o.v}">${o.t}</button>`).join('')}
      </div>
    </div>
    ${+prefs.reminderMins > 0 ? `<button class="list-item" data-pref-toggle="reminderCustom">
      <div class="li-main"><div class="li-title">考试与自建任务也提醒</div><div class="li-sub">未完成的考试和自建任务同样提前发手机通知</div></div>
      <span class="switch ${prefs.reminderCustom ? 'on' : ''}"></span>
    </button>` : ''}
    <button class="list-item" id="btn-periods">
      <div class="li-main"><div class="li-title">每节课上下课时间</div><div class="li-sub">同步课表时自动匹配学校时间，也可点此手动微调（${data.periods[0].s} – ${data.periods[data.periods.length - 1].e}）</div></div>
      <span class="li-arrow">›</span>
    </button>
  </div>`;

  html += `<div class="section-label">应用外观</div>
  <div class="list">
    <div class="list-item" style="flex-wrap:wrap;gap:8px">
      <div class="li-main"><div class="li-title">深浅色模式</div><div class="li-sub">可跟随手机系统深色模式自动切换</div></div>
      <div class="chips" id="theme-chips">
        <button class="chip sm ${state.theme === 'auto' ? 'on' : ''}" data-theme="auto">跟随系统</button>
        <button class="chip sm ${state.theme === 'light' ? 'on' : ''}" data-theme="light">浅色</button>
        <button class="chip sm ${state.theme === 'dark' ? 'on' : ''}" data-theme="dark">深色</button>
      </div>
    </div>
  </div>`;

  const wThemes = [
    { k: 'light', t: '浅色白卡' }, { k: 'dark', t: '深色护眼' }, { k: 'follow', t: '跟随系统' }
  ];
  const wAlphas = [100, 85, 70, 55];
  html += `<div class="section-label">桌面小组件（2×3 整周课表）</div>
  <div class="list">
    <div class="list-item" style="flex-direction:column;align-items:stretch;gap:8px">
      <div class="li-main"><div class="li-title">小组件配色</div><div class="li-sub">切换后手机桌面上的课表小组件立即变色</div></div>
      <div class="chips">
        ${wThemes.map(x => `<button class="chip sm ${prefs.widgetTheme === x.k ? 'on' : ''}" data-wtheme="${x.k}">${x.t}</button>`).join('')}
      </div>
    </div>
    <div class="list-item" style="flex-direction:column;align-items:stretch;gap:8px">
      <div class="li-main"><div class="li-title">小组件背景不透明度</div><div class="li-sub">数值越低越透明，能透出手机桌面壁纸</div></div>
      <div class="chips">
        ${wAlphas.map(a => `<button class="chip sm ${+prefs.widgetAlpha === a ? 'on' : ''}" data-walpha="${a}">${a}%</button>`).join('')}
      </div>
    </div>
    <button class="list-item" id="btn-widget">
      <div class="li-main"><div class="li-title">如何把课表放到手机桌面</div>
      <div class="li-sub">查看添加 2×3 整周课表桌面小组件的步骤</div></div>
      <span class="li-arrow">›</span>
    </button>
  </div>`;

  const orderedEntries = [];
  for (let d = 1; d <= 7; d++) {
    const list = (byDay[d] || []).slice().sort((a, b) => a.start - b.start);
    list.forEach(c => orderedEntries.push({ day: d, c }));
  }
  const totalMgrCount = orderedEntries.length;
  const FOLD_LIMIT = 3;
  const canFoldMgr = totalMgrCount > FOLD_LIMIT;
  const mgrOpen = canFoldMgr && !!state.courseMgrOpen;
  const shownEntries = (!canFoldMgr || mgrOpen) ? orderedEntries : orderedEntries.slice(0, FOLD_LIMIT);
  const hiddenMgrCount = Math.max(0, totalMgrCount - shownEntries.length);

  html += `<div class="section-label" style="display:flex;justify-content:space-between;align-items:center">
    <span>课程与任务管理${totalMgrCount ? `（共 ${totalMgrCount} 项）` : ''}</span>
    ${mgrOpen ? '<button type="button" id="btn-course-mgr-top" style="color:var(--accent);font-size:12px;font-weight:500">收起 ▴</button>' : ''}
  </div>
  <div class="list">`;
  if (!totalMgrCount) {
    html += `<div class="list-item" style="color:var(--sub);font-size:13px">暂无课程，可从最顶端登录导入或点下方按钮手动添加</div>`;
  } else {
    let lastDay = -1;
    shownEntries.forEach(({ day, c }) => {
      if (day !== lastDay) {
        lastDay = day;
        html += `<div class="list-item" style="background:var(--field);padding:7px 14px;pointer-events:none"><div class="li-title" style="font-size:12px;color:var(--sub)">周${WEEK_CN[day - 1]}</div></div>`;
      }
      const r = periodRange(c.start, c.span);
      html += `<button type="button" class="list-item" data-course-manage="${c.id}">
        <span class="dot" style="--h:${courseHue(c)}"></span>
        <div class="li-main"><div class="li-title">${esc(c.name)}</div>
        <div class="li-sub">${c.custom ? '任务 · ' : (c.manual ? '手动 · ' : '')}${r.s}–${r.e}${c.room ? ' · ' + esc(c.room) : ''}${c.dates && c.dates.length ? ' · ' + c.dates.length + ' 次' : ' · 每周'}</div></div>
        <span class="li-arrow">›</span>
      </button>`;
    });
    if (canFoldMgr) {
      html += `<button type="button" class="ck-drawer-handle" id="btn-course-mgr-drawer">
        <span>${mgrOpen ? '收起列表（仅显示前 3 项）' : `展开其余 ${hiddenMgrCount} 项课程与任务`}</span>
        <i class="ck-caret">${mgrOpen ? '▴' : '▾'}</i>
      </button>`;
    }
  }
  html += `</div>
  <div style="display:flex;gap:8px;margin-top:10px">
    <button class="btn" id="course-add">+ 手动加课</button>
    <button class="btn" id="task-add-in-settings">+ 新建自建任务</button>
  </div>`;

  html += `<div class="section-label">日历导出与备份</div>
  <div class="list">
    <button class="list-item" id="btn-export-ics"><div class="li-main"><div class="li-title">导出到手机系统日历（.ics）</div><div class="li-sub">生成日历文件，可导入系统自带日历或手环提醒</div></div><span class="li-arrow">›</span></button>
    <button class="list-item" id="btn-export"><div class="li-main"><div class="li-title">导出备份文件（JSON）</div><div class="li-sub">把当前所有课程、任务和日程保存为备份文件</div></div><span class="li-arrow">›</span></button>
    <button class="list-item" id="btn-import"><div class="li-main"><div class="li-title">恢复备份（JSON）</div><div class="li-sub">粘贴之前导出的备份内容恢复数据</div></div><span class="li-arrow">›</span></button>
    <button class="list-item" id="btn-load-demo"><div class="li-main"><div class="li-title">载入示例课表（体验用）</div><div class="li-sub">填入测试用的课程、考试和重叠任务看看效果</div></div><span class="li-arrow">›</span></button>
    <button class="list-item" id="btn-reset"><div class="li-main"><div class="li-title" style="color:var(--danger)">清空全部数据</div><div class="li-sub">删除本机保存的所有课程、考试、任务与日程</div></div><span class="li-arrow">›</span></button>
  </div>`;

  html += `<div class="section-label">问题排查与关于</div>
  <div class="list" style="margin-bottom:10px">
    <button class="list-item" id="btn-diag">
      <div class="li-main"><div class="li-title">运行日志（反馈问题用）</div>
      <div class="li-sub">遇到异常时可在此复制运行日志发给开发者排查</div></div>
      <span class="li-arrow">›</span>
    </button>
  </div>
  <div class="card muted" style="font-size:12px;line-height:1.75">
    <b style="color:var(--text)">绘课表 v${esc(APP_VERSION)}</b><br>
    面向中南林业科技大学同学的轻量个人课表与日程工具。<br>
    支持融合门户一键/静默同步、周视图重叠混色、任务打卡、课前本地提醒与 2×3 桌面小组件。<br>
    所有数据仅保存在本机，不上传任何服务器。
  </div>`;
  $('#settingsBody').innerHTML = html;
}

