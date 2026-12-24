// 由 web/build.py 從 web/test.html 產生，不要直接改這個檔
#pragma once

static const char TEST_PAGE[] =
R"PAGE(<!DOCTYPE html>
<html lang="zh-Hant">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>觸見 測試</title>
<style>
  :root { --bg:#f5f6f4; --card:#fff; --ink:#1d2421; --mute:#5c6661; --line:#d5dbd6; --acc:#0b6e5f; --ok:#1c7c3c; --bad:#b3261e; --wait:#8a5a00; color-scheme:light dark; }
  @media (prefers-color-scheme:dark) { :root { --bg:#141816; --card:#1d2320; --ink:#e7ece9; --mute:#a3ada8; --line:#38413c; --acc:#5cc9b5; --ok:#6fcf8a; --bad:#ff8a80; --wait:#e8b85a; } }
  * { box-sizing:border-box; }
  body { margin:0; background:var(--bg); color:var(--ink); font:16px/1.5 "Noto Sans TC","Microsoft JhengHei",sans-serif; padding:env(safe-area-inset-top) 0 calc(84px + env(safe-area-inset-bottom)); }
  header, main { max-width:1080px; margin:auto; padding:12px 14px; }
  main { display:grid; gap:12px; grid-template-columns:repeat(auto-fit,minmax(min(100%,340px),1fr)); align-items:start; padding-top:0; }
  h1 { font-size:20px; margin:0; } h2 { font-size:17px; margin:0 0 8px; }
  p { margin:6px 0; } .mute { color:var(--mute); font-size:14px; }
  section { background:var(--card); border:1px solid var(--line); border-radius:12px; padding:14px; min-width:0; }
  button, select, input { font:inherit; color:inherit; min-height:44px; border:1px solid var(--line); border-radius:9px; background:transparent; padding:6px 14px; }
  button { cursor:pointer; touch-action:manipulation; }
  button:disabled { opacity:.45; }
  button.main { background:var(--acc); border-color:var(--acc); color:var(--card); font-weight:700; }
  button[aria-pressed=true] { border-color:var(--acc); color:var(--acc); font-weight:700; }
  :focus-visible { outline:2px solid var(--acc); outline-offset:2px; }
  input[type=range] { width:100%; padding:0; border:0; accent-color:var(--acc); }
  .bar { display:flex; flex-wrap:wrap; gap:8px; align-items:center; margin:8px 0; }
  .item { border-top:1px solid var(--line); padding:9px 0; display:grid; grid-template-columns:1fr auto; gap:2px 10px; align-items:center; }
  .item p { grid-column:1/-1; margin:0; overflow-wrap:anywhere; }
  .item .bar { grid-column:1/-1; margin:4px 0 0; }
  .item .again { min-height:36px; padding:2px 12px; font-size:14px; }
  .v1 { color:var(--ok); } .v2, .v5 { color:var(--bad); } .v0, .v3, .v4 { color:var(--wait); }
  .hand { display:grid; grid-template-columns:repeat(3,1fr); gap:8px; }
  .hand button { min-height:64px; padding:4px; font-size:20px; font-weight:700; line-height:1.25; }
  .hand small { display:block; font-size:13px; font-weight:400; }
  .hand button.buzz { background:var(--acc); border-color:var(--acc); color:var(--card); }
  .wires { display:grid; grid-template-columns:1fr 1fr; gap:8px; }
  .wires div { border:2px solid var(--line); border-radius:10px; padding:10px; text-align:center; font-weight:700; }
  .wires .good { border-color:var(--ok); color:var(--ok); } .wires .broken { border-color:var(--bad); background:var(--bad); color:var(--card); }
  canvas, img { width:100%; display:block; border-radius:8px; background:#000; aspect-ratio:4/3; object-fit:contain; }
  canvas { image-rendering:pixelated; }
  .tof { display:grid; grid-template-columns:repeat(8,1fr); gap:2px; font-size:12px; font-variant-numeric:tabular-nums; }
  .tof div { aspect-ratio:1.4; display:grid; place-items:center; border-radius:3px; background:var(--bg); }
  .note { border-left:4px solid var(--wait); padding:6px 10px; background:var(--bg); }
  #stopbar { position:fixed; inset:auto 0 0; background:var(--card); border-top:1px solid var(--line); padding:12px 14px calc(12px + env(safe-area-inset-bottom)); }
  #stop { display:block; width:100%; max-width:1052px; margin:auto; min-height:56px; background:var(--bad); border-color:var(--bad); color:var(--card); font-size:18px; font-weight:700; }
  #copied { width:100%; min-height:120px; font-size:13px; }
</style>
</head>
<body>
<header>
  <h1>觸見 測試</h1>
  <p id="link" role="status">尚未連線</p>
  <p id="state" class="mute"></p>
  <div class="bar" id="connect"><input id="host" size="16" aria-label="手套位址" placeholder="192.168.4.1" autocapitalize="off" autocorrect="off"><button id="go" class="main">連線</button></div>
</header>

<main>
  <section>
    <h2>自動檢查</h2>
    <div class="bar"><button class="main" data-run="1">全部檢查</button></div>
    <div data-items="2 3 4 5 6 7 8 9"></div>
  </section>

  <section>
    <h2>震動模組</h2>
    <p class="mute">從手背看：上方是指尖，左邊是拇指。按一下震半秒。</p>
    <div class="hand" id="hand"></div>
    <label class="mute" for="duty">強度 <b id="dutyNow">255</b>（實際上限依電量調整）</label>
    <input type="range" id="duty" min="40" max="255" value="255">
    <div class="bar"><button id="sequence">依序震</button><button id="allMotors">四顆一起</button></div>
    <p id="motorInfo" class="mute" role="status"></p>
    <div data-items="17"></div>
    <h2>最小啟動強度</h2>
    <p class="mute">從 40 開始每 0.6 秒加 10。一感覺到震動就按「開始震了」。</p>
    <div class="bar"><select id="rampN" aria-label="要測的模組"></select><button id="ramp">開始遞增</button><button id="hit" disabled>開始震了</button></div>
    <p id="rampOut" class="mute"></p>
  </section>

  <section>
    <h2>聲音、燈</h2>
    <div class="bar"><button data-run="19">蜂鳴器</button><button data-run="20" data-arg="1">亮紅燈</button><button data-run="20" data-arg="2">亮綠燈</button><button data-run="20" data-arg="3">亮藍燈</button></div>
    <div data-items="19 20"></div>
  </section>

  <section>
    <h2>找接觸不良</h2>
    <p class="mute">開始後，一段一段搖動感測頭的線。斷掉的瞬間手套會嗶一聲，下面會變紅。</p>
    <p class="note">監看時感測器會暫停，手套不會發出危險警示。</p>
    <div class="wires"><div id="sda">SDA</div><div id="scl">SCL</div></div>
    <div class="bar"><button id="watch">監看 60 秒</button></div>
    <div data-items="32"></div>
  </section>

  <section>
    <h2>熱像</h2>
    <canvas id="therm" width="32" height="24" aria-label="熱像畫面"></canvas>
    <p id="thermInfo" class="mute">尚無資料</p>
    <div class="bar"><button data-stream="2" aria-pressed="false">顯示熱像</button></div>
    <p class="mute">手放在感測頭左邊，畫面左邊要變亮。</p>
  </section>

  <section>
    <h2>距離</h2>
    <div class="tof" id="tof"></div>
    <p id="tofInfo" class="mute">尚無資料</p>
    <div class="bar"><button data-stream="1" aria-pressed="false">顯示距離</button></div>
  </section>

  <section>
    <h2>相機</h2>
    <img id="cam" alt="相機畫面">
    <p id="camInfo" class="mute">尚無資料</p>
    <div class="bar"><button id="video" aria-pressed="false">顯示影像</button></div>
  </section>

  <section>
    <h2>功能</h2>
    <p id="now" role="status">正在播：無</p>
    <div class="bar"><button data-feat="1" aria-pressed="false">尖銳物</button><button data-feat="2" aria-pressed="false">熱像</button><button data-feat="4" aria-pressed="false">輔助抓取</button></div>
    <label>假裝影像辨識的結果 <select id="fake"><option value="">不假裝</option><option value="0">沒看到東西</option><option value="1">一直看到刀片</option></select></label>
    <p class="mute">這一頁不做影像辨識。選「一直看到刀片」，再把手靠近感測頭 15 公分內，手套應該發出危險警示。</p>
  </section>

  <section>
    <h2>結果</h2>
    <div class="bar"><button id="copy">複製測試結果</button><button id="clear">清除結果</button></div>
    <textarea id="copied" readonly hidden aria-label="測試結果"></textarea>
    <p class="mute">結果存在這支手機的瀏覽器裡。</p>
  </section>
</main>
<div id="stopbar"><button id="stop">全部停止</button></div>

<script>
"use strict";
const $ = id => document.getElementById(id), all = q => document.querySelectorAll(q);
const PROTO = 1, NEED_FW = [0, 2];
const RUNNING = 0, PASS = 1, FAIL = 2, CHECK = 3, STOPPED = 4, REJECTED = 5;
const ITEM = { 2: "感測頭線路", 3: "手背 I2C 線路", 4: "熱像", 5: "距離感測器", 6: "電池", 7: "OLED 螢幕", 8: "DevKit 與 XIAO 連線", 9: "相機", 17: "震動位置與編號", 19: "蜂鳴器", 20: "板載燈", 32: "接觸不良監看" };
const WORD = ["進行中", "正常", "異常", "待確認", "已停止", "沒有執行"];
const LINE = ["低電位", "正常", "碰到 3V3", "斷線"];
const LIFE = ["初始化", "校正", "待命", "運作", "低電量", "異常", "測試中"];
const PATTERN = { 0: "無", 1: "輔助抓取", 2: "持續報溫度", 0x20: "危險警示", 0x21: "警示解除" };
const ERR = ["距離感測器", "熱像", "IMU", "電量計", "OLED", "XIAO 連線", "XIAO 重啟失敗", "影像辨識", "相機", "協定版本", "設定保存", "校正"];

// -----------------------------------------------------------)PAGE"
R"PAGE(----- 結果
let results = {};
try { results = JSON.parse(localStorage.getItem("touchsense-phone-test") || "{}"); } catch { /* 無痕模式不保存 */ }
const save = () => { try { localStorage.setItem("touchsense-phone-test", JSON.stringify(results)); } catch { /* 同上 */ } };
const views = {}, timers = {};
function make(tag, text, cls) { const e = document.createElement(tag); if (text) e.textContent = text; if (cls) e.className = cls; return e; }
function button(text, fn, cls) { const b = make("button", text, cls); b.onclick = fn; return b; }
for (const box of all("[data-items]")) for (const id of box.dataset.items.split(" ")) {
  const el = make("div", "", "item"), word = make("b"), text = make("p", "", "mute"), ask = make("div", "", "bar"), right = make("div", "", "bar");
  right.style.cssText = "grid-column:auto;margin:0";
  right.append(word);
  if (id < 16) right.append(button("重測", () => run(+id), "again"));
  ask.append(button("正常", () => setResult(id, PASS, results[id].text)), button("異常", () => setResult(id, FAIL, results[id].text)));
  el.append(make("span", ITEM[id]), right, text, ask);
  box.append(el);
  views[id] = { word, text, ask };
  show(id);
}
function show(id) {
  const r = results[id], v = views[id];
  v.word.textContent = r ? WORD[r.verdict] : "未測";
  v.word.className = r ? "v" + r.verdict : "mute";
  v.text.textContent = r ? r.text : "";
  v.ask.hidden = !r || r.verdict !== CHECK;
  v.ask.style.display = v.ask.hidden ? "none" : "";
}
function setResult(id, verdict, text) {
  clearTimeout(timers[id]);
  results[id] = { verdict, text, at: new Date().toLocaleString("zh-TW") };
  if (verdict !== RUNNING) save();
  show(id);
}

// ---------------------------------------------------------------- 連線（WebSocket 81：type、seq、len、payload）
let ws = null, seq = 0, heardAt = 0, status = null, tooOld = false, wantStreams = 0, streamAt = 0;
const host = () => $("host").value.trim() || location.hostname;
$("host").value = new URLSearchParams(location.search).get("host") || location.hostname || "";

function say(text, showConnect) { $("link").textContent = text; $("connect").style.display = showConnect ? "" : "none"; }
function connect() {
  if (!host()) { say("輸入手套的位址，再按連線", true); return; }
  close(false);
  say("連線中…");
  const s = ws = new WebSocket(`ws://${host()}:81/`);
  s.binaryType = "arraybuffer";
  heardAt = Date.now();
  s.onopen = () => { if (s === ws) { heardAt = Date.now(); say("已連到手套，等待資料…"); } };
  s.onmessage = e => { if (s === ws && e.data instanceof ArrayBuffer) receive(new DataView(e.data)); };
  s.onclose = e => {
    if (s !== ws) return;
    ws = null; status = null; ended();
    // 手套一次只服務一個連線。被別的頁面或 App 取代時（1000）不自動重連，否則兩邊會一直互搶
    if (e.code === 1000) say("連線被結束：可能有別的手機或電腦連上手套", true);
    else { say("連不到手套，2 秒後再試。確認已連上手套的 Wi-Fi", true); setTimeout(() => { if (!ws) connect(); }, 2000); }
  };
}
function close(tell = true) { const s = ws; ws = null; if (s) { s.onclose = null; s.close(); } if (tell) ended(); }
function stopRunning(why) { for (const id in results) if (results[id].verdict === RUNNING) setResult(id, STOPPED, why); }
function ended() {
  $("state").textContent = "";
  stopRunning("連線中斷");
  motor(0, 0); wires(null); endRamp();
}
function send(type, bytes) {
  if (!ws || ws.readyState !== 1) return "還沒連上手套";
  if (tooOld) return "DevKit 韌體太舊，沒有測試功能。請更新到 0.2.0 以上";
  const b = new Uint8Array(4 + bytes.length);
  b.set([type, seq = seq + 1 & 255, bytes.length, 0]);
  b.set(bytes, 4);
  ws.send(b);
  return "";
}
setInterval(() => {
  const quiet = Date.now() - heardAt;
  if (ws && (ws.readyState === 1 && quiet > 4000 || ws.readyState === 0 && quiet > 8000)) { close(); connect(); }
}, 1000);

function receive(v) {
  if (v.byteLength < 4 || v.byteLength < 4 + v.getUint16(2, true)) return;
  heardAt = Date.now();
  const type = v.getUint8(0), n = v.getUint16(2, true), p = new DataView(v.buffer, 4, n);
  if (type === 0x01 && n >= 28) onStatus(p);
  else if (type === 0x02 && n >= 128) onTof(p);
  else if (type === 0x03 && n >= 1536) onThermal(p);
  else if (type === 0x08 && n >= 4) onResult(p.getUint8(0), p.getUint8(1), p.getUint16(2, true), new TextDecoder().decode(new Uint8Array(p.buffer, 8, n - 4)));
  else if (type === 0x41 && n >= 18 && !(p.getUint8(1) & 8)) { status = null; say("已連到 XIAO，但 DevKit 沒有回應：檢查 DevKit 電源與兩條 UART 線"); }
}
function onStatus(p) {
  const fw = [25, 26, 27].map(i => p.getUint8(i));
  if (p.getUint8(0) !== PROTO) { tooOld = true; say("DevKit 的協定版本不同，不能測試"); return; }
  tooOld = fw[0] < NEED_FW[0] || (fw[0] === NEED_FW[0] && fw[1] < NEED_FW[1]);
  status = { life: p.getUint8(1), feat: p.getUint8(2), pct: p.getUint8(5), mv: p.getUint16(6, true), pattern: p.getUint8(9), streams: p.getUint8(11), err: p.getUint32(12, true) };
  say(tooOld ? `已連線，但 DevKit 韌體 ${fw.join(".")} 沒有測試功能，請更新` : `已連線，手套狀態：${LIFE[status.life] || "未知"}${status.life === 6 ? "，現在沒有危險警示" : ""}`);
  const bad = ERR.filter((_, i) => status.err >>> i & 1);
  $("state").textContent = `電量 ${status.pct === 255 ? "未知" : `${status.pct}%（${(status.mv / 1000).toFixed(2)} V）`}；韌體 ${fw.join(".")}；${bad.length ? "異常：" + bad.join("、") : "沒有異常"}`;
  $("now").textContent = "正在播：" + (PATTERN[status.pattern] || "其他提示");
  all("[data-feat]").forEach(b => b.setAttribute("aria-pressed", !!(status.feat & b.dataset.feat)));
  if ((status.streams & 3) !== wantStreams && Date.now() - streamAt > 1000) { streamAt = Date.now(); send(0x25, [wantStreams]); }
}

// ---------------------------------------------------------------- 測試（0x26 TEST_RUN、0x08 TEST_RESULT）
function run(item, arg = 0, value = 0, ms = 0) {
  const why = send(0x26, [item, arg, value, 0, ms & 255, ms >> 8]);
  const wait = item === 1 ? [2, 3, 4, 5, 6, 7, 8, 9] : ITEM[item] ? [item] : [];
  for (const id of wait) {
    setResult(id, why ? REJECTED : RUNNING, why);
    if (!why) timers[id] = setTimeout(() => setResult(id, FAIL, "手套沒有回應，請再按一次"), 8000);   // 指令不自動重送
  }
  if (why && !wait.length) $("motorInfo").textContent = why;
  return !why;
}
function onResult(item, verdict, value, text) {
  if (item >= 16 && item <= 18) {
    if (verdict === RUNNING) { motor(value >> 8, value & 255); if (item === 17) setResult(17, RUNNING, ""); return; }
    motor(0, 0);
    $("motorInfo").textContent = verdict === CHECK ? "" : text;
    if (item === 17) setResult(17, verdict, text);
    if (item === 18) endRamp(verdict === CHECK ? "到上限了，還是沒按「開始震了」" : "");
    return;
  }
  if (item === 32) wires(verdict === RUNNING ? value : null);
  if (ITEM[item]) setResult(item, verdict, text);
}

// ---------------------------------------------------------------- 馬達
for (const [n, where, column] of [[5, "前・指尖", 2], [4, "左・拇指", 1], [6, "右・小指", 3], [2, "後・手腕", 2]]) {   // 編號和接頭 ERM 相同，照在手上的位置排
  const b = button(String(n), () => run(16, n, +$("duty").value, 500));
  b.dataset.n = n;
  b.style.gridColumn = column;
  b.append(make("small", where));
  $("hand").append(b);
  $("rampN").append(new Option(`模組 ${n}（${where}）`, n));
}
let ramp = null;
function motor(n, duty) {
  for (const b of $("hand").children) b.classList.toggle("buzz", duty > 0 && (n === 0 || +b.dataset.n === n));
  if (duty) $("motorInfo").textContent = `${n ? "模組 " + n : "四顆一起"}，實際強度 ${duty}`;
  if (ramp && duty && n === ramp.n) ramp.duty = duty;
}
function endRamp(text) { ramp = null; $("hit").disabled = true; if (text) $("motorInfo").textContent = text; }
function showRamp() { $("rampOut").textContent = Object.entries(results.ramp || {}).map(([n, d]) => `模組 ${n}：${d}`).join("、"); }
$("duty").oninput = () => { $("dutyNow").textContent = $("duty").value; };
$("sequence").onclick = () => run(17, 0, +$("duty").value);
$("allMotors").onclick = () => run(16, 0, +$("duty").value, 500);
$("ramp").onclick = () => { const n = +$("rampN").value; if (run(18, n)) { ramp = { n, duty: 0 }; $("hit").disabled = false; } };
$("hit").onclick = () => {
  const r = ramp;
  run(0); endRamp();
  if (r && r.duty) { (results.ramp ??= {})[r.n] = r.duty; save(); showRamp(); }
};
showRamp())PAGE"
R"PAGE(;

// ---------------------------------------------------------------- 線路監看
function wires(value) {
  [["sda", "SDA", value & 255], ["scl", "SCL", value >> 8]].forEach(([id, name, s]) => {
    $(id).textContent = value === null ? name : `${name} ${LINE[s] || "?"}`;
    $(id).className = value === null ? "" : s === 1 ? "good" : "broken";
  });
}
$("watch").onclick = () => { if (run(32, 0, 0, 60000)) { clearTimeout(timers[32]); timers[32] = setTimeout(() => setResult(32, FAIL, "手套沒有回應，請再按一次"), 15000); } };

// ---------------------------------------------------------------- 即時畫面
function heat(t) {                                  // 0–1 → 黑、紫、橘、黃白
  const c = [[0, 0, 4], [87, 16, 110], [188, 55, 84], [249, 142, 9], [252, 255, 164]];
  const x = Math.max(0, Math.min(0.9999, t)) * 4, i = Math.floor(x);
  return c[i].map((a, k) => a + (c[i + 1][k] - a) * (x - i));
}
function onThermal(p) {
  const v = Array.from({ length: 768 }, (_, i) => { const t = p.getInt16(i * 2, true); return t === -32768 ? NaN : t / 100; });
  const ok = v.filter(t => !isNaN(t));
  if (!ok.length) { $("thermInfo").textContent = "全部像素都無效"; return; }
  const lo = Math.min(...ok), hi = Math.max(...ok), ctx = $("therm").getContext("2d"), img = ctx.createImageData(32, 24);
  v.forEach((t, i) => img.data.set(isNaN(t) ? [0, 160, 0, 255] : [...heat((t - lo) / Math.max(hi - lo, 5)), 255], i * 4));
  ctx.putImageData(img, 0, 0);
  $("thermInfo").textContent = `最低 ${lo.toFixed(1)}、最高 ${hi.toFixed(1)} °C；異常像素 ${768 - ok.length}`;
}
for (let i = 0; i < 64; i++) $("tof").append(make("div"));
function onTof(p) {
  let near = 0, ok = 0;
  for (let i = 0; i < 64; i++) {
    const mm = p.getUint16(i * 2, true), el = $("tof").children[i];
    if (mm) { ok++; near = near ? Math.min(near, mm) : mm; }
    el.textContent = mm ? Math.round(mm / 10) : "–";
    el.style.background = mm ? `color-mix(in srgb, #d9480f ${Math.round(Math.max(0, 1 - mm / 1000) * 85)}%, var(--bg))` : "";
  }
  $("tofInfo").textContent = `單位公分；最近 ${near ? (near / 10).toFixed(1) + " 公分" : "沒有目標"}；有效 ${ok}/64`;
}
all("[data-stream]").forEach(b => b.onclick = () => {
  wantStreams ^= +b.dataset.stream;
  b.setAttribute("aria-pressed", !!(wantStreams & b.dataset.stream));
  streamAt = Date.now();
  send(0x25, [wantStreams]);
});

let cam = null, camUrl = "", frames = 0, fpsAt = 0;
$("video").onclick = () => {
  const on = !cam;
  $("video").setAttribute("aria-pressed", on);
  if (!on) { const s = cam; cam = null; s.close(); $("camInfo").textContent = "已停止"; return; }
  const s = cam = new WebSocket(`ws://${host()}:82/`);
  s.binaryType = "arraybuffer";
  frames = 0; fpsAt = Date.now();
  $("camInfo").textContent = "等待影像…";
  s.onmessage = e => {
    if (s !== cam || !(e.data instanceof ArrayBuffer) || e.data.byteLength < 8) return;
    const url = URL.createObjectURL(new Blob([new Uint8Array(e.data, 6)], { type: "image/jpeg" }));
    $("cam").src = url;
    if (camUrl) URL.revokeObjectURL(camUrl);
    camUrl = url;
    frames++;
    const dt = Date.now() - fpsAt;
    if (dt >= 1000) { $("camInfo").textContent = `每秒 ${(frames * 1000 / dt).toFixed(1)} 張，每張 ${Math.round(e.data.byteLength / 1024)} kB`; frames = 0; fpsAt = Date.now(); }
  };
  s.onclose = () => { if (s === cam) { cam = null; $("video").setAttribute("aria-pressed", false); $("camInfo").textContent = "影像中斷，請再按一次"; } };
};

// ---------------------------------------------------------------- 功能開關與假裝辨識
all("[data-feat]").forEach(b => b.onclick = () => { if (status) send(0x23, [status.feat ^ b.dataset.feat]); });
let fakeId = 0;
setInterval(() => {
  const see = $("fake").value;
  if (!see || !ws || ws.readyState !== 1) return;
  const t = performance.now() >>> 0;
  fakeId = fakeId + 1 & 0xFFFF;
  send(0x20, [fakeId & 255, fakeId >> 8, 10, 0, t & 255, t >> 8 & 255, t >> 16 & 255, t >>> 24, +see, ...(see === "1" ? [1, 230, 128, 128, 40, 40] : [])]);
}, 100);

// ---------------------------------------------------------------- 其他
all("[data-run]").forEach(b => b.onclick = () => run(+b.dataset.run, +(b.dataset.arg || 0)));
$("stop").onclick = () => {
  $("fake").value = "";
  run(0); endRamp(); stopRunning("");
};
$("clear").onclick = () => { results = {}; save(); Object.keys(views).forEach(show); showRamp(); $("copied").hidden = true; };
$("copy").onclick = () => {
  const lines = Object.keys(ITEM).map(id => { const r = results[id]; return [ITEM[id], r ? WORD[r.verdict] : "未測", r ? r.text : "", r ? r.at : ""].join("\t"); });
  if (results.ramp) lines.push("最小啟動強度\t" + $("rampOut").textContent);
  const box = $("copied");                          // 熱點網頁不是 https，不能用 navigator.clipboard
  box.hidden = false;
  box.value = lines.join("\n");
  box.select();
  const ok = document.execCommand("copy");
  $("copy").textContent = ok ? "已複製" : "請長按下面的文字複製";
  setTimeout(() => { $("copy").textContent = "複製測試結果"; }, 2500);
};
$("go").onclick = connect;
$("host").onkeydown = e => { if (e.key === "Enter") connect(); };
ended();                                            // 重新整理前還沒做完的測試，不會再有結果
if (host()) connect(); else say("輸入手套的位址，再按連線", true);
</script>
</body>
</html>
)PAGE";
