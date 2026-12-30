package cn.dsh.kebiao;

import org.json.JSONObject;

/**
 * 统一身份认证全链路抓取脚本：
 * 1. WebVPN 统一认证入口、学工打卡跨平面出票入口、融合门户课表中心与强智教务 SSO 入口；
 * 2. 融合门户先批量拉取教学周历锚定当前学期 1~20 周，再以 28 天（4 周）为单位分块并发请求 MonthView，
 *    彻底规避学校门户 getEvents 跨出日历边界（如 endDate >= 2027-05-14）时整包返回「没有相关数据」的服务端缺陷；
 * 3. 门户（donePortal）与强智教务（doneJwxt）使用严格分离的桥接回调方法，杜绝异步竞态串台。
 */
public final class PortalScripts {

    public static final String WEBVPN_AUTH_LOGIN = "https://webvpn.csuft.edu.cn/auth/login";
    public static final String WEBVPN_HOME = "https://webvpn.csuft.edu.cn/site-nav/home";
    public static final String WEBVPN_CAS_SIMP_ENTRY =
            "https://https-cas-csuft-edu-cn-443.webvpn.csuft.edu.cn/cas/login?service="
            + "https%3A%2F%2Fsimp.csuft.edu.cn%2Fapi%2FflySource-cas%2FcasLogin";
    public static final String WEBVPN_PORTAL_SCHEDULE =
            "https://https-portal-csuft-edu-cn-443.webvpn.csuft.edu.cn/main.html#/ScheduleCenter";
    public static final String WEBVPN_PORTAL_CAS_REFRESH =
            "https://https-cas-csuft-edu-cn-443.webvpn.csuft.edu.cn/cas/login?service="
            + "https%3A%2F%2Fhttps-portal-csuft-edu-cn-443.webvpn.csuft.edu.cn%2F%3Fpath%3D"
            + "https%253A%252F%252Fhttps-portal-csuft-edu-cn-443.webvpn.csuft.edu.cn%252Fmain.html%2523%252FScheduleCenter";
    public static final String WEBVPN_JWXT_SSO =
            "https://http-jwxt-csuft-edu-cn-80.webvpn.csuft.edu.cn/jsxsd/sso.jsp";
    public static final String DIRECT_JWXT_SSO = "http://jwxt.csuft.edu.cn/jsxsd/sso.jsp";

    private PortalScripts() {}

    /**
     * 检查门户 main.html 是否已落稳且 localStorage.token 未过期：
     * - '0'：仍在 ticket/redirect 跳板页或 token 尚未写入；
     * - 'REFRESH'：发现上一次遗留的 16 小时门户 JWT 已过期，已自动清空并触发 CAS 免密重签；
     * - '1'：已落稳在 main.html 且 JWT 处于有效期内，可安全发起拉取。
     */
    public static final String CHECK_PORTAL_TOKEN_JS =
            "(function(){try{" +
            "var p=location.pathname||'',s=location.search||'',h=location.href||'';" +
            "if(p.indexOf('main.html')<0||s.indexOf('ticket=')>=0||s.indexOf('redirect=')>=0||s.indexOf('path=')>=0||h.indexOf('ticket=')>=0)return '0';" +
            "var t=localStorage.getItem('token')||'';" +
            "if(t.length<=20)return '0';" +
            "var pts=t.split('.');if(pts.length>=2){" +
            "var b64=pts[1].replace(/-/g,'+').replace(/_/g,'/');" +
            "while(b64.length%4)b64+='=';" +
            "var pl=JSON.parse(atob(b64));" +
            "if(pl&&pl.exp&&pl.exp*1000<Date.now()+60000){" +
            "if(!window.__dshTokenRefreshing){window.__dshTokenRefreshing=true;localStorage.removeItem('token');" +
            "location.replace('" + WEBVPN_PORTAL_CAS_REFRESH + "');}" +
            "return 'REFRESH';}" +
            "}" +
            "return '1';" +
            "}catch(e){return '0'}})()";

    /** 在门户页面挂钩 fetch / XHR，记录 /portal-api/ 响应兜底 */
    public static final String HOOK_JS = "(function(){" +
        "if(window.__dshHooked)return;window.__dshHooked=true;window.__apiLog=[];" +
        "function push(u,t){try{window.__apiLog.push({u:u,b:t});if(window.__apiLog.length>30)window.__apiLog.shift();}catch(e){}}" +
        "try{var of=window.fetch;window.fetch=function(i,o){var u=(typeof i==='string')?i:((i&&i.url)||'');" +
        "return of.apply(this,arguments).then(function(r){try{if(u.indexOf('/portal-api/')>-1){var c=r.clone();c.text().then(function(t){push(u,t);})['catch'](function(){});}}catch(e){}return r;});};}catch(e){}" +
        "try{var oo=XMLHttpRequest.prototype.open,os=XMLHttpRequest.prototype.send;" +
        "XMLHttpRequest.prototype.open=function(m,u){this.__u=u;return oo.apply(this,arguments);};" +
        "XMLHttpRequest.prototype.send=function(){var x=this;x.addEventListener('load',function(){try{if((x.__u||'').indexOf('/portal-api/')>-1)push(x.__u,x.responseText);}catch(e){}});return os.apply(this,arguments);};}catch(e){}" +
        "})();";

    public static String buildGrabJs(String bridgeObj) {
        return "(async function(){\n" +
            "  try {\n" +
            "    var t = '';\n" +
            "    try { t = localStorage.getItem('token') || ''; } catch (e) {}\n" +
            "    if (!t || t.length < 15) {\n" +
            "      " + bridgeObj + ".donePortal(JSON.stringify({needLogin:true, token:'no', reason:'no_token'}));\n" +
            "      return;\n" +
            "    }\n" +
            "    var h = {'X-Id-Token': t, 'X-Device-Info':'PC', 'X-Terminal-Info':'PC', 'Accept':'application/json'};\n" +
            "    function fmt(d){var p=function(n){return (n<10?'0':'')+n;};return d.getFullYear()+'-'+p(d.getMonth()+1)+'-'+p(d.getDate());}\n" +
            "    function parseYmd(s){var a=s.split('-');return new Date(+a[0],+a[1]-1,+a[2]);}\n" +
            "    function addDaysStr(s,n){return fmt(new Date(parseYmd(s).getTime()+n*86400000));}\n" +
            "    var now = new Date();\n" +
            "    var todayMidnight = new Date(now.getFullYear(), now.getMonth(), now.getDate());\n" +
            "    var curDow = (todayMidnight.getDay() + 6) % 7;\n" +
            "    var curMon = fmt(new Date(todayMidnight.getTime() - curDow * 86400000));\n" +
            "    var probeMons = [];\n" +
            "    for (var wi = -22; wi <= 17; wi++) probeMons.push(addDaysStr(curMon, wi * 7));\n" +
            "    var out = {token: 'yes', log: [], replay: {}, range: [], errors: [], courseDateCount: 0, weeks: {}};\n" +
            "    var calIds = [];\n" +
            "    var weekMap = {}, curWeekNum = 0;\n" +
            "    var metaRes = await Promise.all([\n" +
            "      fetch('/portal-api/v1/calendar/share/schedule/getWeekOfTeaching?today=' + encodeURIComponent(probeMons.join(',')) + '&random_number=' + Math.floor(Math.random()*900+100), {headers: h, credentials: 'include'}).then(function(r){return r.text();})['catch'](function(){return '';}),\n" +
            "      fetch('/portal-api/v1/calendar/share/schedule/getSection?startDate=' + fmt(now) + '&random_number=' + Math.floor(Math.random()*900+100), {headers: h, credentials: 'include'}).then(function(r){return r.text();})['catch'](function(){return '';}),\n" +
            "      fetch('/portal-api/v1/calendar/share/schedule/getCalendar?random_number=' + Math.floor(Math.random()*900+100), {headers: h, credentials: 'include'}).then(function(r){return r.text();})['catch'](function(){return '';}),\n" +
            "      fetch('/portal-api/v1/calendar/share/schedule/getPersonlCalendar?random_number=' + Math.floor(Math.random()*900+100), {headers: h, credentials: 'include'}).then(function(r){return r.text();})['catch'](function(){return '';})\n" +
            "    ]);\n" +
            "    out.section = metaRes[1] || '';\n" +
            "    for (var ci = 2; ci <= 3; ci++) {\n" +
            "      try {\n" +
            "        var cj = JSON.parse(metaRes[ci] || '{}');\n" +
            "        if (cj && (cj.code === 401 || String(cj.message||'').indexOf('权限') >= 0)) {\n" +
            "          " + bridgeObj + ".donePortal(JSON.stringify({needLogin:true, token:'expired', reason:'meta_auth_expired'}));\n" +
            "          return;\n" +
            "        }\n" +
            "        if (cj && Array.isArray(cj.data)) {\n" +
            "          cj.data.forEach(function(item){\n" +
            "            if (item && item.id && calIds.indexOf(String(item.id)) < 0) calIds.push(String(item.id));\n" +
            "          });\n" +
            "        }\n" +
            "      } catch (e) {}\n" +
            "    }\n" +
            "    var blocks = [], curBlock = [];\n" +
            "    try {\n" +
            "      var wj = JSON.parse(metaRes[0] || '{}');\n" +
            "      var wArr = (wj && wj.code === 0 && wj.data && wj.data.data && wj.data.data.date) || [];\n" +
            "      if (Array.isArray(wArr) && wArr.length === probeMons.length) {\n" +
            "        var prevW = 0, gap = 0;\n" +
            "        for (var idx = 0; idx < probeMons.length; idx++) {\n" +
            "          var nw = parseInt(wArr[idx], 10);\n" +
            "          if (!isNaN(nw) && nw > 0) {\n" +
            "            if (curBlock.length > 0 && (nw <= prevW || gap >= 3)) {\n" +
            "              blocks.push(curBlock);\n" +
            "              curBlock = [];\n" +
            "            }\n" +
            "            curBlock.push({mon: probeMons[idx], w: nw, i: idx});\n" +
            "            prevW = nw;\n" +
            "            gap = 0;\n" +
            "            if (probeMons[idx] === curMon) curWeekNum = nw;\n" +
            "          } else {\n" +
            "            gap++;\n" +
            "          }\n" +
            "        }\n" +
            "        if (curBlock.length > 0) blocks.push(curBlock);\n" +
            "      }\n" +
            "    } catch (e) {}\n" +
            "    var chosen = null;\n" +
            "    for (var bi = 0; bi < blocks.length; bi++) {\n" +
            "      var b = blocks[bi];\n" +
            "      if (curMon >= b[0].mon && curMon <= b[b.length - 1].mon) { chosen = b; break; }\n" +
            "    }\n" +
            "    if (!chosen && blocks.length > 0) {\n" +
            "      var bestDist = 999999;\n" +
            "      for (var bi2 = 0; bi2 < blocks.length; bi2++) {\n" +
            "        var b2 = blocks[bi2];\n" +
            "        var dStart = Math.round((parseYmd(b2[0].mon).getTime() - parseYmd(curMon).getTime()) / 86400000);\n" +
            "        if (dStart > 0 && dStart <= 28) { chosen = b2; break; }\n" +
            "        var dEnd = Math.abs(Math.round((parseYmd(b2[b2.length - 1].mon).getTime() - parseYmd(curMon).getTime()) / 86400000));\n" +
            "        var dist = Math.min(Math.abs(dStart), dEnd);\n" +
            "        if (dist < bestDist) { bestDist = dist; chosen = b2; }\n" +
            "      }\n" +
            "    }\n" +
            "    var chunks = [];\n" +
            "    if (chosen && chosen.length > 0) {\n" +
            "      chosen.forEach(function(x){ weekMap[x.mon] = x.w; });\n" +
            "      for (var k = 0; k < chosen.length; k += 4) {\n" +
            "        var sub = chosen.slice(k, k + 4);\n" +
            "        chunks.push([sub[0].mon, addDaysStr(sub[sub.length - 1].mon, 6)]);\n" +
            "      }\n" +
            "      if (curMon < chosen[0].mon || curMon > chosen[chosen.length - 1].mon) {\n" +
            "        chunks.push([addDaysStr(curMon, -7), addDaysStr(curMon, 20)]);\n" +
            "      }\n" +
            "    } else {\n" +
            "      for (var cw = -16; cw <= 4; cw += 4) {\n" +
            "        chunks.push([addDaysStr(curMon, cw * 7), addDaysStr(curMon, (cw + 4) * 7 - 1)]);\n" +
            "      }\n" +
            "    }\n" +
            "    if (curWeekNum > 0) {\n" +
            "      out.week = JSON.stringify({code:0,message:null,data:{msg:'操作成功',code:0,data:{date:[String(curWeekNum)],semester:''},success:true}});\n" +
            "    } else {\n" +
            "      try {\n" +
            "        var wr0 = await fetch('/portal-api/v1/calendar/share/schedule/getWeekOfTeaching?today=' + fmt(now), {headers: h, credentials: 'include'});\n" +
            "        out.week = await wr0.text();\n" +
            "      } catch (e) {}\n" +
            "    }\n" +
            "    var minSafe = fmt(new Date(todayMidnight.getTime() - 128 * 86400000));\n" +
            "    var maxSafe = fmt(new Date(todayMidnight.getTime() + 128 * 86400000));\n" +
            "    var mergedSchedule = {}, authFail = false, validStarts = [], validEnds = [];\n" +
            "    function mergeJsonData(j) {\n" +
            "      if (!j || j.code !== 0 || !j.data) return 0;\n" +
            "      var added = 0;\n" +
            "      var sch = j.data.schedule || (!Array.isArray(j.data) && typeof j.data === 'object' ? j.data : null);\n" +
            "      if (sch && typeof sch === 'object') {\n" +
            "        Object.keys(sch).forEach(function(dk){\n" +
            "          if (!/^\\d{4}-\\d{2}-\\d{2}$/.test(dk)) return;\n" +
            "          var dayObj = sch[dk];\n" +
            "          var list = (dayObj && Array.isArray(dayObj.calendarList)) ? dayObj.calendarList : (Array.isArray(dayObj) ? dayObj : []);\n" +
            "          if (!list.length) return;\n" +
            "          if (!mergedSchedule[dk]) mergedSchedule[dk] = {calendarList: [], _seen: {}};\n" +
            "          list.forEach(function(ev){\n" +
            "            if (!ev) return;\n" +
            "            var ek = String(ev.id || ev.calendarId || ((ev.title||'') + '|' + (ev.startDateStr||ev.startTime||'')));\n" +
            "            if (!mergedSchedule[dk]._seen[ek]) {\n" +
            "              mergedSchedule[dk]._seen[ek] = 1;\n" +
            "              mergedSchedule[dk].calendarList.push(ev);\n" +
            "              added++;\n" +
            "            }\n" +
            "          });\n" +
            "        });\n" +
            "      }\n" +
            "      return added;\n" +
            "    }\n" +
            "    async function fetchChunk(cs, ce, cid) {\n" +
            "      var q = '/portal-api/v1/calendar/share/schedule/getEvents?startDate=' + cs + '&endDate=' + ce + '&reqType=MonthView'\n" +
            "            + (cid ? ('&calendarId=' + encodeURIComponent(cid)) : '')\n" +
            "            + '&random_number=' + Math.floor(Math.random()*900+100);\n" +
            "      var r = await fetch(q, {headers: h, credentials: 'include'});\n" +
            "      var txt = await r.text();\n" +
            "      var j = null; try { j = JSON.parse(txt); } catch (e) {}\n" +
            "      return {txt: txt, j: j};\n" +
            "    }\n" +
            "    await Promise.all(chunks.map(function(pair){\n" +
            "      return (async function(){\n" +
            "        var cs = pair[0], ce = pair[1];\n" +
            "        try {\n" +
            "          var res = await fetchChunk(cs, ce, '');\n" +
            "          var j = res.j;\n" +
            "          if (j && (j.code === 401 || String(j.message||'').indexOf('权限') >= 0)) { authFail = true; return; }\n" +
            "          if (j && j.code === 0 && j.data) {\n" +
            "            mergeJsonData(j);\n" +
            "            validStarts.push(cs); validEnds.push(ce);\n" +
            "            return;\n" +
            "          }\n" +
            "          var ncs = cs < minSafe ? minSafe : cs;\n" +
            "          var nce = ce > maxSafe ? maxSafe : ce;\n" +
            "          if ((ncs !== cs || nce !== ce) && ncs <= nce) {\n" +
            "            var res2 = await fetchChunk(ncs, nce, '');\n" +
            "            if (res2.j && res2.j.code === 0 && res2.j.data) {\n" +
            "              mergeJsonData(res2.j);\n" +
            "              validStarts.push(ncs); validEnds.push(nce);\n" +
            "            }\n" +
            "          }\n" +
            "        } catch (e) { out.errors.push(cs + '..' + ce + ': ' + e); }\n" +
            "      })();\n" +
            "    }));\n" +
            "    if (authFail && Object.keys(mergedSchedule).length === 0) {\n" +
            "      " + bridgeObj + ".donePortal(JSON.stringify({needLogin:true, token:'expired', reason:'auth_expired'}));\n" +
            "      return;\n" +
            "    }\n" +
            "    if (Object.keys(mergedSchedule).length === 0 && calIds.length > 0) {\n" +
            "      for (var cidIdx = 0; cidIdx < calIds.length; cidIdx++) {\n" +
            "        try {\n" +
            "          var rc = await fetchChunk(addDaysStr(curMon, -14), addDaysStr(curMon, 21), calIds[cidIdx]);\n" +
            "          if (rc.j && rc.j.code === 0 && rc.j.data) mergeJsonData(rc.j);\n" +
            "        } catch (e) {}\n" +
            "      }\n" +
            "    }\n" +
            "    var cleanSchedule = {}, activeDates = Object.keys(mergedSchedule).sort();\n" +
            "    activeDates.forEach(function(dk){ cleanSchedule[dk] = {calendarList: mergedSchedule[dk].calendarList}; });\n" +
            "    out.courseDateCount = activeDates.length;\n" +
            "    if (activeDates.length > 0) {\n" +
            "      out.replay['merged:MonthView'] = JSON.stringify({code:0, message:'SUCCESS', data:{schedule: cleanSchedule}});\n" +
            "      validStarts.sort(); validEnds.sort();\n" +
            "      out.range = [validStarts[0] || activeDates[0], validEnds[validEnds.length - 1] || activeDates[activeDates.length - 1]];\n" +
            "    } else {\n" +
            "      out.replay['merged:MonthView'] = '{\"code\":0,\"message\":\"没有相关数据\",\"data\":null}';\n" +
            "      out.range = chunks.length ? [chunks[0][0], chunks[chunks.length - 1][1]] : [curMon, addDaysStr(curMon, 27)];\n" +
            "    }\n" +
            "    out.weeks = weekMap;\n" +
            "    " + bridgeObj + ".donePortal(JSON.stringify(out));\n" +
            "  } catch (e) {\n" +
            "    " + bridgeObj + ".donePortal(JSON.stringify({fatal: '' + e}));\n" +
            "  }\n" +
            "})();";
    }

    public static String buildExamGrabJs(String bridgeObj, String requestedTerm) {
        return buildJwxtSyncJs(bridgeObj, requestedTerm, false);
    }

    /**
     * 在已登录的强智教务同源上下文中并发拉取：
     * 1) 本学期统考与随堂考试 JSON；
     * 2) 当 includeTimetable=true 时，同批次并发拉取 /jsxsd/xskb/xskb_list.do?viweType=0 全学期原生课表 HTML
     *    以及第 1 周周历 mainV_index_loadkb.htmlx（用于精确推导第 1~20 周周一日期）。
     */
    public static String buildJwxtSyncJs(String bridgeObj, String requestedTerm, boolean includeTimetable) {
        String qTerm = JSONObject.quote(requestedTerm == null ? "" : requestedTerm.trim());
        String wantKb = includeTimetable ? "true" : "false";
        return "(async function(){\n" +
            "  try {\n" +
            "    var reqTerm = " + qTerm + ";\n" +
            "    var wantKb = " + wantKb + ";\n" +
            "    async function fetchTxt(u, opts, ms) {\n" +
            "      var ctrl = (typeof AbortController !== 'undefined') ? new AbortController() : null;\n" +
            "      var tid = ctrl ? setTimeout(function(){ try{ctrl.abort();}catch(e){} }, ms || 6500) : null;\n" +
            "      try {\n" +
            "        var o = Object.assign({credentials: 'include'}, opts || {});\n" +
            "        if (ctrl) o.signal = ctrl.signal;\n" +
            "        var r = await fetch(u, o);\n" +
            "        return { url: r.url || '', status: r.status || 0, text: await r.text() };\n" +
            "      } finally { if (tid) clearTimeout(tid); }\n" +
            "    }\n" +
            "    function calcTerm() {\n" +
            "      var d = new Date(), y = d.getFullYear(), m = d.getMonth() + 1;\n" +
            "      if (m >= 8) return y + '-' + (y + 1) + '-1';\n" +
            "      if (m === 1) return (y - 1) + '-' + y + '-1';\n" +
            "      return (y - 1) + '-' + y + '-2';\n" +
            "    }\n" +
            "    var detected = '';\n" +
            "    try {\n" +
            "      var bt = (document.body && document.body.innerText) || '';\n" +
            "      var bm = /(20\\d{2}-20\\d{2}-[12])/.exec(bt);\n" +
            "      if (bm) detected = bm[1];\n" +
            "    } catch (e) {}\n" +
            "    var terms = [], seen = {};\n" +
            "    function addTerm(t) { if (t && /^20\\d{2}-20\\d{2}-[12]$/.test(t) && !seen[t]) { seen[t] = 1; terms.push(t); } }\n" +
            "    try {\n" +
            "      var qr = await fetchTxt('/jsxsd/xsks/xsksap_query', null, 5500);\n" +
            "      if (qr.url && (qr.url.indexOf('/cas/login') >= 0 || qr.url.indexOf('/auth/login') >= 0)) {\n" +
            "        " + bridgeObj + ".doneJwxt(JSON.stringify({needLogin:true, reason:'query_redirect_cas'}));\n" +
            "        return;\n" +
            "      }\n" +
            "      var qhtml = qr.text || '';\n" +
            "      if (qhtml.indexOf('xsksap') < 0 && (qhtml.indexOf('账号密码登录') >= 0 || qhtml.indexOf('LoginToXk') >= 0 || qhtml.indexOf('请先登录系统') >= 0)) {\n" +
            "        " + bridgeObj + ".doneJwxt(JSON.stringify({needLogin:true, reason:'query_login_html'}));\n" +
            "        return;\n" +
            "      }\n" +
            "      var sm = /<option[^>]*selected[^>]*value=[\"'](20\\d{2}-20\\d{2}-[12])[\"']/i.exec(qhtml)\n" +
            "            || /<option[^>]*value=[\"'](20\\d{2}-20\\d{2}-[12])[\"'][^>]*selected/i.exec(qhtml)\n" +
            "            || /value=[\"'](20\\d{2}-20\\d{2}-[12])[\"']/i.exec(qhtml);\n" +
            "      if (sm && sm[1]) detected = sm[1];\n" +
            "    } catch (e) {}\n" +
            "    if (!detected) detected = calcTerm();\n" +
            "    var term = reqTerm || detected;\n" +
            "    addTerm(term);\n" +
            "    addTerm(detected);\n" +
            "    var u1 = '/jsxsd/xsks/xsksap_list?pageNum=1&pageSize=100&xnxqid=' + encodeURIComponent(term) + '&xqlb=';\n" +
            "    var u2 = '/jsxsd/xsks/xsstk_list?pageNum=1&pageSize=100&xnxqid=' + encodeURIComponent(term) + '&kslb=';\n" +
            "    var tasks = [\n" +
            "      fetchTxt(u1, {headers: {'X-Requested-With': 'XMLHttpRequest'}}, 6500).then(function(r){ return r.text; })['catch'](function(){ return ''; }),\n" +
            "      fetchTxt(u2, {headers: {'X-Requested-With': 'XMLHttpRequest'}}, 5500).then(function(r){ return r.text; })['catch'](function(){ return '{}'; })\n" +
            "    ];\n" +
            "    if (wantKb) {\n" +
            "      tasks.push(fetchTxt('/jsxsd/xskb/xskb_list.do?viweType=0', null, 7000).then(function(r){ return r.text; })['catch'](function(){ return ''; }));\n" +
            "      tasks.push(fetchTxt('/jsxsd/framework/mainV_index_loadkb.htmlx?zc=1&xnxq01id=' + encodeURIComponent(detected) + '&xswk=false', null, 5000).then(function(r){ return r.text; })['catch'](function(){ return ''; }));\n" +
            "    }\n" +
            "    var resArr = await Promise.all(tasks);\n" +
            "    var t1 = (resArr[0] || '').trim(), t2 = (resArr[1] || '').trim();\n" +
            "    var kbHtml = wantKb ? (resArr[2] || '') : '';\n" +
            "    var kbWeek1Html = wantKb ? (resArr[3] || '') : '';\n" +
            "    var kbCurZc = 0, kbMaxWeek = 20;\n" +
            "    if ((!t1 || t1.charAt(0) === '<') && (!kbHtml || (kbHtml.indexOf('qz-weeklyTable') < 0 && kbHtml.indexOf('kbcontent') < 0))) {\n" +
            "      " + bridgeObj + ".doneJwxt(JSON.stringify({needLogin:true, reason:'list_not_json'}));\n" +
            "      return;\n" +
            "    }\n" +
            "    var j1 = {}; try { if (t1 && t1.charAt(0) === '{') j1 = JSON.parse(t1); } catch (e) {}\n" +
            "    var j2 = {}; try { if (t2 && t2.charAt(0) === '{') j2 = JSON.parse(t2); } catch (e) {}\n" +
            "    " + bridgeObj + ".doneJwxt(JSON.stringify({\n" +
            "      ok: true,\n" +
            "      term: term,\n" +
            "      activeTerm: detected,\n" +
            "      terms: terms.slice(0, 10),\n" +
            "      unified: (j1 && Array.isArray(j1.data)) ? j1.data : [],\n" +
            "      inclass: (j2 && Array.isArray(j2.data)) ? j2.data : [],\n" +
            "      kbHtml: kbHtml,\n" +
            "      kbWeek1Html: kbWeek1Html,\n" +
            "      kbCurZc: kbCurZc,\n" +
            "      kbMaxWeek: kbMaxWeek\n" +
            "    }));\n" +
            "  } catch (e) {\n" +
            "    " + bridgeObj + ".doneJwxt(JSON.stringify({fatal: '' + e}));\n" +
            "  }\n" +
            "})();";
    }
}
