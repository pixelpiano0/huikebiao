package cn.dsh.kebiao;

import org.json.JSONObject;

/** 门户课表抓取、教学周查询与强智教务考试安排抓取脚本（供交互式登录页与后台静默刷新共用） */
public final class PortalScripts {

    /** 校内外通用的 WebVPN 导航首页与教务系统单点登录（SSO）入口 */
    public static final String WEBVPN_HOME = "https://webvpn.csuft.edu.cn/site-nav/home";
    public static final String WEBVPN_JWXT_SSO = "https://http-jwxt-csuft-edu-cn-80.webvpn.csuft.edu.cn/jsxsd/sso.jsp";
    public static final String DIRECT_JWXT_SSO = "http://jwxt.csuft.edu.cn/jsxsd/sso.jsp";

    private PortalScripts() {}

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
            "      " + bridgeObj + ".done(JSON.stringify({needLogin:true, token:'no', reason:'no_token'}));\n" +
            "      return;\n" +
            "    }\n" +
            "    var h = {'X-Id-Token': t, 'X-Device-Info':'PC', 'X-Terminal-Info':'PC', 'Accept':'application/json'};\n" +
            "    function fmt(d){var p=function(n){return (n<10?'0':'')+n;};return d.getFullYear()+'-'+p(d.getMonth()+1)+'-'+p(d.getDate());}\n" +
            "    var now = new Date();\n" +
            "    var s1 = fmt(new Date(now.getTime() - 84*86400000));\n" +
            "    var s2 = fmt(new Date(now.getTime() + 140*86400000));\n" +
            "    var out = {token: 'yes', log: [], replay: {}, range: [s1, s2], errors: []};\n" +
            "    var types = ['WeekView', 'MonthView', 'ListView', ''];\n" +
            "    var got = false, authFail = false;\n" +
            "    for (var i = 0; i < types.length && !got; i++) {\n" +
            "      var q = '/portal-api/v1/calendar/share/schedule/getEvents?startDate=' + s1 + '&endDate=' + s2 + '&reqType=' + types[i] + '&calendarId=';\n" +
            "      try {\n" +
            "        var r = await fetch(q, {headers: h, credentials: 'include'});\n" +
            "        var txt = await r.text();\n" +
            "        out.replay['range:' + types[i]] = txt;\n" +
            "        var j = null; try { j = JSON.parse(txt); } catch (e) {}\n" +
            "        if (j && j.code === 0 && j.data) { got = true; }\n" +
            "        else if (j && (j.code === 401 || String(j.message||'').indexOf('权限') >= 0)) { authFail = true; break; }\n" +
            "      } catch (e) { out.errors.push(types[i] + ': ' + e); }\n" +
            "    }\n" +
            "    if (authFail && !got) {\n" +
            "      " + bridgeObj + ".done(JSON.stringify({needLogin:true, token:'expired', reason:'auth_expired'}));\n" +
            "      return;\n" +
            "    }\n" +
            "    await Promise.all([\n" +
            "      (async function(){\n" +
            "        try {\n" +
            "          var wr = await fetch('/portal-api/v1/calendar/share/schedule/getWeekOfTeaching?today=' + fmt(now), {headers: h, credentials: 'include'});\n" +
            "          out.week = await wr.text();\n" +
            "        } catch (e) { out.weekErr = '' + e; }\n" +
            "      })(),\n" +
            "      (async function(){\n" +
            "        try {\n" +
            "          var sr = await fetch('/portal-api/v1/calendar/share/schedule/getSection', {headers: h, credentials: 'include'});\n" +
            "          out.section = await sr.text();\n" +
            "        } catch (e) {}\n" +
            "      })()\n" +
            "    ]);\n" +
            "    var md = {};\n" +
            "    try {\n" +
            "      var reD = /\"startDateStr\"\\s*:\\s*\"(\\d{4}-\\d{2}-\\d{2})/g;\n" +
            "      Object.keys(out.replay).forEach(function(k){\n" +
            "        var txt = out.replay[k] || '', m;\n" +
            "        while ((m = reD.exec(txt))) md[m[1]] = 1;\n" +
            "      });\n" +
            "    } catch (e) {}\n" +
            "    var mons = {}, mkeys = Object.keys(md).sort();\n" +
            "    for (var mi = 0; mi < mkeys.length; mi++) {\n" +
            "      var dd = new Date(mkeys[mi] + 'T00:00:00');\n" +
            "      var dow = (dd.getDay() + 6) % 7;\n" +
            "      mons[fmt(new Date(dd.getTime() - dow * 86400000))] = 1;\n" +
            "    }\n" +
            "    var mlist = Object.keys(mons).sort().slice(0, 40), weekMap = {}, cursor = 0;\n" +
            "    async function worker() {\n" +
            "      while (cursor < mlist.length) {\n" +
            "        var idx = cursor++;\n" +
            "        var monDay = mlist[idx];\n" +
            "        try {\n" +
            "          var wr2 = await fetch('/portal-api/v1/calendar/share/schedule/getWeekOfTeaching?today=' + monDay, {headers: h, credentials: 'include'});\n" +
            "          var jw = await wr2.json();\n" +
            "          var aw = jw && jw.code === 0 && jw.data && jw.data.data && jw.data.data.date;\n" +
            "          if (aw && aw.length) { var nw = parseInt(aw[0], 10); if (nw > 0) weekMap[monDay] = nw; }\n" +
            "        } catch (e) {}\n" +
            "      }\n" +
            "    }\n" +
            "    var pool = [];\n" +
            "    for (var p = 0; p < 6 && p < mlist.length; p++) pool.push(worker());\n" +
            "    await Promise.all(pool);\n" +
            "    out.weeks = weekMap;\n" +
            "    var L = (window.__apiLog || []), keep = [];\n" +
            "    for (var k = 0; k < L.length && keep.length < 6; k++) {\n" +
            "      if (L[k] && L[k].b && L[k].b.length < 200000) keep.push(L[k]);\n" +
            "    }\n" +
            "    out.log = keep;\n" +
            "    " + bridgeObj + ".done(JSON.stringify(out));\n" +
            "  } catch (e) {\n" +
            "    " + bridgeObj + ".done(JSON.stringify({fatal: '' + e}));\n" +
            "  }\n" +
            "})();";
    }

    /**
     * 在已登录的强智教务系统同源上下文（WebVPN 或校内直连 /jsxsd/）中抓取考试安排与随堂考试 JSON：
     * - 自动从 xsMainV.htmlx 顶栏或 /jsxsd/xsks/xsksap_query 识别当前默认学年学期及可选学期列表；
     * - 并发请求 /jsxsd/xsks/xsksap_list（统考/期末安排）与 /jsxsd/xsks/xsstk_list（随堂考试）。
     */
    public static String buildExamGrabJs(String bridgeObj, String requestedTerm) {
        String qTerm = JSONObject.quote(requestedTerm == null ? "" : requestedTerm.trim());
        return "(async function(){\n" +
            "  try {\n" +
            "    var reqTerm = " + qTerm + ";\n" +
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
            "      var qr = await fetch('/jsxsd/xsks/xsksap_query', {credentials: 'include'});\n" +
            "      if (qr.url && (qr.url.indexOf('/cas/login') >= 0 || qr.url.indexOf('/auth/login') >= 0)) {\n" +
            "        " + bridgeObj + ".done(JSON.stringify({needLogin:true, reason:'query_redirect_cas'}));\n" +
            "        return;\n" +
            "      }\n" +
            "      var qhtml = await qr.text();\n" +
            "      if (qhtml.indexOf('xsksap') < 0 && (qhtml.indexOf('账号密码登录') >= 0 || qhtml.indexOf('LoginToXk') >= 0)) {\n" +
            "        " + bridgeObj + ".done(JSON.stringify({needLogin:true, reason:'query_login_html'}));\n" +
            "        return;\n" +
            "      }\n" +
            "      var sm = /<option[^>]*selected[^>]*value=[\"'](20\\d{2}-20\\d{2}-[12])[\"']/i.exec(qhtml)\n" +
            "            || /<option[^>]*value=[\"'](20\\d{2}-20\\d{2}-[12])[\"'][^>]*selected/i.exec(qhtml)\n" +
            "            || /value=[\"'](20\\d{2}-20\\d{2}-[12])[\"']/i.exec(qhtml);\n" +
            "      if (sm && sm[1]) detected = sm[1];\n" +
            "      var reAll = /(20\\d{2}-20\\d{2}-[12])/g, am;\n" +
            "      while ((am = reAll.exec(qhtml))) addTerm(am[1]);\n" +
            "    } catch (e) {}\n" +
            "    if (!detected) detected = calcTerm();\n" +
            "    addTerm(detected);\n" +
            "    var baseY = parseInt(detected.slice(0, 4), 10) || new Date().getFullYear();\n" +
            "    for (var dy = 0; dy >= -3; dy--) {\n" +
            "      var y0 = baseY + dy;\n" +
            "      addTerm(y0 + '-' + (y0 + 1) + '-2');\n" +
            "      addTerm(y0 + '-' + (y0 + 1) + '-1');\n" +
            "    }\n" +
            "    terms.sort().reverse();\n" +
            "    var term = reqTerm || detected;\n" +
            "    addTerm(term);\n" +
            "    var u1 = '/jsxsd/xsks/xsksap_list?pageNum=1&pageSize=100&xnxqid=' + encodeURIComponent(term) + '&xqlb=';\n" +
            "    var u2 = '/jsxsd/xsks/xsstk_list?pageNum=1&pageSize=100&xnxqid=' + encodeURIComponent(term) + '&kslb=';\n" +
            "    var resArr = await Promise.all([\n" +
            "      fetch(u1, {credentials: 'include', headers: {'X-Requested-With': 'XMLHttpRequest'}}).then(function(r){ return r.text(); }),\n" +
            "      fetch(u2, {credentials: 'include', headers: {'X-Requested-With': 'XMLHttpRequest'}}).then(function(r){ return r.text(); })['catch'](function(){ return '{}'; })\n" +
            "    ]);\n" +
            "    var t1 = (resArr[0] || '').trim(), t2 = (resArr[1] || '').trim();\n" +
            "    if (!t1 || t1.charAt(0) === '<') {\n" +
            "      " + bridgeObj + ".done(JSON.stringify({needLogin:true, reason:'list_not_json'}));\n" +
            "      return;\n" +
            "    }\n" +
            "    var j1 = JSON.parse(t1);\n" +
            "    var j2 = {}; try { if (t2 && t2.charAt(0) === '{') j2 = JSON.parse(t2); } catch (e) {}\n" +
            "    if (j1 && j1.code !== undefined && j1.code !== 0) {\n" +
            "      " + bridgeObj + ".done(JSON.stringify({fatal: j1.msg || ('教务接口返回 code=' + j1.code)}));\n" +
            "      return;\n" +
            "    }\n" +
            "    " + bridgeObj + ".done(JSON.stringify({\n" +
            "      ok: true,\n" +
            "      term: term,\n" +
            "      activeTerm: detected,\n" +
            "      terms: terms.slice(0, 10),\n" +
            "      unified: (j1 && Array.isArray(j1.data)) ? j1.data : [],\n" +
            "      inclass: (j2 && Array.isArray(j2.data)) ? j2.data : []\n" +
            "    }));\n" +
            "  } catch (e) {\n" +
            "    " + bridgeObj + ".done(JSON.stringify({fatal: '' + e}));\n" +
            "  }\n" +
            "})();";
    }
}
