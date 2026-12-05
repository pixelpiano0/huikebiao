package cn.dsh.kebiao;

/** 门户课表抓取与并发教学周查询脚本（供交互式登录页与后台静默刷新共用） */
public final class PortalScripts {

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
}

