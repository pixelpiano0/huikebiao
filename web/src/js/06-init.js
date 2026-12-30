/* ================= 06. 全局事件路由、主题联动与启动入口 ================= */
function refresh() {
  setTimeout(() => { if (window.__syncBar) window.__syncBar(); }, 0);
  if (state.tab === 'week') renderWeek();
  if (state.tab === 'today') renderToday();
  if (state.tab === 'agenda') renderAgenda();
  if (state.tab === 'checkin') renderCheckin();
  if (state.tab === 'settings') renderSettings();
}

function switchTab(tab) {
  state.tab = tab;
  $$('#tabbar button').forEach(b => b.classList.toggle('active', b.dataset.tab === tab));
  $$('.view').forEach(v => v.classList.toggle('active', v.id === 'view-' + tab));
  const titles = { week: '本周课表', today: '今天', agenda: '日程', checkin: '平安打卡', settings: '设置' };
  if (tab !== 'week') {
    $('#barTitle').textContent = titles[tab] || '绘课表';
    if (tab === 'checkin') {
      $('#barSub').textContent = '与课表共享统一身份认证 · 夜间自动打卡';
    } else if (tab === 'agenda' && typeof updateAgendaHeaderSub === 'function') {
      updateAgendaHeaderSub();
    } else {
      $('#barSub').textContent = '';
    }
  }
  document.querySelectorAll('#btnNewTask,#btnThisWeek,#btnImportTop').forEach(b => b.style.display = tab === 'week' ? '' : 'none');
  const ckLogBtn = $('#btnCheckinLog');
  if (ckLogBtn) ckLogBtn.classList.toggle('hidden', tab !== 'checkin');
  const caret = $('#barCaret'); if (caret) caret.style.display = tab === 'week' ? '' : 'none';
  window.scrollTo(0, 0);
  if (typeof closeTaskSheet === 'function' && taskSheetOpen) closeTaskSheet();
  refresh();
}

function setTheme(mode) {
  state.theme = mode;
  localStorage.setItem('tt-theme', mode);
  const dark = mode === 'dark' || (mode === 'auto' && matchMedia('(prefers-color-scheme: dark)').matches);
  document.documentElement.classList.toggle('dark', dark);
  try { if (window.Android && window.Android.setBars) window.Android.setBars(dark ? 1 : 0); } catch (e) {}
  if (state.tab === 'settings') renderSettings();
}

function setReminderMinutes(mins) {
  data.prefs = Object.assign({}, DEFAULT_PREFS, data.prefs || {}, { reminderMins: mins });
  if (mins > 0 && window.Android && window.Android.requestNotificationPermission) {
    try { window.Android.requestNotificationPermission(); } catch (e) {}
  }
  save();
  renderSettings();
  toast(mins > 0 ? `已开启课前 ${mins} 分钟通知提醒` : '已关闭课前提醒');
}

$('#backdrop').addEventListener('click', closeSheet);
const _ckMask = $('#ckErrMask');
if (_ckMask) _ckMask.addEventListener('click', e => { if (e.target === _ckMask) closeCheckinErrorModal(); });
$$('#tabbar button').forEach(b => b.addEventListener('click', () => switchTab(b.dataset.tab)));
$('#btnThisWeek').addEventListener('click', () => { state.weekOffset = 0; renderWeek(); });
$('#btnNewTask').addEventListener('click', () => openTaskEditor(null));

document.addEventListener('click', ev => {
  // 1) 打勾按钮优先处理（阻止冒泡进详情）
  const chkCourse = ev.target.closest('[data-course-toggle]');
  if (chkCourse) {
    ev.stopPropagation();
    const done = toggleCourseDone(chkCourse.dataset.courseToggle, chkCourse.dataset.tdate);
    refresh();
    toast(done ? '✓ 任务已完成' : '已恢复未完成');
    return;
  }
  const chkEv = ev.target.closest('[data-ev-toggle]');
  if (chkEv) {
    ev.stopPropagation();
    const done = toggleEventDone(chkEv.dataset.evToggle, chkEv.dataset.tdate);
    refresh();
    toast(done ? '✓ 日程已完成' : '已恢复未完成');
    return;
  }

  const t = ev.target.closest([
    '[data-ev-edit]', '[data-ev-del]', '[data-course-manage]', '[data-theme]',
    '[data-pref-toggle]', '[data-remind-min]', '[data-wtheme]', '[data-walpha]',
    '[data-week]', '[data-gedit]', '[data-gdel]', '[data-gdone]',
    '[data-gev-edit]', '[data-gev-del]', '[data-gev-done]', '[data-tdetail]',
    '[data-exam-detail]', '#today-go-exams',
    '#btn-sync-exams', '#btn-open-exam-web', '#btn-toggle-examgrid',
    '[data-ck-toggle]', '[data-ck-rec-err]', '#ck-hero-err',
    '#btnCheckinLog', '#ck-open-logs', '#ck-run-now', '#ck-query-now',
    '#ck-auth-unified', '#ck-auth-reuse', '#ck-auth-sms', '#ck-auth-logout',
    '#ck-battery', '#ck-app-settings',
    '#ev-add', '#btn-toggle-aggrid', '#course-add', '#task-add-in-settings',
    '#btn-export', '#btn-export-ics', '#btn-import', '#btn-load-demo', '#btn-reset',
    '#btn-portal', '#btn-portal-web', '#btn-periods', '#btn-test-remind',
    '#empty-import', '#empty-add', '#empty-demo', '#btn-diag', '#btn-widget', '#barTitleWrap'
  ].join(','));
  if (!t) return;

  // 日程页「我的考试」分区路由处理
  if (t.id === 'today-go-exams') {
    switchTab('agenda');
    setTimeout(() => {
      const sec = $('#my-exams-sec');
      if (sec) sec.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }, 40);
    return;
  }
  if (t.dataset.examDetail) {
    return openExamDetail(t.dataset.examDetail);
  }
  if (t.id === 'btn-sync-exams') return triggerExamSync(false);
  if (t.id === 'btn-open-exam-web') return triggerExamSync(true);
  if (t.id === 'btn-toggle-examgrid') {
    data.prefs = Object.assign({}, DEFAULT_PREFS, data.prefs || {});
    data.prefs.examInGrid = data.prefs.examInGrid === false;
    const sr = syncExamsToCourseTasks({ forceRestore: data.prefs.examInGrid });
    save(); refresh();
    toast(data.prefs.examInGrid
      ? `已将 ${sr.added + sr.updated} 场考试作为自建任务添加到主课表`
      : '已从主课表移除自动生成的考试任务');
    return;
  }

  // 平安打卡路由处理
  if (t.id === 'ck-hero-err') {
    const s = checkinUi.state;
    return openCheckinErrorModal({
      rawMsg: s.lastMsg,
      errCode: s.lastErrCode,
      errMsg: s.lastErrMsg,
      timeStr: s.lastTimeStr
    });
  }
  if (t.dataset.ckRecErr !== undefined) {
    const rec = (checkinUi.state.records || [])[+t.dataset.ckRecErr];
    if (rec) {
      return openCheckinErrorModal({
        rawMsg: rec.msg,
        errCode: rec.errCode,
        errMsg: rec.errMsg,
        timeStr: rec.timeStr
      });
    }
  }
  if (t.id === 'btnCheckinLog' || t.id === 'ck-open-logs') return openCheckinLogsSheet();
  if (t.id === 'ck-run-now') return triggerCheckinRunNow();
  if (t.id === 'ck-query-now') return triggerCheckinQuery(false);
  if (t.id === 'ck-auth-unified') {
    if (window.Android && window.Android.openUnifiedAuth) {
      window.Android.openUnifiedAuth(data.courses.length === 0);
    } else {
      toast('统一身份认证登录需在 Android 安装版 App 内打开');
    }
    return;
  }
  if (t.id === 'ck-auth-reuse') {
    if (window.Android && window.Android.trySilentBindCheckin) {
      toast('正在检测并复用课表统一认证会话…');
      window.Android.trySilentBindCheckin();
    } else {
      toast('请在 Android 安装版 App 内使用');
    }
    return;
  }
  if (t.id === 'ck-auth-sms') return openCheckinSmsSheet();
  if (t.id === 'ck-auth-logout') {
    if (!confirm('确定解除平安打卡账号绑定并关闭自动打卡闹钟吗？（已导入的课表不受影响）')) return;
    if (window.Android && window.Android.checkinLogout) {
      const raw = window.Android.checkinLogout();
      if (raw) Object.assign(checkinUi.state, JSON.parse(raw));
    } else {
      checkinUi.state.loggedIn = false;
    }
    renderCheckin();
    toast('已解除平安打卡绑定');
    return;
  }
  if (t.dataset.ckToggle) {
    const k = t.dataset.ckToggle;
    const nextVal = !checkinUi.state[k];
    if (window.Android && window.Android.setCheckinPref) {
      const raw = window.Android.setCheckinPref(k, nextVal);
      if (raw) Object.assign(checkinUi.state, JSON.parse(raw));
    } else {
      checkinUi.state[k] = nextVal;
    }
    renderCheckin();
    const names = {
      auto: '每日自动打卡',
      recheck: '22:35 终局复核',
      heartbeat: '后台 15 分钟诊断心跳',
      exitWarn: '退出界面提醒通知'
    };
    toast((names[k] || '设置') + '已' + (nextVal ? '开启' : '关闭'));
    return;
  }
  if (t.id === 'ck-battery') {
    if (window.Android && window.Android.requestBatteryWhitelist) {
      if (checkinUi.state.batteryWhitelisted) {
        openSheet(`<h3>电池优化白名单已开启</h3>
          <div class="card muted" style="font-size:12.5px;line-height:1.75">
            当前已处于系统<b>「无限制 / 忽略电池优化」</b>白名单中。<br>
            · <b>核心作用</b>：解除手机息屏深度休眠（Doze）下的后台断网限制，确保夜间 21:05 闹钟唤醒瞬间能正常发出打卡请求；<br>
            · <b>耗电影响</b>：仅在闹钟唤醒的数秒内联网，平时零后台常驻、不增加额外耗电。<br>
            （Android 系统规定应用无法自行关闭白名单，如需关闭可前往系统设置修改）
          </div>
          <div class="sheet-actions">
            <button class="btn" id="bw-settings">前往系统设置</button>
            <button class="btn primary" id="bw-ok">保持开启</button>
          </div>`);
        setTimeout(() => {
          const bOk = $('#bw-ok'), bSet = $('#bw-settings');
          if (bOk) bOk.onclick = closeSheet;
          if (bSet) bSet.onclick = () => { closeSheet(); if (window.Android.openAppSettings) window.Android.openAppSettings(); };
        }, 0);
      } else {
        window.Android.requestBatteryWhitelist();
      }
    } else {
      toast('电池优化白名单需在 Android 安装版 App 内申请');
    }
    return;
  }
  if (t.id === 'ck-app-settings') {
    if (window.Android && window.Android.openAppSettings) {
      window.Android.openAppSettings();
    } else {
      toast('系统应用设置需在 Android 安装版 App 内打开');
    }
    return;
  }

  if (t.id === 'ev-add') return openEventEditor(null);
  if (t.id === 'btn-toggle-aggrid') {
    data.prefs = Object.assign({}, DEFAULT_PREFS, data.prefs || {});
    data.prefs.agendaInGrid = !data.prefs.agendaInGrid;
    save(); refresh();
    toast(data.prefs.agendaInGrid ? '已开启：带时间日程同步显示在周课表' : '已关闭日程周表联动');
    return;
  }
  if (t.id === 'course-add') return openCourseEditor(null);
  if (t.id === 'task-add-in-settings') return openTaskEditor(null);
  if (t.dataset.evEdit) return openEventEditor(t.dataset.evEdit);
  if (t.dataset.courseManage) {
    const item = data.courses.find(x => x.id === t.dataset.courseManage);
    if (!item) return;
    return item.custom ? openTaskEditor(item.id) : openCourseEditor(item.id);
  }
  if (t.dataset.evDel) {
    if (!confirm('删除这条日程？')) return;
    data.events = data.events.filter(e => e.id !== t.dataset.evDel);
    save(); refresh(); toast('已删除');
    return;
  }
  if (t.dataset.theme) { setTheme(t.dataset.theme); return; }

  // 偏好开关
  if (t.dataset.prefToggle) {
    const k = t.dataset.prefToggle;
    data.prefs = Object.assign({}, DEFAULT_PREFS, data.prefs || {});
    data.prefs[k] = !data.prefs[k];
    if (k === 'examInGrid') syncExamsToCourseTasks({ forceRestore: data.prefs.examInGrid });
    save(); renderSettings();
    toast('设置已更新');
    return;
  }
  if (t.dataset.remindMin !== undefined) {
    setReminderMinutes(+t.dataset.remindMin);
    return;
  }
  if (t.id === 'btn-test-remind') {
    if (window.Android && window.Android.testReminder) {
      window.Android.testReminder();
      toast('已请求发送测试通知，请查看手机顶部通知栏');
    } else {
      toast('测试通知需要在安装版 App 内使用');
    }
    return;
  }
  if (t.dataset.wtheme) {
    data.prefs = Object.assign({}, DEFAULT_PREFS, data.prefs || {}, { widgetTheme: t.dataset.wtheme });
    save(); renderSettings();
    toast('桌面小组件配色已更新');
    return;
  }
  if (t.dataset.walpha !== undefined) {
    data.prefs = Object.assign({}, DEFAULT_PREFS, data.prefs || {}, { widgetAlpha: +t.dataset.walpha });
    save(); renderSettings();
    toast(`小组件不透明度已设为 ${t.dataset.walpha}%`);
    return;
  }

  // 上滑任务面板或今日列表点击查看详情
  if (t.dataset.tdetail) {
    if (window.__lastSheetDrag && Date.now() - window.__lastSheetDrag < 300) return;
    if (taskSheetOpen) closeTaskSheet();
    return openCourseDetail(t.dataset.tdetail, t.dataset.tdate);
  }

  // 重叠组合抽屉动作
  if (t.dataset.gedit) {
    const item = data.courses.find(x => x.id === t.dataset.gedit);
    if (!item) return;
    return item.custom ? openTaskEditor(item.id) : openCourseEditor(item.id);
  }
  if (t.dataset.gdone) {
    const nowDone = toggleCourseDone(t.dataset.gdone, t.dataset.gdate);
    closeSheet(); refresh();
    toast(nowDone ? '✓ 已标记完成' : '已恢复未完成');
    return;
  }
  if (t.dataset.gdel) {
    if (!confirm('删除这个安排？')) return;
    const target = data.courses.find(c => c.id === t.dataset.gdel);
    if (target && target.examTaskId) {
      if (!Array.isArray(data.deletedExamTasks)) data.deletedExamTasks = [];
      if (data.deletedExamTasks.indexOf(target.examTaskId) < 0) data.deletedExamTasks.push(target.examTaskId);
    }
    data.courses = data.courses.filter(c => c.id !== t.dataset.gdel);
    save(); closeSheet(); refresh(); toast('已删除');
    return;
  }
  if (t.dataset.gevEdit) return openEventEditor(t.dataset.gevEdit);
  if (t.dataset.gevDone) {
    const nowDone = toggleEventDone(t.dataset.gevDone, t.dataset.gdate);
    closeSheet(); refresh();
    toast(nowDone ? '✓ 日程已完成' : '已恢复未完成');
    return;
  }
  if (t.dataset.gevDel) {
    if (!confirm('删除这条日程？')) return;
    data.events = data.events.filter(e => e.id !== t.dataset.gevDel);
    save(); closeSheet(); refresh(); toast('已删除');
    return;
  }

  if (t.dataset && t.dataset.week !== undefined) {
    state.weekOffset = +t.dataset.week;
    closeSheet();
    renderWeek();
    return;
  }
  if (t.id === 'barTitleWrap' && state.tab === 'week') return openWeekPicker();

  if (t.id === 'btn-widget') {
    openSheet(`<h3>添加桌面小组件</h3>
      <div class="card muted" style="font-size:13px;line-height:1.8">
        1. 回到手机桌面，双指捏合或长按空白处<br>
        2. 点「添加小部件 / 小组件」<br>
        3. 找到「绘课表」，把 <b>2×3 整周课表</b> 拖到桌面<br><br>
        · 在 App 内修改课表、任务或小组件配色/透明度后<b>立即同步重绘</b>；<br>
        · 每天零点及手机重启后自动刷新「今天」高亮蓝块，平时零后台唤醒。
      </div>
      <div class="sheet-actions"><button class="btn primary" id="wg-close">知道了</button></div>`);
    setTimeout(() => { const b = $('#wg-close'); if (b) b.onclick = closeSheet; }, 0);
    return;
  }
  if (t.id === 'btn-periods') return openPeriodsEditor();
  if (t.id === 'btn-diag') return openDiagnostics();
  if (t.id === 'empty-add') return openCourseEditor(null);
  if (t.id === 'empty-import' || t.id === 'btn-portal') return triggerPortalImport(false);
  if (t.id === 'btn-portal-web') return triggerPortalImport(true);
  if (t.id === 'empty-demo' || t.id === 'btn-load-demo') {
    if (data.courses.length && !confirm('加载示例数据将覆盖当前课表（可先导出备份），确定继续吗？')) return;
    return loadDemoExperienceData();
  }
  if (t.id === 'btn-export-ics') return exportIcsDialog();
  if (t.id === 'btn-export') return exportData();
  if (t.id === 'btn-import') return importData();
  if (t.id === 'btn-reset') {
    if (!confirm('清空全部课程、自建任务和日程？')) return;
    const keepPrefs = clone(data.prefs || DEFAULT_PREFS);
    data = clone(DEFAULT_DATA);
    data.prefs = keepPrefs;
    save(); refresh(); toast('已清空全部数据');
  }
});

/* ---------- 原生桥接全局回调 ---------- */
window.__setInsets = function (t, b) {
  const r = document.documentElement;
  if (typeof t === 'number') r.style.setProperty('--inset-top', t + 'px');
  if (typeof b === 'number') r.style.setProperty('--inset-bottom', b + 'px');
};

window.__importPortal = function (raw) {
  setSyncBtnBusy(false);
  try { toast('正在解析门户课表…'); } catch (e) {}
  setTimeout(function () { importFromPortal(raw, { silent: false }); }, 30);
};

window.__onSilentPortalResult = function (raw) {
  setSyncBtnBusy(false);
  setTimeout(function () { importFromPortal(raw, { silent: true }); }, 20);
};

window.__importExams = function (raw) {
  state.examSyncing = false;
  setTimeout(function () { applyImportedExams(raw, { silent: false }); }, 20);
};

window.__onSilentExamResult = function (raw) {
  setTimeout(function () { applyImportedExams(raw, { silent: true, term: data.examTerm }); }, 20);
};

window.__onNotifPermResult = function (granted) {
  if (!granted) {
    toast('未授予通知权限，课前提醒可能无法弹出，请在系统设置中开启通知', 3000);
  }
};

/* ---------- 启动初始化 ---------- */
(function init() {
  initPager();
  initTaskSheet();
  startNowClock();
  setTheme(state.theme);
  matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => {
    if (state.theme === 'auto') setTheme('auto');
  });
  if (typeof window.Android !== 'undefined') $('#btnImportTop').classList.remove('hidden');
  $('#btnImportTop').addEventListener('click', () => triggerPortalImport(false));
  window.addEventListener('error', function (e) {
    jsDiag('JS错误: ' + (e.message || '') + ' @' + String(e.filename || '').split('/').pop() + ':' + (e.lineno || 0));
  });
  window.addEventListener('unhandledrejection', function (e) {
    const r = e.reason;
    jsDiag('Promise错误: ' + (r && (r.stack || r.message || String(r))));
  });
  window.__syncBar = function () {
    const bar = document.getElementById('appbar');
    if (bar) document.documentElement.style.setProperty('--bar-h', bar.offsetHeight + 'px');
  };
  window.addEventListener('resize', () => { window.__syncBar(); });
  window.__syncBar();
  jsDiag('启动 绘课表 v' + APP_VERSION);
  if (Array.isArray(data.exams) && data.exams.length && (!data.prefs || data.prefs.examInGrid !== false)) {
    const sr = syncExamsToCourseTasks({ forceRestore: false });
    if (sr.added > 0 || sr.removed > 0) save();
  }
  syncWidget();
  switchTab('week');
  /*__SW_REGISTER__*/
})();

