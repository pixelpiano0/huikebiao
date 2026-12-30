/* ================= 06. 全局事件路由、主题联动与初次启动登录入口 ================= */
const INIT_LOGIN_FLAG = 'hkb-init-login-v13';

function openStartupLoginModal() {
  const mask = $('#startupLoginMask');
  if (mask) mask.classList.add('show');
}

function closeStartupLoginModal(markDone) {
  if (markDone) {
    try {
      localStorage.setItem(INIT_LOGIN_FLAG, '1');
      localStorage.setItem('hkb-init-login-done', '1');
    } catch (e) {}
  }
  const mask = $('#startupLoginMask');
  if (mask) mask.classList.remove('show');
  if (markDone && typeof triggerStartupUpdateCheck === 'function') {
    triggerStartupUpdateCheck();
  }
}

function refresh() {
  setTimeout(() => { if (window.__syncBar) window.__syncBar(); }, 0);
  if (state.tab === 'week') renderWeek();
  if (state.tab === 'today') renderToday();
  if (state.tab === 'agenda') renderAgenda();
  if (state.tab === 'checkin') renderCheckin();
  if (state.tab === 'settings') renderSettings();
}

function switchTab(tab) {
  if (tab !== 'settings') state.courseMgrOpen = false;
  state.tab = tab;
  $$('#tabbar button').forEach(b => b.classList.toggle('active', b.dataset.tab === tab));
  $$('.view').forEach(v => v.classList.toggle('active', v.id === 'view-' + tab));
  const titles = { week: '本周课表', today: '今天', agenda: '日程', checkin: '平安打卡', settings: '设置' };
  if (tab !== 'week') {
    $('#barTitle').textContent = titles[tab] || '绘课表';
    if (tab === 'checkin') {
      $('#barSub').textContent = '与课表共用学校登录 · 每晚自动打卡';
      if (typeof resetCheckinDrawerDefault === 'function') resetCheckinDrawerDefault();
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
$('#btnNewTask').addEventListener('click', () => openNewCreateChooser());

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
    '[data-tevdetail]', '[data-tgroup]',
    '[data-exam-detail]',
    '#btn-sync-exams',
    '[data-ck-toggle]', '[data-ck-rec-err]', '#ck-hero-err',
    '#ck-master-toggle', '#ck-drawer-btn',
    '#btnCheckinLog', '#ck-open-logs', '#ck-run-now', '#ck-query-now',
    '#ck-notif', '#ck-battery', '#ck-exact-alarm', '#ck-app-settings',
    '#btn-settings-top-login', '#btn-startup-login', '#btn-startup-skip',
    '#btn-check-update',
    '#upd-btn-start', '#upd-btn-ignore', '#upd-btn-browser', '#upd-btn-browser-btn',
    '#upd-btn-bg', '#upd-btn-cancel', '#upd-btn-install', '#upd-btn-later', '#upd-btn-retry',
    '#btn-course-mgr-drawer', '#btn-course-mgr-top',
    '#ev-add', '#course-add', '#task-add-in-settings',
    '#btn-export', '#btn-export-ics', '#btn-import', '#btn-load-demo', '#btn-reset',
    '#btn-periods', '#btn-test-remind',
    '#empty-go-settings', '#empty-add', '#empty-demo', '#btn-diag', '#btn-widget', '#barTitleWrap'
  ].join(','));
  if (!t) return;

  // 全局唯一登录入口：初次启动弹窗与设置最顶端大按钮
  if (t.id === 'btn-startup-login') {
    closeStartupLoginModal(true);
    return openUnifiedLoginEntry();
  }
  if (t.id === 'btn-startup-skip') {
    closeStartupLoginModal(true);
    return;
  }
  if (t.id === 'btn-settings-top-login') {
    return openUnifiedLoginEntry();
  }
  if (t.id === 'btn-check-update') {
    return triggerManualUpdateCheck();
  }
  if (t.id === 'upd-btn-start' || t.id === 'upd-btn-retry') {
    return startNativeOrWebUpdateDownload();
  }
  if (t.id === 'upd-btn-ignore' || t.id === 'upd-btn-later') {
    return closeUpdateModal();
  }
  if (t.id === 'upd-btn-browser' || t.id === 'upd-btn-browser-btn') {
    return openExternalReleaseUrl(updaterUi.downloadUrl || updaterUi.htmlUrl);
  }
  if (t.id === 'upd-btn-bg') {
    updaterUi.backgroundMode = true;
    if (window.Android && window.Android.setUpdateBackgroundMode) {
      window.Android.setUpdateBackgroundMode(true);
    }
    closeUpdateModal();
    if (state.tab === 'settings') renderSettings();
    toast('已转入后台下载，完成后会在下次打开应用时提示直接安装', 2600);
    return;
  }
  if (t.id === 'upd-btn-cancel') {
    updaterUi.downloading = false;
    updaterUi.backgroundMode = false;
    if (window.Android && window.Android.cancelAppUpdateDownload) {
      window.Android.cancelAppUpdateDownload();
    }
    closeUpdateModal();
    if (state.tab === 'settings') renderSettings();
    toast('已取消下载');
    return;
  }
  if (t.id === 'upd-btn-install') {
    if (window.Android && window.Android.installReadyUpdate) {
      window.Android.installReadyUpdate();
    } else {
      openExternalReleaseUrl(updaterUi.downloadUrl || updaterUi.htmlUrl);
    }
    return;
  }

  // 日程页「我的考试」分区路由处理
  if (t.dataset.examDetail) {
    return openExamDetail(t.dataset.examDetail);
  }
  if (t.id === 'btn-sync-exams') return triggerExamSync();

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
  if (t.id === 'ck-drawer-btn') {
    checkinUi.drawerOpen = !checkinUi.drawerOpen;
    renderCheckin();
    return;
  }
  if (t.id === 'ck-master-toggle') {
    const m = checkinMasterInfo(checkinUi.state);
    if (m.isMixed) {
      checkinUi.drawerOpen = true;
      renderCheckin();
      toast('已单独调整过子开关；把下方 3 个开关全部打开或全部关闭即可恢复总开关', 2600);
      return;
    }
    const nextVal = !m.allOn;
    if (window.Android && window.Android.setCheckinMaster) {
      const raw = window.Android.setCheckinMaster(nextVal);
      if (raw) Object.assign(checkinUi.state, JSON.parse(raw));
    } else {
      checkinUi.state.auto = nextVal;
      checkinUi.state.recheck = nextVal;
      checkinUi.state.keepalive = nextVal;
    }
    renderCheckin();
    toast(nextVal ? '已开启自动打卡总开关' : '已关闭自动打卡总开关');
    return;
  }
  if (t.dataset.ckToggle) {
    const k = t.dataset.ckToggle;
    const curVal = !!checkinUi.state[k];
    const nextVal = !curVal;
    if (window.Android && window.Android.setCheckinPref) {
      const raw = window.Android.setCheckinPref(k, nextVal);
      if (raw) Object.assign(checkinUi.state, JSON.parse(raw));
    } else {
      checkinUi.state[k] = nextVal;
    }
    const afterM = checkinMasterInfo(checkinUi.state);
    if (afterM.isMixed) {
      checkinUi.drawerOpen = true;
    }
    renderCheckin();
    const names = {
      auto: '每晚自动打卡',
      recheck: '22:35 打卡结果通知',
      keepalive: '自动延长登录有效期'
    };
    if (!afterM.isMixed) {
      toast((names[k] || '设置') + '已' + (nextVal ? '开启' : '关闭') + '（总开关已恢复可用）');
    } else {
      toast((names[k] || '设置') + '已' + (nextVal ? '开启' : '关闭'));
    }
    return;
  }
  if (t.id === 'ck-notif') {
    if (window.Android && window.Android.requestCheckinNotificationPerm) {
      window.Android.requestCheckinNotificationPerm();
    } else {
      toast('通知权限需在手机安装版 App 内开启');
    }
    return;
  }
  if (t.id === 'ck-exact-alarm') {
    if (window.Android && window.Android.requestExactAlarmPerm) {
      window.Android.requestExactAlarmPerm();
    } else {
      toast('闹钟权限需在手机安装版 App 内开启');
    }
    return;
  }
  if (t.id === 'ck-battery') {
    if (window.Android && window.Android.requestBatteryWhitelist) {
      if (checkinUi.state.batteryWhitelisted) {
        openSheet(`<h3>锁屏后台联网权限已开启</h3>
          <div class="card muted" style="font-size:13px;line-height:1.75">
            手机已允许绘课表在锁屏休眠后临时联网完成打卡。<br>
            · <b>有什么用</b>：手机熄屏一段时间后会默认切断后台应用网络，开启后晚上 21:05 闹钟响起时才能正常发出打卡请求；<br>
            · <b>费不费电</b>：只在定时打卡唤醒的几秒钟里联网，平时不在后台常驻，几乎不费电。<br>
            （安卓系统规定应用无法自己取消该权限，如需关闭可前往手机系统设置修改）
          </div>
          <div class="sheet-actions">
            <button class="btn" id="bw-settings">打开系统设置</button>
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
      toast('该系统权限需在手机安装版 App 内开启');
    }
    return;
  }
  if (t.id === 'ck-app-settings') {
    if (window.Android && window.Android.openAutoStartSettings) {
      window.Android.openAutoStartSettings();
    } else if (window.Android && window.Android.openAppSettings) {
      window.Android.openAppSettings();
    } else {
      toast('系统应用设置需在手机安装版 App 内打开');
    }
    return;
  }

  if (t.id === 'btn-course-mgr-drawer' || t.id === 'btn-course-mgr-top') {
    state.courseMgrOpen = !state.courseMgrOpen;
    renderSettings();
    return;
  }
  if (t.id === 'ev-add') return openEventEditor(null);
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
  if (t.dataset.tevdetail) {
    if (window.__lastSheetDrag && Date.now() - window.__lastSheetDrag < 300) return;
    if (taskSheetOpen) closeTaskSheet();
    return openEventDetail(t.dataset.tevdetail, t.dataset.tdate);
  }
  if (t.dataset.tgroup) {
    if (window.__lastSheetDrag && Date.now() - window.__lastSheetDrag < 300) return;
    if (taskSheetOpen) closeTaskSheet();
    try { return openGroupDetail(JSON.parse(t.dataset.tgroup)); } catch (e) { return; }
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
  if (t.id === 'empty-go-settings') return routeToSettingsForRelogin('请点击最顶端的登录按钮一键导入学校数据');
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
    try {
      localStorage.removeItem(INIT_LOGIN_FLAG);
      localStorage.removeItem('hkb-init-login-done');
    } catch (e) {}
    try {
      if (window.Android && window.Android.resetCheckinSwitches) {
        const raw = window.Android.resetCheckinSwitches();
        if (raw) Object.assign(checkinUi.state, JSON.parse(raw));
      }
    } catch (e) {}
    save(); refresh(); toast('已清空全部数据');
  }
});

/* ---------- 原生桥接全局回调 ---------- */
window.__setInsets = function (t, b) {
  const r = document.documentElement;
  if (typeof t === 'number') r.style.setProperty('--inset-top', t + 'px');
  if (typeof b === 'number') r.style.setProperty('--inset-bottom', b + 'px');
};

window.__onUnifiedLoginComplete = function (raw) {
  closeStartupLoginModal(true);
  setTimeout(function () { handleUnifiedLoginComplete(raw); }, 25);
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
  setTimeout(function () { applyImportedExams(raw, { silent: true }); }, 20);
};

window.__onNotifPermResult = function (granted) {
  if (!granted) {
    toast('尚未开启通知权限，提醒可能无法弹出，可在手机系统设置中开启绘课表通知', 3000);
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
  $('#btnImportTop').addEventListener('click', () => triggerPortalImport());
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
  if (Array.isArray(data.exams) && data.exams.length) {
    const sr = syncExamsToCourseTasks({ forceRestore: false });
    if (sr.added > 0 || sr.removed > 0) save();
  }
  syncWidget();
  switchTab('week');
  try {
    if (typeof syncCheckinStateFromNative === 'function') syncCheckinStateFromNative();
    if (typeof syncUpdaterStateFromNative === 'function') syncUpdaterStateFromNative();
    if (!localStorage.getItem(INIT_LOGIN_FLAG)) {
      openStartupLoginModal();
    } else if (typeof triggerStartupUpdateCheck === 'function') {
      triggerStartupUpdateCheck();
    }
  } catch (e) {}
  /*__SW_REGISTER__*/
})();

