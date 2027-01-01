'use strict';
/**
 * 涛涛单词 · Windows 桌面版（Electron）
 * 主进程：本地数据存储、AI 讲解后台队列（流式）、坚果云 WebDAV 同步、托盘、全局快捷键划词收录。
 */

const { app, BrowserWindow, Tray, Menu, globalShortcut, ipcMain, clipboard, Notification, nativeTheme, shell, dialog } = require('electron');
const path = require('node:path');
const fs = require('node:fs');
const crypto = require('node:crypto');
const { execFile } = require('node:child_process');

const dictionary = require('./lib/dictionary');
const ai = require('./lib/ai');
const syncLib = require('./lib/sync');
const wordforms = require('./lib/wordforms');
const QUOTES = require('./lib/quotes');

const APP_VERSION = '4.0.4';
const APP_ID = 'com.houyvtao.taotaowordbook.v2';
const MAX_ADD_LENGTH = 200;
const STUDY_TICK_MS = 10000;
const SYNC_URL = process.env.TAOTAO_SYNC_URL || syncLib.SYNC_URL;

app.setAppUserModelId(APP_ID);
// 数据目录固定成 ASCII 路径：%APPDATA%\taotao-wordbook\data.json
app.setPath('userData', path.join(app.getPath('appData'), 'taotao-wordbook'));

const DATA_FILE = path.join(app.getPath('userData'), 'data.json');
const ICON_PATH = path.join(__dirname, 'assets', 'icon.png');
const ICON_ICO_PATH = path.join(__dirname, 'assets', 'icon.ico');
// Windows 任务栏用 ICO 最稳，PNG 在部分系统上会被当成默认的 Electron 原子图标
const WINDOW_ICON_PATH = process.platform === 'win32' && fs.existsSync(ICON_ICO_PATH) ? ICON_ICO_PATH : ICON_PATH;

// ============================ 本地数据 ============================

function defaultStore() {
  return {
    deviceId: crypto.randomUUID(),
    words: {},
    stats: { days: {} },
    settings: {
      theme: 'system', // system | light | dark
      sort: 'time_desc', // time_desc | time_asc | alpha_asc
      hotkey: 'Ctrl+Shift+Z',
      ai: { base: ai.DEFAULT_BASE, model: ai.DEFAULT_MODEL, key: '' },
      webdav: { user: '', pass: '' }
    },
    lastSyncAt: 0,
    lastSyncOk: true,
    lastSyncMsg: '',
    createdAt: Date.now()
  };
}

let store = defaultStore();

const keyOf = syncLib.keyOf;
const numberOr = (v, d = 0) => (Number.isFinite(Number(v)) ? Number(v) : d);
const strOr = (v, d = '') => (typeof v === 'string' ? v : d === '' ? '' : d);

function loadStore() {
  try {
    if (!fs.existsSync(DATA_FILE)) return;
    const raw = JSON.parse(fs.readFileSync(DATA_FILE, 'utf8'));
    if (!raw || typeof raw !== 'object') return;
    const d = defaultStore();
    const loaded = {
      ...d,
      ...raw,
      settings: {
        ...d.settings,
        ...(raw.settings || {}),
        ai: { ...d.settings.ai, ...((raw.settings && raw.settings.ai) || {}) },
        webdav: { ...d.settings.webdav, ...((raw.settings && raw.settings.webdav) || {}) }
      },
      stats: { days: (raw.stats && raw.stats.days) || {} }
    };
    if (!loaded.deviceId) loaded.deviceId = crypto.randomUUID();
    // 规整词条
    const words = {};
    for (const w of Object.values(raw.words || {})) {
      if (!w || !w.word) continue;
      const n = syncLib.normalizeWord(w);
      const k = keyOf(n.word);
      words[k] = { key: k, ...n };
    }
    loaded.words = words;
    store = loaded;
  } catch (e) {
    // 数据坏了别直接覆盖，先备份一份
    try {
      const bak = DATA_FILE + '.broken-' + Date.now() + '.json';
      fs.copyFileSync(DATA_FILE, bak);
    } catch (_) { /* ignore */ }
    store = defaultStore();
  }
}

let saveTimer = null;
function save() {
  if (saveTimer) clearTimeout(saveTimer);
  saveTimer = setTimeout(saveNow, 250);
}
function saveNow() {
  if (saveTimer) { clearTimeout(saveTimer); saveTimer = null; }
  try {
    fs.mkdirSync(path.dirname(DATA_FILE), { recursive: true });
    const tmp = DATA_FILE + '.tmp';
    fs.writeFileSync(tmp, JSON.stringify(store), 'utf8');
    fs.renameSync(tmp, DATA_FILE);
  } catch (e) {
    console.error('保存数据失败：', e);
  }
}

// ============================ 时间与统计 ============================

const pad2 = (n) => String(n).padStart(2, '0');
function dateKey(dt) {
  const d = dt instanceof Date ? dt : new Date(dt);
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`;
}
const todayKey = () => dateKey(new Date());

function ensureDay(k) {
  const days = store.stats.days;
  if (!days[k] || typeof days[k] !== 'object') days[k] = { words: [], secBy: {} };
  if (!Array.isArray(days[k].words)) days[k].words = [];
  if (!days[k].secBy || typeof days[k].secBy !== 'object') days[k].secBy = {};
  return days[k];
}

function markStudied(word) {
  const k = keyOf(word);
  if (!k) return;
  const day = ensureDay(todayKey());
  if (!day.words.includes(k)) {
    day.words.push(k);
    save();
    pushState();
  }
}

function addStudySeconds(sec) {
  const day = ensureDay(todayKey());
  day.secBy[store.deviceId] = numberOr(day.secBy[store.deviceId], 0) + sec;
  save();
}

const WEEK_LABELS = ['MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT', 'SUN'];

function computeStats() {
  const days = store.stats.days || {};
  const tk = todayKey();
  const dayOf = (k) => days[k] || null;
  const wordsOf = (k) => (days[k] && Array.isArray(days[k].words) ? days[k].words : []);
  const secOf = (k) => {
    const d = days[k];
    if (!d || !d.secBy) return 0;
    let sum = 0;
    for (const v of Object.values(d.secBy)) sum += numberOr(v, 0);
    return sum;
  };

  const todayWords = wordsOf(tk).length;
  const all = new Set();
  let totalSec = 0;
  for (const k of Object.keys(days)) {
    for (const w of wordsOf(k)) all.add(w);
    totalSec += secOf(k);
  }
  const todaySec = secOf(tk);

  // 连续签到（今天没学就从昨天往前数）
  let streak = 0;
  const cur = new Date();
  cur.setHours(12, 0, 0, 0);
  if (wordsOf(dateKey(cur)).length === 0) cur.setDate(cur.getDate() - 1);
  for (let i = 0; i < 400; i++) {
    if (wordsOf(dateKey(cur)).length > 0) {
      streak++;
      cur.setDate(cur.getDate() - 1);
    } else break;
  }

  // 本周（周一到周日）
  const now = new Date();
  now.setHours(12, 0, 0, 0);
  const dow = (now.getDay() + 6) % 7; // 周一=0
  const monday = new Date(now);
  monday.setDate(now.getDate() - dow);
  const week = [];
  for (let i = 0; i < 7; i++) {
    const dt = new Date(monday);
    dt.setDate(monday.getDate() + i);
    const k = dateKey(dt);
    week.push({
      label: WEEK_LABELS[i],
      date: k,
      dayNum: dt.getDate(),
      isToday: k === tk,
      isFuture: dt.getTime() > now.getTime(),
      signed: wordsOf(k).length > 0,
      wordCount: wordsOf(k).length
    });
  }

  // 每天签到的词数（给桌面端整月日历用；只有收过词的日期才放进来）
  const dayCounts = {};
  for (const k of Object.keys(days)) {
    const n = wordsOf(k).length;
    if (n > 0) dayCounts[k] = n;
  }

  return {
    todayWords,
    totalWords: all.size,
    todayMinutes: Math.floor(todaySec / 60),
    todaySeconds: todaySec,
    totalMinutes: Math.floor(totalSec / 60),
    totalSeconds: totalSec,
    streak,
    week,
    dayCounts,
    todayKey: tk
  };
}

// ============================ 名言 ============================

let currentQuote = QUOTES[0];
function pickQuote(avoidSame = false) {
  for (let i = 0; i < 8; i++) {
    const q = QUOTES[Math.floor(Math.random() * QUOTES.length)];
    if (!avoidSame || !currentQuote || JSON.stringify(q) !== JSON.stringify(currentQuote)) {
      currentQuote = q;
      return currentQuote;
    }
  }
  return currentQuote;
}

// ============================ 窗口 / 托盘 ============================

let mainWindow = null;
let tray = null;
let isQuitting = false;
let trayHintShown = false;
let tickCount = 0;

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1200,
    height: 800,
    minWidth: 1000,
    minHeight: 640,
    show: false,
    title: '涛涛单词',
    icon: WINDOW_ICON_PATH,
    backgroundColor: nativeTheme.shouldUseDarkColors ? '#121212' : '#ffffff',
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false,
      spellcheck: false
    }
  });
  Menu.setApplicationMenu(null);
  mainWindow.loadFile(path.join(__dirname, 'src', 'index.html'));
  mainWindow.once('ready-to-show', () => {
    mainWindow.show();
  });
  mainWindow.on('close', (e) => {
    if (!isQuitting) {
      e.preventDefault();
      mainWindow.hide();
      if (!trayHintShown) {
        trayHintShown = true;
        notify('涛涛单词还在托盘里', '关闭窗口只是最小化到托盘；彻底退出请右键任务栏托盘图标 → 退出');
      }
    }
  });
  mainWindow.on('closed', () => { mainWindow = null; });

  // 打开/切回窗口时，如果离上次同步超过 1 分钟就同步一次
  const syncOnFocus = () => {
    if (!syncConfigured()) return;
    if (Date.now() - numberOr(store.lastSyncAt, 0) > 60 * 1000) doSync('focus').catch(() => {});
  };
  mainWindow.on('focus', syncOnFocus);
  mainWindow.on('show', syncOnFocus);

  // 学习时长：窗口在前台时每 10 秒 +10 秒
  setInterval(() => {
    if (!mainWindow || mainWindow.isDestroyed()) return;
    if (mainWindow.isVisible() && mainWindow.isFocused()) {
      addStudySeconds(STUDY_TICK_MS / 1000);
      tickCount++;
      if (tickCount % 3 === 0) pushState();
    }
  }, STUDY_TICK_MS);

  mainWindow.webContents.on('context-menu', (_e, params) => {
    const items = [];
    if (params.isEditable) {
      items.push({ role: 'cut', label: '剪切', enabled: params.editFlags.canCut });
      items.push({ role: 'copy', label: '复制', enabled: params.editFlags.canCopy });
      items.push({ role: 'paste', label: '粘贴', enabled: params.editFlags.canPaste });
      items.push({ type: 'separator' });
      items.push({ role: 'selectAll', label: '全选' });
    } else if (params.selectionText) {
      items.push({ role: 'copy', label: '复制' });
    }
    if (items.length) Menu.buildFromTemplate(items).popup({ window: mainWindow });
  });

  mainWindow.webContents.on('before-input-event', (event, input) => {
    // F12 打开开发者工具（调试用）；Ctrl+Shift+I 也放行
    if (input.type === 'keyDown' && input.key === 'F12') {
      mainWindow.webContents.toggleDevTools();
    }
  });
}

function showMainWindow() {
  if (!mainWindow || mainWindow.isDestroyed()) {
    createWindow();
    return;
  }
  if (mainWindow.isMinimized()) mainWindow.restore();
  mainWindow.show();
  mainWindow.focus();
}

function createTray() {
  try {
    const img = nativeImageFromPath(ICON_PATH);
    tray = new Tray(img);
    tray.setToolTip('涛涛单词');
    tray.setContextMenu(Menu.buildFromTemplate([
      { label: '打开涛涛单词', click: () => showMainWindow() },
      { label: '立即同步', click: () => { doSync('tray').catch(() => {}); } },
      { type: 'separator' },
      { label: '退出', click: () => { isQuitting = true; app.quit(); } }
    ]));
    tray.on('click', () => showMainWindow());
    tray.on('double-click', () => showMainWindow());
  } catch (e) {
    console.error('托盘创建失败：', e);
  }
}

function nativeImageFromPath(p) {
  const { nativeImage } = require('electron');
  const img = nativeImage.createFromPath(p);
  if (img.isEmpty()) return img;
  const size = img.getSize();
  if (size.width > 32) return img.resize({ width: 16, height: 16 });
  return img;
}

function notify(title, body) {
  try {
    if (Notification.isSupported()) {
      new Notification({ title, body, silent: true }).show();
    }
  } catch (e) { /* ignore */ }
}

function toast(msg, type = 'info') {
  send('toast', { msg, type });
}

function send(channel, payload) {
  try {
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.webContents.send(channel, payload);
    }
  } catch (e) { /* ignore */ }
}

// ============================ 词条增删改 ============================

function normalizeIncoming(raw) {
  let s = String(raw || '').replace(/\r?\n/g, ' ').replace(/\s+/g, ' ').trim();
  // 去掉成对包裹的引号
  s = s.replace(/^["“”'‘’`]+/, '').replace(/["“”'‘’`]+$/, '').trim();
  return s;
}

function addWord(rawText) {
  const text = normalizeIncoming(rawText);
  if (!text) return { ok: false, error: '内容不能为空' };
  if (text.length > MAX_ADD_LENGTH) return { ok: false, error: `太长了，最多 ${MAX_ADD_LENGTH} 个字符` };
  const k = keyOf(text);
  const existing = store.words[k];
  if (existing && !existing.deleted) {
    return { ok: false, existed: true, key: k, word: existing.word };
  }
  const now = Date.now();
  store.words[k] = {
    key: k,
    word: text,
    phonetic: '',
    meaning: '',
    example: '',
    exampleZh: '',
    synonyms: '',
    forms: '',
    aiNote: '',
    createdAt: now,
    updatedAt: now,
    deleted: false,
    deletedAt: 0
  };
  aiErrors.delete(k);
  resetAiRetry(k);
  aiStreamCache.delete(k);
  dictTried.delete(k);
  saveNow();
  markStudied(k);
  pushState(true);
  scheduleSync(1500);
  enrichFromDict(k, true).catch(() => {});
  kickAiQueue();
  return { ok: true, key: k, word: text };
}

function deleteWord(key) {
  const k = keyOf(key);
  const w = store.words[k];
  if (!w || w.deleted) return { ok: false, error: '词条不存在' };
  const now = Date.now();
  // 1) 停掉后台正在跑的 AI 讲解并清掉内存里的缓存
  aiQueue = aiQueue.filter((x) => x !== k);
  forcedAi.delete(k);
  resetAiRetry(k);
  aiErrors.delete(k);
  dictTried.delete(k);
  if (currentAiKey === k && currentAbort) {
    try { currentAbort.abort(); } catch (_) { /* ignore */ }
  }
  aiStreamCache.delete(k);
  searchAiCache.delete(k);
  searchAiCache.delete('zh:' + k);
  if (searchAbort && searchCurrentKey === k) {
    try { searchAbort.abort(); } catch (_) { /* ignore */ }
  }
  // 2) 改成墓碑（参与同步）
  store.words[k] = {
    key: k, word: w.word,
    phonetic: '', meaning: '', example: '', exampleZh: '', synonyms: '', forms: '', aiNote: '',
    createdAt: w.createdAt || now,
    updatedAt: now,
    deleted: true,
    deletedAt: now
  };
  saveNow();
  pushState(true);
  scheduleSync(800);
  return { ok: true };
}

function applyEntryToWord(w, entry) {
  if (!entry) return false;
  let changed = false;
  if (entry.phonetic && !w.phonetic) { w.phonetic = entry.phonetic; changed = true; }
  const meaning = [entry.chineseDef || '', entry.englishDef || ''].map((s) => String(s).trim()).filter(Boolean).join('\n');
  if (meaning && !w.meaning) { w.meaning = meaning; changed = true; }
  if (entry.example && !w.example) { w.example = entry.example; changed = true; }
  if (entry.exampleZh && !w.exampleZh) { w.exampleZh = entry.exampleZh; changed = true; }
  if (entry.synonyms && entry.synonyms.length && !w.synonyms) { w.synonyms = entry.synonyms.join(','); changed = true; }
  if (!w.forms) {
    let forms = entry.forms && entry.forms.length ? entry.forms : null;
    if (!forms) {
      const tags = entry.posTags && entry.posTags.length ? entry.posTags : Array.from(wordforms.posTagsFromMeaning(w.meaning));
      forms = wordforms.forWord(w.word, tags);
    }
    if (forms && forms.length) { w.forms = JSON.stringify(forms); changed = true; }
  }
  return changed;
}

function favoriteFromEntry(word, entry, aiNote) {
  const text = normalizeIncoming(word);
  if (!text) return { ok: false, error: '内容不能为空' };
  const k = keyOf(text);
  const existing = store.words[k];
  if (existing && !existing.deleted) return { ok: true, already: true, key: k };
  const now = Date.now();
  const e = entry || {};
  const rec = {
    key: k, word: text,
    phonetic: strOr(e.phonetic), meaning: '', example: strOr(e.example), exampleZh: strOr(e.exampleZh),
    synonyms: Array.isArray(e.synonyms) ? e.synonyms.join(',') : strOr(e.synonyms),
    forms: '', aiNote: '',
    createdAt: now, updatedAt: now, deleted: false, deletedAt: 0
  };
  rec.meaning = [e.chineseDef, e.englishDef].map((s) => strOr(s).trim()).filter(Boolean).join('\n');
  if (Array.isArray(e.forms) && e.forms.length) rec.forms = JSON.stringify(e.forms);
  else if (e.posTags && e.posTags.length) rec.forms = JSON.stringify(wordforms.forWord(text, e.posTags));
  if (aiNote && ai.isFreshNote(aiNote)) rec.aiNote = aiNote;
  store.words[k] = rec;
  aiErrors.delete(k);
  resetAiRetry(k);
  dictTried.delete(k);
  saveNow();
  markStudied(k);
  pushState(true);
  scheduleSync(1500);
  if (!rec.meaning && !rec.phonetic) enrichFromDict(k, true).catch(() => {});
  kickAiQueue();
  return { ok: true, key: k };
}

// ============================ AI 讲解后台队列 ============================

let aiQueue = [];
let aiBusy = false;
let currentAiKey = null;
let currentAbort = null;
const aiStreamCache = new Map(); // key -> 流式中的部分文本
const aiErrors = new Map(); // key -> 错误信息
const forcedAi = new Set(); // 用户手动点「重新生成」的词
// 免费模型经常 429（请求太频繁/免费额度紧张），自动退避重试直到成功，不用用户手点
const aiRetryTimers = new Map(); // key -> setTimeout id
const aiRetryCount = new Map(); // key -> 已自动重试次数
const aiRetryNextAt = new Map(); // key -> 下次自动重试时间戳
const AI_RETRY_DELAYS = [2000, 4000, 7000, 11000, 15000, 20000]; // 之后固定每 20 秒一直试

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const hasAiKey = () => !!(store.settings.ai.key && store.settings.ai.key.trim());

function clearAiRetryTimer(k) {
  const t = aiRetryTimers.get(k);
  if (t) { clearTimeout(t); aiRetryTimers.delete(k); }
  aiRetryNextAt.delete(k);
}

function resetAiRetry(k) {
  clearAiRetryTimer(k);
  aiRetryCount.delete(k);
}

function resetAllAiRetries() {
  for (const t of aiRetryTimers.values()) { try { clearTimeout(t); } catch (_) { /* ignore */ } }
  aiRetryTimers.clear();
  aiRetryCount.clear();
  aiRetryNextAt.clear();
}

function isAiErrorRetryable(errMsg) {
  const s = String(errMsg || '');
  if (!s) return true;
  // 配置/账号类错误重试也没用；限流、网络、超时、空回复、5xx 都自动重试
  if (/API Key|余额不足|还没(有)?填/.test(s)) return false;
  return true;
}

function kickAiQueueSoon() {
  pushState(true);
  if (!aiBusy) processAiQueue().catch((e) => { console.error('AI 队列异常：', e); aiBusy = false; });
}

function scheduleAiAutoRetry(k, errMsg) {
  const w = store.words[k];
  if (!w || w.deleted || !hasAiKey() || !needsAi(k)) return;
  if (!isAiErrorRetryable(errMsg)) return;
  clearAiRetryTimer(k);
  const n = (aiRetryCount.get(k) || 0) + 1;
  aiRetryCount.set(k, n);
  const delay = AI_RETRY_DELAYS[Math.min(n - 1, AI_RETRY_DELAYS.length - 1)];
  aiRetryNextAt.set(k, Date.now() + delay);
  const timer = setTimeout(() => {
    aiRetryTimers.delete(k);
    aiRetryNextAt.delete(k);
    const cur = store.words[k];
    if (!cur || cur.deleted || !needsAi(k) || !hasAiKey()) return;
    aiErrors.delete(k);
    if (!aiQueue.includes(k) && currentAiKey !== k) aiQueue.push(k);
    kickAiQueueSoon();
  }, delay);
  aiRetryTimers.set(k, timer);
}

function needsAi(k) {
  const w = store.words[k];
  if (!w || w.deleted) return false;
  return forcedAi.has(k) || !ai.isFreshNote(w.aiNote || '');
}

function getAiStatus(k) {
  const w = store.words[k];
  if (!w || w.deleted) return 'none';
  if (currentAiKey === k) return 'generating';
  if (aiErrors.has(k)) return 'error';
  if (ai.isFreshNote(w.aiNote || '')) return 'done';
  if (!hasAiKey()) return 'nokey';
  if (aiQueue.includes(k) || forcedAi.has(k)) return 'queued';
  return 'pending';
}

// ---------- 词典补全（和 AI 无关，收词后立刻查） ----------
const dictPending = new Map();
const dictTried = new Set();

function enrichFromDict(k, force = false) {
  const w = store.words[k];
  if (!w || w.deleted) return Promise.resolve();
  if ((w.meaning || '').trim() || (w.phonetic || '').trim()) return Promise.resolve();
  if (dictPending.has(k)) return dictPending.get(k);
  if (!force && dictTried.has(k)) return Promise.resolve();
  dictTried.add(k);
  const p = (async () => {
    try {
      const entry = await dictionary.lookup(w.word);
      const alive = store.words[k];
      if (alive && !alive.deleted && applyEntryToWord(alive, entry)) {
        alive.updatedAt = Date.now();
        saveNow();
        pushState(true);
        scheduleSync(1500);
      }
    } catch (_) { /* 词典查不到不影响其它流程 */ } finally {
      dictPending.delete(k);
    }
  })();
  dictPending.set(k, p);
  return p;
}

function kickDictQueue() {
  for (const [k, w] of Object.entries(store.words)) {
    if (!w.deleted && !(w.meaning || '').trim() && !(w.phonetic || '').trim() && !dictTried.has(k)) {
      enrichFromDict(k).catch(() => {});
    }
  }
}

function kickAiQueue() {
  // 清掉已经删除/已经不需要的
  aiQueue = aiQueue.filter((k) => needsAi(k));
  if (currentAiKey && (!store.words[currentAiKey] || store.words[currentAiKey].deleted)) {
    if (currentAbort) { try { currentAbort.abort(); } catch (_) { /* ignore */ } }
  }
  for (const k of Object.keys(store.words)) {
    if (!needsAi(k)) continue;
    if (k === currentAiKey) continue;
    if (aiErrors.has(k)) continue; // 失败的不自动死循环重试，等用户点重试或改配置
    if (!aiQueue.includes(k)) aiQueue.push(k);
  }
  if (!aiBusy && aiQueue.length && hasAiKey()) {
    processAiQueue().catch((e) => { console.error('AI 队列异常：', e); aiBusy = false; });
  }
}

async function processAiQueue() {
  if (aiBusy) return;
  aiBusy = true;
  try {
    while (aiQueue.length) {
      if (!hasAiKey()) break;
      const k = aiQueue.shift();
      if (!needsAi(k)) continue;
      const w = store.words[k];
      if (!w) continue;

      currentAiKey = k;
      aiErrors.delete(k);
      aiRetryNextAt.delete(k);
      aiStreamCache.set(k, '');
      pushState(true);
      send('ai:status', { key: k, status: 'generating' });

      let ok = false;
      let errMsg = '';
      try {
        // 缺词典信息就先补一次词典（和 AI 无关，单独也会跑）
        await enrichFromDict(k, true);
        const ww = store.words[k];
        if (!ww || ww.deleted) { continue; }

        const controller = new AbortController();
        currentAbort = controller;
        const res = await ai.streamExplain({
          base: store.settings.ai.base,
          key: store.settings.ai.key,
          model: store.settings.ai.model,
          word: ww.word,
          meaning: ww.meaning,
          zhMode: false,
          signal: controller.signal,
          onDelta: (partial) => {
            if (currentAiKey !== k) return;
            aiStreamCache.set(k, partial);
            send('ai:delta', { key: k, text: partial });
          }
        });
        currentAbort = null;

        const cur = store.words[k];
        if (!cur || cur.deleted) {
          // 生成过程中词被删了：什么都不保存
          continue;
        }
        if (res.ok) {
          cur.aiNote = res.text;
          cur.updatedAt = Date.now();
          forcedAi.delete(k);
          resetAiRetry(k);
          aiStreamCache.delete(k);
          ok = true;
          saveNow();
          scheduleSync(1500);
          send('ai:done', { key: k, text: res.text });
        } else if (res.aborted) {
          aiStreamCache.delete(k);
        } else {
          errMsg = res.error || 'AI 生成失败';
        }
      } catch (e) {
        currentAbort = null;
        errMsg = 'AI 生成失败：' + (e && e.message ? e.message : '未知错误');
      }

      const cur2 = store.words[k];
      if (!ok) {
        aiStreamCache.delete(k);
        if (cur2 && !cur2.deleted && errMsg) {
          aiErrors.set(k, errMsg);
          scheduleAiAutoRetry(k, errMsg);
          send('ai:error', { key: k, error: errMsg, retryCount: aiRetryCount.get(k) || 0 });
        }
      }
      currentAiKey = null;
      currentAbort = null;
      pushState(true);
      await sleep(250);
    }
  } finally {
    aiBusy = false;
    currentAiKey = null;
    currentAbort = null;
  }
}

// 搜索页的临时 AI 讲解（不写入单词本，除非该词已收藏）
let searchAbort = null;
let searchCurrentKey = null;
const searchAiCache = new Map(); // key -> 完整讲解文本

ipcMain.handle('search:ai', async (_e, args) => {
  const { reqId, word, meaning, zhMode, force } = args || {};
  const key = keyOf(word);
  if (!key) return { ok: false, error: '没有要查询的内容' };

  if (!zhMode && !force) {
    const w = store.words[key];
    if (w && !w.deleted && ai.isFreshNote(w.aiNote || '')) {
      return { ok: true, text: w.aiNote, saved: true };
    }
  }
  if (!hasAiKey()) return { ok: false, error: 'NO_KEY' };

  if (searchAbort) { try { searchAbort.abort(); } catch (_) { /* ignore */ } }
  const controller = new AbortController();
  searchAbort = controller;
  searchCurrentKey = zhMode ? '' : key;

  const res = await ai.streamExplain({
    base: store.settings.ai.base,
    key: store.settings.ai.key,
    model: store.settings.ai.model,
    word,
    meaning: meaning || '',
    zhMode: !!zhMode,
    signal: controller.signal,
    onDelta: (partial) => send('search-ai:delta', { reqId, text: partial })
  });
  if (searchAbort === controller) { searchAbort = null; searchCurrentKey = null; }
  if (res.ok) {
    searchAiCache.set((zhMode ? 'zh:' : '') + key, res.text);
    if (!zhMode) {
      const w = store.words[key];
      if (w && !w.deleted && !ai.isFreshNote(w.aiNote || '')) {
        w.aiNote = res.text;
        w.updatedAt = Date.now();
        saveNow();
        scheduleSync(1500);
        pushState(true);
      }
    }
    return { ok: true, text: res.text };
  }
  if (res.aborted) return { ok: false, aborted: true, error: '已取消' };
  return { ok: false, error: res.error || 'AI 生成失败' };
});

ipcMain.handle('search:cancelAi', () => {
  if (searchAbort) { try { searchAbort.abort(); } catch (_) { /* ignore */ } }
  searchAbort = null;
  searchCurrentKey = null;
  return { ok: true };
});

// ============================ 云同步（坚果云 WebDAV） ============================

let syncing = false;
let syncPending = false;
let syncTimer = null;
let syncRetryCount = 0;

function syncConfigured() {
  const cfg = store.settings.webdav;
  return !!(cfg.user && cfg.user.trim() && cfg.pass && cfg.pass.trim());
}

function buildLocalDoc() {
  return {
    app: 'taotao-wordbook',
    version: 1,
    updatedAt: Date.now(),
    words: Object.values(store.words).map((w) => syncLib.normalizeWord(w)),
    stats: { days: store.stats.days || {} }
  };
}

function applyMergedDoc(doc) {
  const map = {};
  for (const raw of doc.words || []) {
    if (!raw || !raw.word) continue;
    const n = syncLib.normalizeWord(raw);
    const k = keyOf(n.word);
    if (!k) continue;
    map[k] = { key: k, ...n };
  }
  store.words = map;
  store.stats = { days: (doc.stats && doc.stats.days) || {} };
}

function emitSyncStatus() {
  send('sync:status', {
    syncing,
    configured: syncConfigured(),
    lastSyncAt: store.lastSyncAt,
    lastSyncOk: store.lastSyncOk,
    lastSyncMsg: store.lastSyncMsg
  });
}

function scheduleSync(delay = 2000) {
  if (!syncConfigured()) return;
  if (syncing) { syncPending = true; return; }
  if (syncTimer) clearTimeout(syncTimer);
  syncTimer = setTimeout(() => {
    syncTimer = null;
    doSync('change').catch(() => {});
  }, delay);
}

async function doSync(reason = 'manual') {
  if (!syncConfigured()) {
    return { ok: false, error: '还没配置坚果云同步账号' };
  }
  if (syncing) { syncPending = true; return { ok: false, pending: true }; }
  syncing = true;
  emitSyncStatus();
  let result = { ok: false };
  try {
    const { user, pass } = store.settings.webdav;
    const remote = await syncLib.webdavGet(user.trim(), pass.trim(), SYNC_URL);

    // —— 同步临界区（中间没有 await，避免和本地改动打架）——
    const localDoc = buildLocalDoc();
    let merged;
    if (remote.exists && remote.doc) merged = syncLib.mergeDocs(localDoc, remote.doc);
    else merged = localDoc;
    applyMergedDoc(merged);
    const outDoc = buildLocalDoc();
    // ——————————————————————————————————————

    saveNow();
    pushState(true);
    kickDictQueue();
    kickAiQueue();

    try {
      await syncLib.webdavPut(user.trim(), pass.trim(), outDoc, SYNC_URL);
      store.lastSyncAt = Date.now();
      store.lastSyncOk = true;
      store.lastSyncMsg = '同步成功';
      syncRetryCount = 0;
      result = { ok: true };
    } catch (e) {
      store.lastSyncAt = Date.now();
      store.lastSyncOk = false;
      store.lastSyncMsg = e.message || '上传失败';
      syncRetryCount++;
      result = { ok: false, error: store.lastSyncMsg };
    }
  } catch (e) {
    store.lastSyncAt = Date.now();
    store.lastSyncOk = false;
    store.lastSyncMsg = e.message || '同步失败';
    syncRetryCount++;
    result = { ok: false, error: store.lastSyncMsg };
  }
  syncing = false;
  saveNow();
  emitSyncStatus();
  pushState(true);

  if (syncPending) {
    syncPending = false;
    setTimeout(() => { doSync('pending').catch(() => {}); }, 300);
  } else if (!result.ok && syncRetryCount > 0 && syncRetryCount <= 2) {
    // 网络抖动：自动再试两次
    setTimeout(() => { doSync('retry').catch(() => {}); }, 8000 * syncRetryCount);
  }
  return result;
}

// ============================ 全局快捷键：划词收录 ============================

let currentHotkey = '';

function sendCtrlC() {
  return new Promise((resolve) => {
    try {
      const vbs = path.join(app.getPath('temp'), 'taotao_wordbook_ctrl_c.vbs');
      fs.writeFileSync(vbs, 'CreateObject("WScript.Shell").SendKeys "^c"\r\n', 'utf8');
      execFile('wscript.exe', ['//nologo', vbs], { windowsHide: true, timeout: 3000 }, (err) => resolve(!err));
    } catch (e) {
      resolve(false);
    }
  });
}

// 注意：新版 Electron（45+）里 clipboard.readText()/writeText() 返回 Promise，必须 await，
// 否则会把 Promise 对象当成文字（显示成 "[object Promise]"）写进单词本。
async function readClipboardText() {
  try {
    const v = clipboard.readText();
    const text = (v && typeof v.then === 'function') ? await v : v;
    return typeof text === 'string' ? text : '';
  } catch (_) {
    return '';
  }
}

async function writeClipboardText(text) {
  try {
    const v = clipboard.writeText(String(text));
    if (v && typeof v.then === 'function') await v;
  } catch (_) { /* ignore */ }
}

async function clearClipboard() {
  try {
    const v = clipboard.clear();
    if (v && typeof v.then === 'function') await v;
  } catch (_) { /* ignore */ }
}

async function handleHotkey() {
  // 本窗口在前台时不拦截（在应用内复制文字不受影响）
  if (mainWindow && !mainWindow.isDestroyed() && mainWindow.isFocused()) return;

  console.log('[hotkey] triggered');
  const before = await readClipboardText();
  // 等用户松开 Ctrl / Shift，否则模拟的 Ctrl+C 会带上 Shift 变成 Ctrl+Shift+C，Obsidian 这类软件里就复制不到
  await sleep(160);
  await clearClipboard();
  const sent = await sendCtrlC();
  // 模拟按键是另起进程发的，Obsidian 处理复制也要一点时间：轮询剪贴板最多等 1.6 秒，别只等 180ms
  let text = '';
  const deadline = Date.now() + 1600;
  while (Date.now() < deadline) {
    await sleep(60);
    text = await readClipboardText();
    if (text && text.trim()) break;
  }
  // 还原剪贴板原来的内容
  if (before) await writeClipboardText(before);
  else await clearClipboard();
  console.log('[hotkey] copied chars:', text.length);

  if (!sent) {
    notify('划词收录失败', '没能向当前窗口发送复制指令，请再试一次');
    return;
  }
  text = normalizeIncoming(text);
  if (!text) {
    notify('没读到选中的文字', '请先在其它软件里拖选文字，再按快捷键');
    return;
  }
  if (text.length > MAX_ADD_LENGTH) {
    notify('选中的内容太长了', `划词收录最多 ${MAX_ADD_LENGTH} 个字符，挑个单词或短句吧`);
    return;
  }
  const res = addWord(text);
  const clip = (s, n) => (s.length > n ? s.slice(0, n) + '…' : s);
  if (res.ok) {
    notify('已收进单词本：' + clip(res.word, 40), '后台会自动查释义并生成 AI 讲解');
  } else if (res.existed) {
    notify('单词本里已经有这个词了：' + clip(res.word, 40), '打开涛涛单词就能看到');
  } else {
    notify('没收进去', res.error || '');
  }
}

function registerHotkey(accel) {
  const handler = () => { handleHotkey().catch((e) => console.error('划词收录异常：', e)); };
  const prev = currentHotkey;
  if (prev) { try { globalShortcut.unregister(prev); } catch (_) { /* ignore */ } }
  let ok = false;
  try { ok = globalShortcut.register(accel, handler); } catch (e) { ok = false; }
  console.log('[hotkey] register', accel, ok);
  if (ok) {
    currentHotkey = accel;
    return true;
  }
  currentHotkey = '';
  if (prev) {
    try {
      if (globalShortcut.register(prev, handler)) currentHotkey = prev;
    } catch (_) { /* ignore */ }
  }
  return false;
}

// ============================ 渲染进程状态 ============================

function toPublicWord(w) {
  const out = {
    key: w.key,
    word: w.word,
    phonetic: w.phonetic || '',
    meaning: w.meaning || '',
    example: w.example || '',
    exampleZh: w.exampleZh || '',
    synonyms: w.synonyms || '',
    forms: w.forms || '',
    aiNote: w.aiNote || '',
    createdAt: w.createdAt || 0,
    updatedAt: w.updatedAt || 0
  };
  const st = getAiStatus(w.key);
  out.aiStatus = st;
  if (st === 'generating') out.aiPartial = aiStreamCache.get(w.key) || '';
  if (st === 'error') out.aiError = aiErrors.get(w.key) || '';
  out.aiRetryCount = aiRetryCount.get(w.key) || 0;
  out.aiRetryNextAt = aiRetryNextAt.get(w.key) || 0;
  return out;
}

function publicState() {
  const alive = Object.values(store.words).filter((w) => w && !w.deleted).map(toPublicWord);
  const aiCfg = store.settings.ai;
  const wd = store.settings.webdav;
  return {
    words: alive,
    stats: computeStats(),
    settings: {
      theme: store.settings.theme,
      sort: store.settings.sort,
      hotkey: store.settings.hotkey,
      ai: { base: aiCfg.base, model: aiCfg.model, hasKey: hasAiKey(), presets: ai.PRESETS },
      webdav: { user: wd.user, hasPass: !!wd.pass, configured: syncConfigured(), url: SYNC_URL }
    },
    sync: {
      syncing,
      configured: syncConfigured(),
      lastSyncAt: store.lastSyncAt,
      lastSyncOk: store.lastSyncOk,
      lastSyncMsg: store.lastSyncMsg
    },
    meta: {
      version: APP_VERSION,
      hotkeyRegistered: currentHotkey === store.settings.hotkey && !!currentHotkey,
      quote: currentQuote,
      deviceIdHint: store.deviceId.slice(0, 4)
    }
  };
}

let pushQueued = false;
function pushState(immediate = false) {
  if (immediate) {
    pushQueued = false;
    send('state:push', publicState());
    return;
  }
  if (pushQueued) return;
  pushQueued = true;
  setTimeout(() => {
    pushQueued = false;
    send('state:push', publicState());
  }, 60);
}

// ============================ IPC ============================

ipcMain.handle('app:getState', () => publicState());

ipcMain.handle('word:add', (_e, text) => addWord(text));
ipcMain.handle('word:delete', (_e, key) => deleteWord(key));

ipcMain.handle('word:regenerate', (_e, key) => {
  const k = keyOf(key);
  const w = store.words[k];
  if (!w || w.deleted) return { ok: false, error: '词条不存在' };
  if (!hasAiKey()) return { ok: false, error: 'NO_KEY' };
  if (currentAiKey === k) return { ok: false, error: '正在生成中，稍等' };
  forcedAi.add(k);
  aiErrors.delete(k);
  resetAiRetry(k); // 手动点「重新生成」当作重新开始，退避间隔从头算
  if (!aiQueue.includes(k)) aiQueue.push(k);
  pushState(true);
  if (!aiBusy) processAiQueue().catch(() => { aiBusy = false; });
  return { ok: true };
});

ipcMain.handle('word:favorite', (_e, args) => {
  const { word, entry, aiNote } = args || {};
  return favoriteFromEntry(word, entry, aiNote);
});

ipcMain.handle('stats:mark', (_e, word) => { markStudied(word); return { ok: true }; });

ipcMain.handle('quote:next', () => {
  pickQuote(true);
  pushState(true);
  return currentQuote;
});

ipcMain.handle('dict:lookup', async (_e, word) => {
  try {
    const w = String(word || '').trim();
    const entry = await dictionary.lookup(w);
    if (entry && !(entry.forms && entry.forms.length) && Array.isArray(entry.posTags) && entry.posTags.length) {
      entry.formsSuggested = wordforms.forWord(w, entry.posTags);
    }
    return entry;
  } catch (e) {
    return null;
  }
});

ipcMain.handle('dict:suggest', async (_e, q) => {
  try { return await dictionary.suggest(String(q || ''), 10); } catch (e) { return []; }
});

ipcMain.handle('dict:suggestZh', async (_e, q) => {
  try { return await dictionary.suggestZh(String(q || ''), 18); } catch (e) { return []; }
});

ipcMain.handle('settings:saveAI', (_e, cfg) => {
  const base = String(cfg?.base || '').trim() || ai.DEFAULT_BASE;
  const model = String(cfg?.model || '').trim() || ai.DEFAULT_MODEL;
  // key 传 undefined 表示「没改」；传空字符串才是清空
  const key = cfg?.key === undefined ? store.settings.ai.key : String(cfg.key).trim();
  store.settings.ai = { base: base.replace(/\/+$/, ''), model, key };
  // 换了配置：之前的失败结果都清掉，队列重新排一遍
  resetAllAiRetries();
  aiErrors.clear();
  forcedAi.clear();
  aiQueue = [];
  saveNow();
  pushState(true);
  kickAiQueue();
  return { ok: true };
});

ipcMain.handle('settings:saveSync', async (_e, cfg) => {
  const user = String(cfg?.user || '').trim();
  const pass = cfg?.pass !== undefined && cfg?.pass !== null && String(cfg.pass) !== '' ? String(cfg.pass).trim() : store.settings.webdav.pass;
  store.settings.webdav = { user, pass: pass || '' };
  saveNow();
  pushState(true);
  if (!user || !pass) {
    return { ok: false, error: '请把坚果云账号和应用密码都填上' };
  }
  const res = await doSync('manual');
  return res;
});

ipcMain.handle('settings:set', (_e, patch) => {
  const out = { ok: true };
  if (!patch || typeof patch !== 'object') return out;
  if (['system', 'light', 'dark'].includes(patch.theme)) {
    store.settings.theme = patch.theme;
    nativeTheme.themeSource = patch.theme;
  }
  if (['time_desc', 'time_asc', 'alpha_asc'].includes(patch.sort)) {
    store.settings.sort = patch.sort;
  }
  if (typeof patch.hotkey === 'string' && patch.hotkey.trim()) {
    const hk = patch.hotkey.trim();
    if (hk === currentHotkey) {
      out.hotkeyOk = true;
      out.hotkey = hk;
    } else {
      const ok = registerHotkey(hk);
      if (ok) store.settings.hotkey = hk;
      out.hotkeyOk = ok;
      out.hotkey = store.settings.hotkey;
      if (!ok) out.hotkeyError = `快捷键 ${hk} 已被其它软件占用，没改成`;
    }
  }
  save();
  pushState(true);
  return out;
});

ipcMain.handle('sync:now', async () => {
  if (!syncConfigured()) return { ok: false, error: '还没配置坚果云同步账号' };
  return await doSync('manual');
});

ipcMain.handle('app:openExternal', (_e, url) => {
  if (typeof url === 'string' && /^https:\/\//i.test(url)) shell.openExternal(url);
  return { ok: true };
});

// ============================ 应用生命周期 ============================

const gotLock = app.requestSingleInstanceLock();
if (!gotLock) {
  app.quit();
} else {
  app.on('second-instance', () => { showMainWindow(); });

  app.whenReady().then(() => {
    loadStore();
    nativeTheme.themeSource = store.settings.theme || 'system';
    pickQuote(false);

    createWindow();
    createTray();

    const hk = store.settings.hotkey || 'Ctrl+Shift+Z';
    const ok = registerHotkey(hk);
    if (!ok) {
      // 默认快捷键被占用：尝试备选，并提示用户
      const fallback = 'Ctrl+Alt+Z';
      if (registerHotkey(fallback)) {
        store.settings.hotkey = fallback;
        save();
        setTimeout(() => toast(`${hk} 已被其它软件占用，已改用 ${fallback}，可在设置里修改`, 'warn'), 2500);
      } else {
        setTimeout(() => toast(`全局快捷键 ${hk} 被占用，划词收录暂不可用，可到设置里换一个`, 'warn'), 2500);
      }
    }

    setTimeout(() => {
      if (syncConfigured()) doSync('start').catch(() => {});
    }, 1500);

    setTimeout(() => { kickAiQueue(); }, 1200);

    setInterval(() => {
      if (syncConfigured() && !syncing) doSync('timer').catch(() => {});
    }, 5 * 60 * 1000);

    mainWindow.webContents.once('did-finish-load', () => {
      pushState(true);
    });
  });

  app.on('before-quit', () => {
    isQuitting = true;
    saveNow();
  });

  app.on('will-quit', () => {
    try { globalShortcut.unregisterAll(); } catch (_) { /* ignore */ }
    saveNow();
  });

  app.on('window-all-closed', () => {
    // 窗口只是隐藏到托盘，不退出
  });
}

process.on('uncaughtException', (err) => {
  console.error('未捕获异常：', err);
});
process.on('unhandledRejection', (err) => {
  console.error('未处理的 Promise 异常：', err);
});
