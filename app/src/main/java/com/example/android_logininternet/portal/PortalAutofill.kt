package com.example.android_logininternet.portal

import java.net.URI

/**
 * 注入到认证页的自动填充脚本。
 *
 * 选择器来自真机 outerHTML：
 *  - 账号 input#nameInput
 *  - 密码 input[type=password]（没有 id）
 *  - 协议 input.ant-checkbox-input（默认未勾选）
 *  - 登录 button#submitBtn（Angular 校验通过前带 disabled 类）
 *
 * 坑：页面是 Angular 写的 SPA，onPageFinished 时表单往往还没渲染出来，
 * 所以脚本自己轮询等表单（最多 25 秒），而不是靠注入时机。
 * 脚本可以重复注入：用 window.__xtuRunning / window.__xtuDone 两个标记保证只填一次、只点一次。
 */
object PortalAutofill {
    private const val HOST = "zz.xtu.edu.cn"

    internal fun isTrustedPage(url: String?): Boolean {
        if (url == null) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            (uri.rawAuthority.equals(HOST, ignoreCase = true) ||
                uri.rawAuthority.equals("$HOST:443", ignoreCase = true))
    }

    /** 用账密生成注入脚本，字符串按 JSON 规则转义。 */
    fun script(account: String, password: String, token: Int): String =
        SCRIPT
            .replace("__ACCOUNT__", escape(account))
            .replace("__PASSWORD__", escape(password))
            .replace("__TOKEN__", token.toString())

    /**
     * 只做"断网文案检查"的轻量脚本。
     *
     * 每次页面加载都会注入，与账密、自动填充进度无关 —— 页面刷新后 window 上的标记全部丢失，
     * 自动填充脚本可能因为守卫提前 return，靠这个脚本兜住"不在认证时段内"的识别。
     */
    fun offHoursScript(): String = OFF_HOURS_SCRIPT

    /**
     * 只做"登录成功文案检查"的轻量脚本。
     *
     * 认证页跳转/重渲染都要时间，成功文案往往比 URL 变化晚出现，
     * 所以这个脚本由 WebView 定时反复注入（脚本内部有去重标记，重复注入无副作用）。
     */
    fun successScript(): String = SUCCESS_SCRIPT

    /** 认证成功页上的标志性文案。 */
    const val SUCCESS_MARK = "您已成功连接网络"

    private fun escape(raw: String): String {
        val sb = StringBuilder(raw.length + 8)
        for (c in raw) {
            when (c) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\u2028' -> sb.append("\\u2028")
                '\u2029' -> sb.append("\\u2029")
                '<' -> sb.append("\\u003c")
                '>' -> sb.append("\\u003e")
                '&' -> sb.append("\\u0026")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private const val OFF_HOURS_SCRIPT = """
(function () {
  var MARK = "不在认证时段内";

  function check() {
    var list = [document];
    try {
      var fs = document.querySelectorAll("iframe");
      for (var i = 0; i < fs.length; i++) {
        try { var d = fs[i].contentDocument; if (d) list.push(d); } catch (e) {}
      }
    } catch (e) {}
    for (var j = 0; j < list.length; j++) {
      var t = ((list[j].body && list[j].body.innerText) || "").replace(/\s+/g, " ").trim();
      if (t.indexOf(MARK) >= 0) {
        try {
          if (window.XtuBridge) { window.XtuBridge.report("offHours", t.slice(0, 120)); }
        } catch (e) {}
        return true;
      }
    }
    return false;
  }

  if (check()) return;
  // 文案可能是后渲染的，接下来 20 秒每 0.5 秒再看一次
  var n = 0;
  var timer = setInterval(function () {
    n++;
    if (check() || n >= 40) { clearInterval(timer); }
  }, 500);
})();
""";

    private const val SUCCESS_SCRIPT = """
(function () {
  var MARK = "您已成功连接网络";
  if (window.__xtuSuccFound) return;

  function docs() {
    var list = [document];
    try {
      var fs = document.querySelectorAll("iframe");
      for (var i = 0; i < fs.length; i++) {
        try { var d = fs[i].contentDocument; if (d) list.push(d); } catch (e) {}
      }
    } catch (e) {}
    return list;
  }

  // 成功判据只有一条：页面文字里出现 MARK。不看 URL、不看重定向。
  function check() {
    var ds = docs();
    for (var i = 0; i < ds.length; i++) {
      var t = ((ds[i].body && ds[i].body.innerText) || "").replace(/\s+/g, " ").trim();
      if (t.indexOf(MARK) >= 0) {
        window.__xtuSuccFound = true;
        try {
          if (window.XtuBridge) { window.XtuBridge.report("success", t.slice(0, 120)); }
        } catch (e) {}
        return true;
      }
    }
    return false;
  }

  if (check()) return;
  if (window.__xtuSuccTimer) return;  // 已经有一个轮询在跑，不必再开
  var n = 0;
  window.__xtuSuccTimer = setInterval(function () {
    n++;
    var hit = check();
    if (hit || n >= 240) { clearInterval(window.__xtuSuccTimer); window.__xtuSuccTimer = null; }
  }, 500);
})();
""";

    private const val SCRIPT = """
(function () {
  // evaluateJavascript 排队期间可能已发生导航，必须在实际执行的文档里再次检查。
  var trustedOrigin = "https://$HOST";
  if (location.protocol !== "https:" || location.origin !== trustedOrigin ||
      location.username || location.password) return;

  function trustedTarget(el) {
    if (!el) return true;
    try {
      var doc = el.ownerDocument;
      if (doc.location.protocol !== "https:" || doc.location.origin !== trustedOrigin) return false;
      var form = el.tagName === "FORM" ? el : el.form;
      var action = el.getAttribute("formaction");
      if (action === null && form) action = form.getAttribute("action");
      var target = new URL(action || doc.location.href, doc.baseURI);
      return target.protocol === "https:" && target.origin === trustedOrigin &&
        !target.username && !target.password;
    } catch (e) { return false; }
  }

  function skipUnsafeForm() {
    window.__xtuRunning = false;
    report("skip", "非可信认证表单");
  }

  var ACCOUNT = "__ACCOUNT__";
  var PASSWORD = "__PASSWORD__";
  var TOKEN = "__TOKEN__";

  function report(status, detail) {
    try { if (window.XtuBridge) { window.XtuBridge.report(status, detail || ""); } } catch (e) {}
  }

  var OFF_HOURS_MARK = "不在认证时段内";

  /** 在所有能访问的 document 里找断网文案，命中返回一行上下文，否则 null。 */
  function checkOffHours() {
    var list = [document];
    try {
      var fs = document.querySelectorAll("iframe");
      for (var i = 0; i < fs.length; i++) {
        try { var d = fs[i].contentDocument; if (d) list.push(d); } catch (e) {}
      }
    } catch (e) {}
    for (var j = 0; j < list.length; j++) {
      var t = ((list[j].body && list[j].body.innerText) || "").replace(/\s+/g, " ").trim();
      if (t.indexOf(OFF_HOURS_MARK) >= 0) return t.slice(0, 120);
    }
    return null;
  }

  // 断网判断必须放在"只填一次"的守卫之前：页面刷新后重新注入时，
  // 若守卫先 return，断网提示页就永远识别不到。
  var earlyOff = checkOffHours();
  if (earlyOff) {
    report("offHours", earlyOff);
    window.__xtuDone = true;
    return;
  }

  // 弹窗可能出现在填表前或提交后，独立检查并限制对同一按钮的点击频率。
  if (window.__xtuAgreementUrl !== location.href) {
    var agreementUrl = location.href;
    window.__xtuAgreementUrl = agreementUrl;
    clearInterval(window.__xtuAgreementTimer);
    var agreementClicks = new WeakMap();
    acceptAgreementDialog();
    var agreementDeadline = Date.now() + 45000;
    window.__xtuAgreementTimer = setInterval(function () {
      if (location.href !== agreementUrl || Date.now() >= agreementDeadline || checkOffHours()) {
        clearInterval(window.__xtuAgreementTimer);
        window.__xtuAgreementTimer = null;
        return;
      }
      acceptAgreementDialog();
    }, 500);
  }

  // 页内路由/整页跳转都可能换掉 DOM：URL 变了就重新武装守卫，
  // 保证每个打开的页面都能重新走一遍填表。
  try {
    if (window.__xtuScriptUrl !== location.href) {
      window.__xtuScriptUrl = location.href;
      window.__xtuDone = false;
      window.__xtuRunning = false;
    }
  } catch (e) {}
  // 上一轮卡住（页面一直没出表单）也要能再来
  if (window.__xtuRunning && (Date.now() - (window.__xtuRunStart || 0) > 45000)) {
    window.__xtuRunning = false;
  }
  if (window.__xtuDone) { report("inject", "skip#" + TOKEN + " done"); return; }
  if (window.__xtuRunning) { report("inject", "skip#" + TOKEN + " running"); return; }
  window.__xtuRunning = true;
  window.__xtuRunStart = Date.now();

  var frames = document.querySelectorAll("iframe");
  var reachable = 0;
  for (var fi = 0; fi < frames.length; fi++) {
    try { if (frames[fi].contentDocument) reachable++; } catch (e) {}
  }
  report("inject", "start#" + TOKEN +
    " title=" + (document.title || "") +
    " inputs=" + document.querySelectorAll("input").length +
    " iframes=" + frames.length + "/reachable=" + reachable +
    " url=" + location.href.slice(0, 80));

  function docs() {
    var list = [document];
    var live = [];
    try { live = document.querySelectorAll("iframe"); } catch (e) {}
    for (var i = 0; i < live.length; i++) {
      try { var d = live[i].contentDocument; if (d) list.push(d); } catch (e) {}
    }
    return list;
  }

  function findInDocs(sel) {
    var ds = docs();
    for (var i = 0; i < ds.length; i++) {
      var el = ds[i].querySelector(sel);
      if (el) return el;
    }
    return null;
  }

  function setValue(el, value) {
    var proto = Object.getPrototypeOf(el);
    var desc = Object.getOwnPropertyDescriptor(proto, "value");
    if (desc && desc.set) { desc.set.call(el, value); } else { el.value = value; }
    el.dispatchEvent(new Event("input", { bubbles: true }));
    el.dispatchEvent(new Event("change", { bubbles: true }));
    el.dispatchEvent(new Event("keyup", { bubbles: true }));
    el.dispatchEvent(new Event("blur", { bubbles: true }));
  }

  function submit() {
    var btn = findInDocs("#submitBtn") || findInDocs("button[type=submit]");
    if (!btn) {
      var form = findInDocs("#normalLoginForm");
      if (!trustedTarget(form)) return skipUnsafeForm();
      report("submitViaForm", "no button, form=" + (!!form));
      window.__xtuDone = true;
      if (form) { try { form.requestSubmit ? form.requestSubmit() : form.submit(); } catch (e) { report("error", "form submit: " + e); } }
      return;
    }
    var n = 0;
    var timer = setInterval(function () {
      n++;
      if (!trustedTarget(btn)) {
        clearInterval(timer);
        return skipUnsafeForm();
      }
      var disabled = btn.disabled || btn.classList.contains("disabled") || btn.classList.contains("ant-btn-disabled");
      if (!disabled) {
        clearInterval(timer);
        window.__xtuDone = true;
        report("submitted", "clicked after " + (n * 250) + "ms");
        btn.click();
      } else if (n >= 24) {
        clearInterval(timer);
        window.__xtuDone = true;
        report("submitFallback", "button disabled after " + (n * 250) + "ms");
        var form2 = findInDocs("#normalLoginForm");
        if (!trustedTarget(form2)) return skipUnsafeForm();
        if (form2) { try { form2.requestSubmit ? form2.requestSubmit() : form2.submit(); } catch (e) { report("error", "fallback submit: " + e); } }
      }
    }, 250);
  }

  /**
   * 勾选协议框。
   *
   * 坑：直接对 input.click() 有时不会让 Angular 的表单模型生效（页面照旧认为没勾），
   * 于是点登录后门户会弹出《用户协议》详情框 —— 看起来就像"点偏了"。
   * 所以逐级尝试 input → .ant-checkbox → label，每一步回读 checked。
   */
  function ensureChecked(box) {
    if (box.checked) { report("agreementChecked", "already checked"); return; }
    box.click();
    if (box.checked) { report("agreementChecked", "input.click -> checked"); return; }
    var label = box.closest ? box.closest("label") : null;
    var inner = label ? label.querySelector(".ant-checkbox") : null;
    if (inner) {
      inner.click();
      if (box.checked) { report("agreementChecked", "ant-checkbox.click -> checked"); return; }
    }
    if (label) {
      label.click();
      if (box.checked) { report("agreementChecked", "label.click -> checked"); return; }
      var aria = label.getAttribute("aria-checked") || "";
      report("agreementChecked", "点击后仍未勾选 aria=" + aria + " cls=" + label.className);
    } else {
      report("agreementChecked", "input 无 label，checked=" + box.checked);
    }
  }

  /** 在可信页面的弹窗中寻找可见、可用的同意按钮。 */
  function acceptAgreementDialog() {
    var ds = docs();
    for (var i = 0; i < ds.length; i++) {
      var dialogs = ds[i].querySelectorAll(
        ".ant-modal-wrap, .ant-modal, .ant-dialog, .van-dialog, [role=dialog], dialog[open]"
      );
      for (var j = 0; j < dialogs.length; j++) {
        var buttons = dialogs[j].querySelectorAll("button, a.ant-btn, [role=button], input[type=button]");
        for (var k = 0; k < buttons.length; k++) {
          var button = buttons[k];
          var text = (button.innerText || button.value || "").replace(/\s+/g, "").trim();
          if (!/^(同意|我同意|同意协议|同意并继续|同意并登录|同意并连接)$/.test(text)) continue;
          if (!button.getClientRects().length ||
              ds[i].defaultView.getComputedStyle(button).visibility !== "visible" ||
              button.disabled || button.getAttribute("aria-disabled") === "true" ||
              button.classList.contains("ant-btn-disabled") || button.classList.contains("disabled") ||
              !trustedTarget(button)) continue;
          var href = button.getAttribute("href");
          if (href && href !== "javascript:void(0)" && !href.startsWith("#")) {
            try { if (new URL(href, ds[i].baseURI).origin !== trustedOrigin) continue; }
            catch (e) { continue; }
          }
          var lastClick = agreementClicks.get(button);
          if (lastClick !== undefined && Date.now() - lastClick < 1200) continue;
          agreementClicks.set(button, Date.now());
          if (lastClick === undefined) report("dialogClick", text);
          button.click();
          return true;
        }
      }
    }
    return false;
  }

  var waited = 0;
  function tick() {
    // 每轮先看页面有没有变成"不在认证时段内"
    var off = checkOffHours();
    if (off) {
      window.__xtuDone = true;
      window.__xtuRunning = false;
      report("offHours", off);
      return;
    }
    var user = findInDocs("input#nameInput") || findInDocs("input[name=username]");
    var pass = findInDocs("input[type=password]");
    if (!user || !pass) {
      waited += 300;
      if (waited <= 30000) {
        setTimeout(tick, 300);
      } else {
        window.__xtuRunning = false;
        report("noForm", "30s 后仍没表单 title=" + (document.title || "") +
          " inputs=" + document.querySelectorAll("input").length +
          " iframes=" + frames.length +
          " bodyLen=" + (document.body ? document.body.innerHTML.length : -1));
      }
      return;
    }

    var button = findInDocs("#submitBtn") || findInDocs("button[type=submit]");
    if (!trustedTarget(user) || !trustedTarget(pass) || !trustedTarget(button)) return skipUnsafeForm();
    var changed = false;
    if (user.value !== ACCOUNT) { setValue(user, ACCOUNT); changed = true; }
    if (pass.value !== PASSWORD) { setValue(pass, PASSWORD); changed = true; }
    report("filled", "waited=" + waited + "ms changed=" + changed + " userLen=" + (user.value || "").length + " pwdLen=" + (pass.value || "").length);

    var box = findInDocs("input.ant-checkbox-input[type=checkbox]") ||
              findInDocs("input.ant-checkbox-input");
    if (box) {
      ensureChecked(box);
    } else {
      report("agreementMissing", "checkbox not found");
    }

    setTimeout(submit, 600);
  }

  tick();
})();
""";
}
