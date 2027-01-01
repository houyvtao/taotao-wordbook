'use strict';
/* 涛涛单词 · 桌面端渲染层 */

const $ = (sel, root = document) => root.querySelector(sel);
const $$ = (sel, root = document) => Array.from(root.querySelectorAll(sel));
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const keyOf = (s) => String(s || '').trim().replace(/\s+/g, ' ').toLowerCase();
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const I = {
  speaker: '<svg viewBox="0 0 24 24"><path d="M4 9.5v5h3.5L12 18V6L7.5 9.5z"/><path d="M15.5 9a4.2 4.2 0 0 1 0 6"/><path d="M18 6.5a8 8 0 0 1 0 11"/></svg>',
  refresh: '<svg viewBox="0 0 24 24"><path d="M20 11a8 8 0 0 0-14.3-4.3L4 8"/><path d="M4 13a8 8 0 0 0 14.3 4.3L20 16"/><path d="M4 4v4h4"/><path d="M20 20v-4h-4"/></svg>',
  star: '<svg viewBox="0 0 24 24"><path d="M12 3.6l2.6 5.3 5.9.9-4.3 4.1 1 5.8L12 17l-5.2 2.7 1-5.8L3.5 9.8l5.9-.9z"/></svg>',
  starFill: '<svg viewBox="0 0 24 24" style="fill:currentColor"><path d="M12 3.6l2.6 5.3 5.9.9-4.3 4.1 1 5.8L12 17l-5.2 2.7 1-5.8L3.5 9.8l5.9-.9z"/></svg>',
  sparkle: '<svg viewBox="0 0 24 24"><path d="M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8z"/></svg>',
  close: '<svg viewBox="0 0 24 24"><path d="M6 6l12 12M18 6L6 18"/></svg>',
  chevLeft: '<svg viewBox="0 0 24 24"><path d="M15 5l-7 7 7 7"/></svg>',
  chevRight: '<svg viewBox="0 0 24 24"><path d="M9 5l7 7-7 7"/></svg>',
  trash: '<svg viewBox="0 0 24 24"><path d="M4 7h16"/><path d="M10 11v6M14 11v6"/><path d="M6 7l1 13h10l1-13"/><path d="M9 7V4h6v3"/></svg>'
};

/* ============================ 全局状态 ============================ */
let S = { words: [], stats: null, settings: null, sync: null, meta: null };
let mainView = 'words';
let sortMode = 'time_desc';
let selectedKey = null;
let lastDetailKey = null;
let flashKey = null;
let lastWordsSig = '';
let partialAi = new Map();

let searchOpen = false;
let searchState = {
  mode: 'home', // home | suggest | loading | en | zh | notfound
  reqId: 0,
  query: '',
  word: '',
  isZh: false,
  entry: null,
  chips: [],
  aiMeaning: '',
  ai: { status: 'idle', text: '', error: '', saved: false }
};
let aiSugTimer = null;
let aiSugSeq = 0;
let activeSugIndex = -1;
let currentSugList = [];
let searchHistory = [];

let settingsOpen = false;
let capturingHotkey = false;
let confirmResolve = null;

/* ============================ 小工具 ============================ */
const pad2 = (n) => String(n).padStart(2, '0');
function fmtDate(ts) {
  if (!ts) return '';
  const d = new Date(ts);
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`;
}
function fmtDateTime(ts) {
  if (!ts) return '';
  const d = new Date(ts);
  return `${d.getMonth() + 1}月${d.getDate()}日 ${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
}
function fmtSyncTime(ts) {
  if (!ts) return '';
  const d = new Date(ts);
  const now = new Date();
  const same = d.toDateString() === now.toDateString();
  const hm = `${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
  return same ? hm : `${d.getMonth() + 1}/${d.getDate()} ${hm}`;
}
function clip(s, n) {
  s = String(s || '');
  return s.length > n ? s.slice(0, n) + '…' : s;
}

function showToast(msg, type = 'info', ms = 2600) {
  const box = $('#toasts');
  const el = document.createElement('div');
  el.className = 'toast' + (type && type !== 'info' ? ' ' + type : '');
  el.textContent = msg;
  box.appendChild(el);
  setTimeout(() => {
    el.classList.add('out');
    setTimeout(() => el.remove(), 300);
  }, ms);
  while (box.children.length > 4) box.firstChild.remove();
}

/* ============================ 朗读 ============================ */
let audioEl = null;
function speak(text) {
  const t = String(text || '').trim();
  if (!t) return;
  try {
    if (audioEl) { audioEl.pause(); audioEl.src = ''; }
    const url = 'https://dict.youdao.com/dictvoice?audio=' + encodeURIComponent(t.slice(0, 240)) + '&type=2';
    audioEl = new Audio(url);
    audioEl.play().catch(() => fallbackSpeak(t));
  } catch (e) {
    fallbackSpeak(t);
  }
}
function fallbackSpeak(t) {
  try {
    if ('speechSynthesis' in window) {
      const u = new SpeechSynthesisUtterance(t);
      u.lang = 'en-US';
      window.speechSynthesis.cancel();
      window.speechSynthesis.speak(u);
    }
  } catch (e) { /* ignore */ }
}
document.addEventListener('click', (e) => {
  const sp = e.target.closest('.speak-btn.playing');
  if (sp) { if (audioEl) { audioEl.pause(); audioEl.src = ''; } sp.classList.remove('playing'); }
});

/* ============================ 列表辅助 ============================ */
/** 卡片上只留最常见的一两个词性、两三个义项（与手机端同一套算法） */
function briefMeaning(meaning) {
  const lines = String(meaning || '').split('\n').map((s) => s.trim()).filter(Boolean);
  if (!lines.length) return '';
  let sb = '';
  let count = 0;
  for (const line of lines) {
    const m = line.match(/^([a-zA-Z]{1,4}\.)\s*/);
    const pos = m ? m[1].trim() : '';
    const body = m ? line.slice(m[0].length) : line;
    const senses = body.split(/[；;]/).map((s) => s.trim().replace(/…$/, '')).filter(Boolean).map((raw) => {
      const ci = raw.indexOf('：');
      const cs = raw.indexOf(':');
      let cut = -1;
      if (ci > 0) cut = ci;
      if (cs > 0 && (cut < 0 || cs < cut)) cut = cs;
      const core = cut >= 0 ? raw.slice(0, cut).trim() : raw;
      return core || raw;
    });
    for (const s of senses) {
      if (count >= 3 || sb.length >= 20) break;
      if (!sb) {
        if (pos) sb += pos + ' ';
        sb += s;
      } else sb += '；' + s;
      count++;
    }
    if (count >= 3 || sb.length >= 20) break;
  }
  let text = sb.trim();
  if (!text) return '';
  if (text.length > 20) text = text.slice(0, 20).trimEnd().replace(/[；， ]+$/, '') + '…';
  return text;
}

function parseForms(str) {
  try {
    const arr = JSON.parse(str || '[]');
    if (!Array.isArray(arr)) return [];
    return arr.filter((x) => x && x.word).map((x) => ({ label: String(x.label || ''), word: String(x.word) }));
  } catch (e) {
    return [];
  }
}
function parseSynonyms(str) {
  return String(str || '').split(/[,，;；]/).map((s) => s.trim()).filter(Boolean);
}

function sortedWords() {
  const arr = S.words.slice();
  if (sortMode === 'time_asc') arr.sort((a, b) => (a.createdAt || 0) - (b.createdAt || 0));
  else if (sortMode === 'alpha_asc') arr.sort((a, b) => a.word.toLowerCase().localeCompare(b.word.toLowerCase(), 'en') || (b.createdAt || 0) - (a.createdAt || 0));
  else arr.sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0));
  return arr;
}

function wordsSignature() {
  return JSON.stringify(S.words.map((w) => [w.key, w.word, w.phonetic, w.meaning, w.example, w.exampleZh, w.synonyms, w.forms, (w.aiNote || '').length, w.aiStatus, w.aiError || '', w.aiRetryCount || 0, w.createdAt, w.updatedAt]));
}

function aiPillHtml(w) {
  switch (w.aiStatus) {
    case 'generating': return `<span class="ai-pill generating"><i class="pdot"></i>AI 生成中</span>`;
    case 'queued': return `<span class="ai-pill queued">排队中</span>`;
    case 'pending': return `<span class="ai-pill queued">准备中</span>`;
    case 'error': return `<span class="ai-pill error" title="${esc((w.aiError || '') + ((w.aiRetryCount || 0) > 0 ? '（正在自动重试）' : ''))}">${(w.aiRetryCount || 0) > 0 ? '自动重试中' : '待重试'}</span>`;
    case 'done': return `<span class="ai-pill done">AI ✓</span>`;
    case 'nokey': return `<span class="ai-pill">未配 AI</span>`;
    default: return '';
  }
}

/* ============================ 侧栏 & 状态 ============================ */
function renderSidebar() {
  const alive = S.words.length;
  $('#navWordCount').textContent = alive ? String(alive) : '';
  const sy = S.sync || {};
  const dot = $('#syncDot');
  const text = $('#syncChipText');
  const chip = $('#syncChip');
  chip.title = '点击立即同步';
  if (sy.syncing) {
    dot.className = 'dot busy';
    text.textContent = '同步中…';
  } else if (!sy.configured) {
    dot.className = 'dot off';
    text.textContent = '云同步未设置 · 点此配置';
  } else if (sy.lastSyncOk && sy.lastSyncAt) {
    dot.className = 'dot ok';
    text.textContent = '已同步 · ' + fmtSyncTime(sy.lastSyncAt);
  } else if (sy.lastSyncOk) {
    dot.className = 'dot ok';
    text.textContent = '已配置 · 等待同步';
  } else {
    dot.className = 'dot err';
    text.textContent = '同步失败 · 点此重试';
    chip.title = sy.lastSyncMsg || '';
  }
  if (S.meta && S.meta.hotkey) $('#hotkeyHint').textContent = S.meta.hotkey;
}

function applyState(s) {
  if (!s) return;
  S = s;
  if (S.settings) {
    sortMode = S.settings.sort || sortMode;
    const sel = $('#sortSelect');
    if (sel.value !== sortMode) sel.value = sortMode;
  }
  renderSidebar();
  if (wordsSignature() !== lastWordsSig) renderWordList();
  if (selectedKey) {
    const still = S.words.some((w) => w.key === selectedKey);
    if (!still) closeDetail();
    else renderDetail();
  }
  if (mainView === 'stats') renderStats();

  // 搜索页里的「已收藏」状态跟随单词本变化
  if (searchOpen && (searchState.mode === 'en')) {
    const btn = document.getElementById('searchFavBtn');
    if (btn) {
      const inBook = S.words.some((w) => w.key === keyOf(searchState.word));
      if ((btn.dataset.inbook === '1') !== inBook) renderSearchResult();
    }
  }
  if (settingsOpen) refreshSettingsDynamic();
}

/* ============================ 单词本列表 ============================ */
function renderWordList() {
  const list = $('#wordList');
  const words = sortedWords();
  $('#wordCountText').textContent = `共 ${words.length} 个词`;
  $('#emptyState').classList.toggle('hidden', words.length > 0);
  const prevScroll = list.scrollTop;
  list.innerHTML = words.map((w) => {
    return `<div class="word-row${w.key === selectedKey ? ' selected' : ''}" data-key="${esc(w.key)}">
      <div class="row-main">
        <div class="row-word"><span class="w">${esc(w.word)}</span>${w.phonetic ? `<span class="row-phonetic">${esc(w.phonetic)}</span>` : ''}</div>
      </div>
      <div class="row-side">
        ${aiPillHtml(w)}
        <button class="speak-btn" data-speak="${esc(w.word)}" title="朗读">${I.speaker}</button>
      </div>
    </div>`;
  }).join('');
  list.scrollTop = prevScroll;
  lastWordsSig = wordsSignature();
  closeRowMenu();

  if (flashKey) {
    const row = list.querySelector(`[data-key="${CSS.escape(flashKey)}"]`);
    if (row) {
      row.classList.add('flash');
      row.scrollIntoView({ block: 'nearest' });
      flashKey = null;
    }
  }
}

function selectWord(key) {
  selectedKey = key;
  partialAi.delete(key);
  lastDetailKey = null;
  $('#wordsLayout').classList.add('panel-open');
  $('#detailPanel').setAttribute('aria-hidden', 'false');
  renderWordList();
  renderDetail();
  api.markStudied(key);
}

function closeDetail() {
  selectedKey = null;
  lastDetailKey = null;
  $('#wordsLayout').classList.remove('panel-open');
  $('#detailPanel').setAttribute('aria-hidden', 'true');
  $('#detailInner').innerHTML = '';
  renderWordList();
}

/* ============================ 通用内容块 ============================ */
function exampleHtml(en, zh) {
  if (!en) return '';
  return `<div class="block">
    <div class="block-title">例句<span class="line"></span></div>
    <div class="example-card">
      <div class="example-texts">
        <div class="example-en">${esc(en)}</div>
        ${zh ? `<div class="example-zh">${esc(zh)}</div>` : ''}
      </div>
      <button class="speak-btn" data-speak="${esc(en)}" title="朗读例句">${I.speaker}</button>
    </div>
  </div>`;
}

function formsHtml(forms) {
  if (!forms || !forms.length) return '';
  return `<div class="block">
    <div class="block-title">词形变化<span class="line"></span></div>
    <div class="forms-wrap">${forms.map((f) => `<button class="form-chip" data-speak="${esc(f.word)}"><b>${esc(f.word)}</b><span>${esc(f.label || '')}</span></button>`).join('')}</div>
  </div>`;
}

function synsHtml(syns, clickable = true) {
  if (!syns || !syns.length) return '';
  return `<div class="block">
    <div class="block-title">近义词<span class="line"></span></div>
    <div class="forms-wrap">${syns.map((s) => `<button class="form-chip" ${clickable ? `data-search-term="${esc(s)}"` : ''} style="background:var(--syn-bg);color:var(--syn-text)"><b>${esc(s)}</b></button>`).join('')}</div>
  </div>`;
}

function meaningHtml(text, placeholder, placeholderClickable) {
  const t = String(text || '').trim();
  if (t) return `<div class="meaning-text">${esc(t)}</div>`;
  if (!placeholder) return '';
  return `<div class="placeholder-text${placeholderClickable ? ' link' : ''}"${placeholderClickable ? ' data-open-settings' : ''}>${esc(placeholder)}</div>`;
}

/* ============================ 详情栏 ============================ */
function detailAiHtml(w) {
  const st = w.aiStatus;
  const partial = partialAi.has(w.key) ? partialAi.get(w.key) : (w.aiPartial || '');
  let body = '';
  if (st === 'generating') {
    if (partial) body = `<div class="ai-text" id="detailAiText">${esc(partial)}<span class="cursor"></span></div>`;
    else body = `<div class="ai-status-line"><span class="pdot"></span>AI 正在生成讲解，出一点显示一点…</div>`;
  } else if (st === 'queued' || st === 'pending') {
    body = `<div class="ai-status-line"><span class="pdot"></span>已排队，前一个讲完马上开始…</div>`;
  } else if (st === 'error') {
    const rc = w.aiRetryCount || 0;
    body = `<div class="ai-status-line error">${esc(w.aiError || '生成失败')}</div>
      <div class="placeholder-text" style="margin-top:6px">${rc > 0
        ? `正在自动重试（第 ${rc} 次），不用管它，成功后会自动保存；也可以点右上角「重新生成」马上再试。`
        : '点右上角「重新生成」再试一次。'}</div>`;
  } else if (st === 'nokey') {
    body = `<div class="placeholder-text link" data-open-settings>还没有配置 AI 讲解 → 点这里去设置里填一个免费的智谱 API Key</div>`;
  } else if (w.aiNote) {
    body = `<div class="ai-text" id="detailAiText">${esc(w.aiNote)}</div>`;
  } else {
    body = `<div class="ai-status-line"><span class="pdot"></span>准备生成…</div>`;
  }
  const canRegen = (st === 'done' || st === 'error') && S.settings && S.settings.ai.hasKey;
  const regen = canRegen ? `<button class="link-btn" data-regen="${esc(w.key)}" title="重新生成">${I.refresh}重新生成</button>` : '';
  return `<div class="block">
    <div class="ai-card">
      <div class="ai-head">
        <div class="ai-title">${I.sparkle}AI 讲解<small>雅思 8 分标准</small></div>
        ${regen}
      </div>
      ${body}
      ${w.aiNote && st !== 'error' ? `<div class="ai-footnote">AI 生成，仅供学习参考${w.updatedAt ? ' · 更新于 ' + esc(fmtDateTime(w.updatedAt)) : ''}</div>` : ''}
    </div>
  </div>`;
}

function renderDetail() {
  const w = S.words.find((x) => x.key === selectedKey);
  if (!w) return;
  const inner = $('#detailInner');
  const prevBody = inner.querySelector('.detail-body');
  const keepScroll = lastDetailKey === w.key && prevBody ? prevBody.scrollTop : 0;
  const isSentence = w.word.includes(' ');
  const forms = parseForms(w.forms);
  const syns = parseSynonyms(w.synonyms);
  const gen = w.aiStatus === 'generating' || w.aiStatus === 'queued' || w.aiStatus === 'pending';

  let meaningPlaceholder = '';
  if (!(w.meaning || '').trim()) {
    if (gen) meaningPlaceholder = '正在查词典，稍等…';
    else if (w.aiStatus === 'nokey') meaningPlaceholder = '还没有查到释义。配好 AI 后收词会自动查词典，也可以重新收一次。';
    else meaningPlaceholder = '暂时没有查到释义';
  }

  inner.innerHTML = `
    <div class="detail-head">
      <div class="detail-head-main">
        <div class="detail-word${isSentence ? ' sentence' : ''}">${esc(w.word)}</div>
        <div class="detail-phonetic-row">
          ${w.phonetic ? `<span class="phonetic">${esc(w.phonetic)}</span>` : ''}
          <button class="speak-btn" data-speak="${esc(w.word)}">${I.speaker}朗读</button>
          <span class="detail-meta">收录于 ${esc(fmtDate(w.createdAt))}</span>
        </div>
      </div>
      <button class="icon-btn" id="detailClose" title="关闭 (Esc)">${I.close}</button>
    </div>
    <div class="detail-body">
      <div class="block">
        <div class="block-title">释义<span class="line"></span></div>
        ${meaningHtml(w.meaning, meaningPlaceholder, false)}
      </div>
      ${exampleHtml(w.example, w.exampleZh)}
      ${formsHtml(forms)}
      ${synsHtml(syns)}
      ${detailAiHtml(w)}
    </div>
    <div class="detail-foot">
      <button class="btn danger grow" id="detailDelete">${I.trash}学会了，删掉</button>
    </div>
  `;
  lastDetailKey = w.key;
  const nb = inner.querySelector('.detail-body');
  if (nb) nb.scrollTop = keepScroll;
}

async function handleDeleteSelected() {
  const w = S.words.find((x) => x.key === selectedKey);
  if (!w) return;
  deleteWordNow(w.key, w.word);
}

async function deleteWordNow(key, word) {
  if (!key) return;
  const r = await api.deleteWord(key);
  if (r && r.ok) {
    showToast(`学会了，已删掉「${clip(word, 24)}」`, 'ok');
    if (selectedKey === key) closeDetail();
  } else {
    showToast((r && r.error) || '删除失败', 'error');
  }
}

/* ============================ 列表右键菜单 ============================ */
let rowMenuKey = null;
function closeRowMenu() {
  const menu = $('#rowMenu');
  if (!menu) return;
  menu.classList.add('hidden');
  rowMenuKey = null;
}
function openRowMenu(x, y, key) {
  const menu = $('#rowMenu');
  if (!menu) return;
  rowMenuKey = key;
  menu.classList.remove('hidden');
  const mw = menu.offsetWidth || 160;
  const mh = menu.offsetHeight || 44;
  const px = Math.max(8, Math.min(x, window.innerWidth - mw - 8));
  const py = Math.max(8, Math.min(y, window.innerHeight - mh - 8));
  menu.style.left = px + 'px';
  menu.style.top = py + 'px';
}

/* ============================ 确认框 ============================ */
function confirmDialog(text, sub) {
  $('#confirmText').innerHTML = esc(text) + (sub ? `<small>${esc(sub)}</small>` : '');
  $('#confirmOverlay').classList.remove('hidden');
  return new Promise((resolve) => { confirmResolve = resolve; });
}
function finishConfirm(val) {
  $('#confirmOverlay').classList.add('hidden');
  const r = confirmResolve;
  confirmResolve = null;
  if (r) r(val);
}

/* ============================ 统计页 ============================ */
const CAL_MONTH_NAMES = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
const CAL_WEEKDAYS = ['MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT', 'SUN'];
let calViewYear = null;
let calViewMonth = null;

function renderStats() {
  const st = S.stats;
  if (!st) return;
  const q = (S.meta && S.meta.quote) || { text: '', original: '', author: '' };
  const week = st.week || [];
  const signedThisWeek = week.filter((d) => d.signed).length;

  const now = new Date();
  const todayY = now.getFullYear();
  const todayM = now.getMonth();
  const todayD = now.getDate();
  if (calViewYear == null || calViewMonth == null) {
    calViewYear = todayY;
    calViewMonth = todayM;
  }
  const firstDow = (new Date(calViewYear, calViewMonth, 1).getDay() + 6) % 7; // 周一 = 0
  const daysInMonth = new Date(calViewYear, calViewMonth + 1, 0).getDate();
  const dayCounts = st.dayCounts || {};
  const todayStart = new Date(todayY, todayM, todayD).getTime();
  let signedMonth = 0;
  let wordsMonth = 0;
  const calCells = [];
  for (let i = 0; i < firstDow; i++) calCells.push('<div class="cal-cell empty"></div>');
  for (let d = 1; d <= daysInMonth; d++) {
    const k = `${calViewYear}-${pad2(calViewMonth + 1)}-${pad2(d)}`;
    const cnt = dayCounts[k] || 0;
    const signed = cnt > 0;
    if (signed) { signedMonth++; wordsMonth += cnt; }
    const isToday = calViewYear === todayY && calViewMonth === todayM && d === todayD;
    const isFuture = new Date(calViewYear, calViewMonth, d).getTime() > todayStart;
    calCells.push(`<div class="cal-cell${signed ? ' signed' : ''}${isToday ? ' today' : ''}${isFuture ? ' future' : ''}" title="${k}${signed ? ' · 学了 ' + cnt + ' 个词' : ''}">
      <div class="cal-day-num">${d}</div>
      <div class="cal-day-count">${signed ? cnt + ' 词' : (isToday ? '今天' : '')}</div>
    </div>`);
  }
  const totalCells = Math.ceil((firstDow + daysInMonth) / 7) * 7;
  for (let i = firstDow + daysInMonth; i < totalCells; i++) calCells.push('<div class="cal-cell empty"></div>');
  const isThisMonth = calViewYear === todayY && calViewMonth === todayM;

  const hours = Math.floor(st.totalMinutes / 60);
  const mins = st.totalMinutes % 60;
  const totalSub = st.totalMinutes >= 60 ? `约 ${hours} 小时 ${mins} 分钟` : (st.totalMinutes > 0 ? '不到 1 小时，慢慢攒' : '刚开始，慢慢来');

  const scroller = $('#statsScroll');
  const prevScroll = scroller ? scroller.scrollTop : 0;
  $('#statsScroll').innerHTML = `
    <div class="stats-inner">
      <div class="stats-title"><h1>统计</h1><span class="muted">每天学一点，日历会记住</span></div>

      <div class="quote-card">
        <button class="quote-btn" id="quoteBtn">${I.refresh}换一句</button>
        <div class="quote-text">“${esc(q.text || '')}”</div>
        ${q.original ? `<div class="quote-original">${esc(q.original)}</div>` : ''}
        ${q.author ? `<div class="quote-author">—— ${esc(q.author)}</div>` : ''}
        <div class="mark">”</div>
      </div>

      <div class="stat-grid">
        <div class="stat-card">
          <div class="stat-label">今日学习</div>
          <div class="stat-value">${st.todayWords}<small>个词</small></div>
          <div class="stat-sub">累计学过 ${st.totalWords} 个词</div>
        </div>
        <div class="stat-card">
          <div class="stat-label">今日时长</div>
          <div class="stat-value">${st.todayMinutes}<small>分钟</small></div>
          <div class="stat-sub">窗口开着、正在用的时候才计时</div>
        </div>
        <div class="stat-card">
          <div class="stat-label">连续签到</div>
          <div class="stat-value">${st.streak}<small>天</small></div>
          <div class="stat-sub">本周 ${signedThisWeek} 天 · 本月 ${signedMonth} 天</div>
        </div>
        <div class="stat-card">
          <div class="stat-label">累计学习</div>
          <div class="stat-value">${st.totalMinutes}<small>分钟</small></div>
          <div class="stat-sub">${esc(totalSub)}</div>
        </div>
      </div>

      <div class="cal-card">
        <div class="cal-head">
          <div class="cal-title">签到日历</div>
          <div class="cal-streak">已连续签到 <b>${st.streak}</b> 天</div>
        </div>
        <div class="cal-toolbar">
          <div class="cal-nav">
            <button class="cal-arrow" data-cal-nav="-1" title="上个月" aria-label="上个月">${I.chevLeft}</button>
            <div class="cal-month"><span class="cal-month-name">${CAL_MONTH_NAMES[calViewMonth]}</span> <span class="cal-year">${calViewYear}</span></div>
            <button class="cal-arrow" data-cal-nav="1" title="下个月" aria-label="下个月">${I.chevRight}</button>
          </div>
          <div class="cal-month-meta">本月签到 <b>${signedMonth}</b> 天 · <b>${wordsMonth}</b> 词${isThisMonth ? '' : '<button class="cal-today-btn" data-cal-today="1">回到本月</button>'}</div>
        </div>
        <div class="cal-week-row">${CAL_WEEKDAYS.map((w) => `<div class="cal-week-day">${w}</div>`).join('')}</div>
        <div class="cal-grid cal-month-grid">${calCells.join('')}</div>
        <div class="cal-foot">今天学了 ${st.todayWords} 个词${st.todayWords === 0 && st.streak === 0 ? '，收一个词就算今天签到了' : ''}。某天收过词或复习过词，那天就会点亮（手机和电脑的统计同步合并）。</div>
      </div>
    </div>`;
  if (scroller) scroller.scrollTop = prevScroll;
}

/* ============================ 搜索 ============================ */
function loadHistory() {
  try {
    const arr = JSON.parse(localStorage.getItem('taotao.searchHistory') || '[]');
    searchHistory = Array.isArray(arr) ? arr.filter((x) => typeof x === 'string').slice(0, 20) : [];
  } catch (e) { searchHistory = []; }
}
function pushHistory(q) {
  q = String(q || '').trim();
  if (!q) return;
  searchHistory = [q, ...searchHistory.filter((x) => x !== q)].slice(0, 20);
  try { localStorage.setItem('taotao.searchHistory', JSON.stringify(searchHistory)); } catch (e) { /* ignore */ }
}
function renderHistory() {
  const box = $('#historyChips');
  if (!searchHistory.length) {
    box.innerHTML = '<span class="empty-history">还没有搜过词，输入一个单词试试，比如 serendipity</span>';
    return;
  }
  box.innerHTML = searchHistory.map((q) => `<button class="chip" data-history="${esc(q)}">${esc(q)}</button>`).join('');
}

function showSearchHome() {
  searchState.mode = 'home';
  $('#suggestPanel').classList.add('hidden');
  $('#searchResult').classList.add('hidden');
  $('#searchHome').classList.remove('hidden');
  renderHistory();
}
function hideSearchHome() { $('#searchHome').classList.add('hidden'); }
function hideSuggest() {
  $('#suggestPanel').classList.add('hidden');
  $('#suggestPanel').innerHTML = '';
  activeSugIndex = -1;
  currentSugList = [];
}
function showSearchLoading(q) {
  hideSuggest(); hideSearchHome();
  const r = $('#searchResult');
  r.classList.remove('hidden');
  r.innerHTML = `<div class="search-loading"><div class="spinner"></div>正在查询「${esc(q)}」…</div>`;
}

function openSearch(prefill) {
  searchOpen = true;
  $('#viewSearch').classList.add('active');
  const input = $('#searchInput');
  input.value = prefill || '';
  hideSuggest();
  if (prefill) {
    runSearch(prefill);
  } else {
    showSearchHome();
  }
  setTimeout(() => { input.focus(); input.select(); }, 30);
}

function closeSearch() {
  if (!searchOpen) return;
  searchOpen = false;
  searchState.reqId++;
  searchState.ai.status = 'idle';
  api.cancelSearchAi();
  $('#viewSearch').classList.remove('active');
  hideSuggest();
  $('#searchInput').blur();
}

async function onSearchInput() {
  const q = $('#searchInput').value.trim();
  if (aiSugTimer) { clearTimeout(aiSugTimer); aiSugTimer = null; }
  if (!q) { hideSuggest(); showSearchHome(); return; }
  const isZh = /[\u4e00-\u9fff]/.test(q);
  const seq = ++aiSugSeq;
  aiSugTimer = setTimeout(async () => {
    let raw = [];
    try { raw = isZh ? await api.suggestZh(q) : await api.suggest(q); } catch (e) { raw = []; }
    if (seq !== aiSugSeq || !searchOpen) return;
    if ($('#searchInput').value.trim() !== q) return;
    currentSugList = isZh
      ? (raw || []).map((c) => ({ word: c.word, explain: c.zh || '' }))
      : (raw || []);
    activeSugIndex = -1;
    if (!currentSugList.length) {
      hideSuggest();
      if (isZh) {
        hideSearchHome();
        searchState.mode = 'zhprompt';
        const r = $('#searchResult');
        r.classList.remove('hidden');
        r.innerHTML = `<div class="search-tip" style="margin-top:24px">没自动列出「${esc(q)}」的英文候选，按 <b>Enter</b> 或点「查一下」，让 AI 整理相关表达。</div>`;
      } else {
        showSearchHome();
      }
      return;
    }
    hideSearchHome();
    const r = $('#searchResult'); r.classList.add('hidden');
    const panel = $('#suggestPanel');
    panel.classList.remove('hidden');
    panel.innerHTML = currentSugList.map((s, i) => `<div class="sug-item" data-idx="${i}" data-word="${esc(s.word)}"><span class="sug-word">${esc(s.word)}</span><span class="sug-explain">${esc(s.explain || '')}</span></div>`).join('');
  }, 170);
}

function updateSuggestHighlight() {
  $$('.sug-item').forEach((el, i) => el.classList.toggle('active', i === activeSugIndex));
  const cur = $$('.sug-item')[activeSugIndex];
  if (cur) cur.scrollIntoView({ block: 'nearest' });
}

async function runSearch(raw) {
  const q = String(raw || '').trim();
  if (!q) return;
  searchOpen = true;
  $('#viewSearch').classList.add('active');
  $('#searchInput').value = q;
  hideSuggest();
  pushHistory(q);
  const reqId = ++searchState.reqId;
  searchState.query = q;
  searchState.word = q;
  searchState.isZh = /[\u4e00-\u9fff]/.test(q);
  searchState.entry = null;
  searchState.chips = [];
  searchState.aiMeaning = '';
  searchState.ai = { status: 'idle', text: '', error: '', saved: false };
  searchState.mode = 'loading';
  api.cancelSearchAi();
  showSearchLoading(q);

  if (searchState.isZh) {
    let chips = [];
    try { chips = await api.suggestZh(q); } catch (e) { chips = []; }
    if (reqId !== searchState.reqId) return;
    searchState.mode = 'zh';
    searchState.chips = chips || [];
    searchState.aiMeaning = (chips || []).map((c) => c.word).join('；');
    renderSearchResult();
    requestSearchAi(reqId, false);
    return;
  }

  let entry = null;
  try { entry = await api.lookup(q); } catch (e) { entry = null; }
  if (reqId !== searchState.reqId) return;
  const has = entry && ((entry.phonetic || '').trim() || (entry.chineseDef || '').trim() || (entry.englishDef || '').trim() || (entry.example || '').trim());
  if (!has) {
    searchState.mode = 'notfound';
    renderNotFound(q);
    return;
  }
  searchState.mode = 'en';
  searchState.entry = entry;
  searchState.aiMeaning = aiMeaningFromEntry(entry);
  renderSearchResult();
  api.markStudied(keyOf(q));
  requestSearchAi(reqId, false);
}

function aiMeaningFromEntry(entry) {
  const lines = [];
  const zh = String((entry && entry.chineseDef) || '').split('\n').filter(Boolean).slice(0, 2).join('；');
  if (zh) lines.push(zh);
  if (entry && entry.englishDef) lines.push(String(entry.englishDef).trim());
  return lines.join('\n');
}

function searchAiCardHtml() {
  const a = searchState.ai || { status: 'idle', text: '', error: '' };
  const isZh = searchState.isZh;
  let body = '';
  if (a.status === 'streaming' && a.text) {
    body = `<div class="ai-text" id="searchAiText">${esc(a.text)}<span class="cursor"></span></div>`;
  } else if (a.status === 'streaming' || a.status === 'idle') {
    body = `<div class="ai-status-line"><span class="pdot"></span>AI 正在生成讲解，出一点显示一点…</div>`;
  } else if (a.status === 'done') {
    body = `<div class="ai-text" id="searchAiText">${esc(a.text)}</div>`;
  } else if (a.status === 'nokey') {
    body = `<div class="placeholder-text link" data-action="open-settings-ai">还没有配置 AI 讲解 → 点这里去设置里填一个免费的智谱 API Key</div>`;
  } else if (a.status === 'error') {
    const auto = (a.retryCount || 0) > 0 && isSearchAiRetryable(a.error);
    body = `<div class="ai-status-line error">${esc(a.error || '生成失败')}</div>
      ${auto ? `<div class="placeholder-text" style="margin-top:6px">正在自动重试（第 ${a.retryCount} 次），不用管它，成功后会自动保存；也可以点下面按钮马上再试。</div>` : ''}
      <div style="margin-top:8px"><button class="btn small" data-action="retry-ai">${I.refresh}重试</button></div>`;
  } else {
    body = `<div class="ai-status-line">准备中…</div>`;
  }
  const regen = a.status === 'done' ? `<button class="link-btn" data-action="regen-search-ai" title="重新生成">${I.refresh}重新生成</button>` : '';
  return `<div class="ai-card" id="searchAiCard">
    <div class="ai-head">
      <div class="ai-title">${I.sparkle}AI 讲解<small>${isZh ? '中文 → 英文表达' : '雅思 8 分标准'}</small></div>
      ${regen}
    </div>
    ${body}
    ${a.saved ? '<div class="ai-footnote">来自单词本里已保存的讲解</div>' : ''}
  </div>`;
}

function refreshSearchAiCard() {
  const card = document.getElementById('searchAiCard');
  if (card) {
    card.outerHTML = searchAiCardHtml();
  } else if (searchState.mode === 'en' || searchState.mode === 'zh') {
    renderSearchResult();
  }
}

let searchAiRetryTimer = null;
const SEARCH_AI_RETRY_DELAYS = [2000, 4000, 7000, 11000, 15000, 20000];

function isSearchAiRetryable(error) {
  const s = String(error || '');
  if (!s) return true;
  if (/API Key|余额不足|还没(有)?填|还没有配置|已取消/.test(s)) return false;
  return true;
}

function clearSearchAiRetryTimer() {
  if (searchAiRetryTimer) { clearTimeout(searchAiRetryTimer); searchAiRetryTimer = null; }
}

async function requestSearchAi(reqId, force, autoCount = 0) {
  clearSearchAiRetryTimer();
  searchState.ai = { status: 'streaming', text: '', error: '', saved: false, retryCount: autoCount };
  refreshSearchAiCard();
  let res;
  try {
    res = await api.searchAi({
      reqId,
      word: searchState.isZh ? searchState.query : searchState.word,
      meaning: searchState.aiMeaning || '',
      zhMode: searchState.isZh,
      force: !!force
    });
  } catch (e) {
    res = { ok: false, error: '请求失败，请重试' };
  }
  if (reqId !== searchState.reqId) return;
  if (res && res.ok) {
    searchState.ai = { status: 'done', text: res.text || '', error: '', saved: !!res.saved, retryCount: 0 };
  } else if (res && res.aborted) {
    searchState.ai = { status: 'error', text: '', error: '已取消', saved: false, retryCount: 0 };
  } else if (res && res.error === 'NO_KEY') {
    searchState.ai = { status: 'nokey', text: '', error: '', saved: false, retryCount: 0 };
  } else {
    const errMsg = (res && res.error) || '生成失败';
    let nextCount = autoCount;
    if (isSearchAiRetryable(errMsg)) {
      // 免费模型 429 / 网络抖动：自动退避一直重试，不用手点
      nextCount = autoCount + 1;
      const delay = SEARCH_AI_RETRY_DELAYS[Math.min(nextCount - 1, SEARCH_AI_RETRY_DELAYS.length - 1)];
      searchAiRetryTimer = setTimeout(() => {
        searchAiRetryTimer = null;
        if (reqId === searchState.reqId && searchOpen) requestSearchAi(reqId, force, nextCount);
      }, delay);
    }
    searchState.ai = { status: 'error', text: '', error: errMsg, saved: false, retryCount: nextCount };
  }
  refreshSearchAiCard();
}

function onSearchAiDelta(payload) {
  if (!searchOpen || !payload) return;
  if (payload.reqId !== searchState.reqId) return;
  const a = searchState.ai;
  if (a.status !== 'streaming') a.status = 'streaming';
  a.text = payload.text || '';
  const box = document.getElementById('searchAiText');
  if (box) {
    box.innerHTML = esc(a.text) + '<span class="cursor"></span>';
  } else {
    refreshSearchAiCard();
  }
}

function favBtnHtml(compact) {
  const inBook = S.words.some((w) => w.key === keyOf(searchState.word));
  if (inBook) {
    return `<button class="btn${compact ? '' : ' small'} ghost" id="searchFavBtn" data-action="unfav" data-inbook="1" title="点击取消收藏">${I.starFill}已收藏</button>
      <button class="btn${compact ? '' : ' small'}" id="searchOpenBtn" data-action="open-in-book">在单词本中查看</button>`;
  }
  return `<button class="btn primary${compact ? '' : ' small'}" id="searchFavBtn" data-action="fav" data-inbook="0">${I.star}收藏到单词本</button>`;
}

function renderSearchResult() {
  const box = $('#searchResult');
  box.classList.remove('hidden');
  $('#searchHome').classList.add('hidden');
  $('#suggestPanel').classList.add('hidden');

  if (searchState.mode === 'en') {
    const e = searchState.entry || {};
    const q = searchState.word;
    const isSentence = q.includes(' ');
    const forms = (e.forms && e.forms.length) ? e.forms : (e.formsSuggested || []);
    const syns = e.synonyms || [];
    const meaning = [e.chineseDef, e.englishDef].map((s) => String(s || '').trim()).filter(Boolean).join('\n');
    box.innerHTML = `
      <div class="result-head">
        <div class="result-head-main">
          <div class="result-word${isSentence ? ' sentence' : ''}">${esc(q)}</div>
          <div class="detail-phonetic-row">
            ${e.phonetic ? `<span class="phonetic">${esc(e.phonetic)}</span>` : ''}
            <button class="speak-btn" data-speak="${esc(q)}">${I.speaker}朗读</button>
          </div>
        </div>
        <div class="result-actions">${favBtnHtml(true)}</div>
      </div>
      <div class="result-divider"></div>
      <div class="result-section">
        <div class="block-title">释义<span class="line"></span></div>
        ${meaningHtml(meaning, '词典没返回中文释义，可以看下面的 AI 讲解。', false)}
      </div>
      <div class="result-section">${exampleHtml(e.example, e.exampleZh)}</div>
      <div class="result-section">${formsHtml(forms)}</div>
      <div class="result-section">${synsHtml(syns)}</div>
      <div class="result-section">${searchAiCardHtml()}</div>
    `;
    return;
  }

  if (searchState.mode === 'zh') {
    const chips = searchState.chips || [];
    box.innerHTML = `
      <div class="result-head">
        <div class="result-head-main">
          <div class="result-word">${esc(searchState.query)}</div>
          <div class="detail-phonetic-row"><span class="phonetic" style="font-size:13px">中文 → 英文表达</span></div>
        </div>
      </div>
      <div class="result-divider"></div>
      <div class="result-section">
        <div class="block-title">相关英文表达（点一下看详解）<span class="line"></span></div>
        ${chips.length
          ? `<div class="zh-chips">${chips.map((c) => `<button class="zh-chip" data-search-term="${esc(c.word)}">${esc(c.word)}</button>`).join('')}</div>`
          : `<div class="placeholder-text">没找到直接对应的英文表达，换个说法再试，或者看下面 AI 的整理。</div>`}
      </div>
      <div class="result-section">${searchAiCardHtml()}</div>
    `;
    return;
  }
}

function renderNotFound(q) {
  const box = $('#searchResult');
  box.classList.remove('hidden');
  box.innerHTML = `
    <div class="not-found">
      <div class="not-found-title">词典里没查到「${esc(q)}」</div>
      <div class="not-found-desc">可能是拼写有点偏差，或者是新词、专有名词。换个拼法再查一次；也可以直接收进单词本，AI 会在后台讲讲看。</div>
      <div class="field-actions">
        <button class="btn primary" data-action="fav-anyway">${I.star}收进单词本</button>
        <button class="btn" data-action="ask-ai-anyway">${I.sparkle}让 AI 讲讲看</button>
      </div>
    </div>`;
}

/* ---------------- 搜索里的操作 ---------------- */
async function favoriteFromSearch(entry) {
  const word = searchState.word;
  const e = entry || {};
  const note = (searchState.ai.status === 'done' && searchState.ai.text) ? searchState.ai.text : '';
  const payloadEntry = {
    phonetic: e.phonetic || '',
    chineseDef: e.chineseDef || '',
    englishDef: e.englishDef || '',
    example: e.example || '',
    exampleZh: e.exampleZh || '',
    synonyms: e.synonyms || [],
    posTags: e.posTags || [],
    forms: (e.forms && e.forms.length) ? e.forms : (e.formsSuggested || [])
  };
  const r = await api.favorite({ word, entry: payloadEntry, aiNote: note });
  if (r && r.ok) {
    showToast(r.already ? '已经在单词本里了' : '已收藏，会自动同步到手机', 'ok');
    try { applyState(await api.getState()); } catch (err) { /* ignore */ }
    if (searchState.mode === 'en') {
      renderSearchResult();
    } else if (searchState.mode === 'notfound') {
      // 词典里没查到但收进了单词本：切到正常结果页，让 AI 继续讲
      searchState.mode = 'en';
      searchState.entry = {};
      searchState.ai = { status: 'idle', text: '', error: '', saved: false };
      renderSearchResult();
      requestSearchAi(searchState.reqId, false);
    }
  } else {
    showToast((r && r.error) || '收藏失败', 'error');
  }
}

async function unfavoriteFromSearch() {
  const key = keyOf(searchState.word);
  const word = searchState.word;
  const r = await api.deleteWord(key);
  if (r && r.ok) {
    showToast(`已删掉「${clip(word, 24)}」`, 'ok');
    try { applyState(await api.getState()); } catch (err) { /* ignore */ }
    if (searchState.mode === 'en') renderSearchResult();
  } else {
    showToast((r && r.error) || '操作失败', 'error');
  }
}

/* ============================ 设置 ============================ */
function openSettings(section) {
  settingsOpen = true;
  $('#settingsOverlay').classList.remove('hidden');
  fillSettingsForm();
  if (section === 'ai') setTimeout(() => { const el = $('#aiKey'); if (el) el.focus(); }, 60);
}
function closeSettings() {
  settingsOpen = false;
  endHotkeyCapture();
  $('#settingsOverlay').classList.add('hidden');
}

function renderAiPresets(currentBase) {
  const presets = (S.settings && S.settings.ai.presets) || [];
  const cur = String(currentBase || '').replace(/\/+$/, '');
  const isPreset = presets.some((p) => p.base.replace(/\/+$/, '') === cur);
  $('#aiPresets').innerHTML = presets.map((p) => `<button class="preset-chip${p.base.replace(/\/+$/, '') === cur ? ' active' : ''}" data-preset="${esc(p.id)}">${esc(p.label)}</button>`).join('')
    + `<button class="preset-chip${isPreset ? '' : ' active'}" data-preset="custom">自定义</button>`;
  const active = presets.find((p) => p.base.replace(/\/+$/, '') === cur);
  $('#aiPresetNote').textContent = active ? active.note : '自定义：任何兼容 OpenAI 接口的服务都可以，填好下面的 Base URL 和模型名。';
}

function fillSettingsForm() {
  if (!S.settings) return;
  const st = S.settings;
  renderAiPresets(st.ai.base);
  $('#aiBase').value = st.ai.base || '';
  $('#aiModel').value = st.ai.model || '';
  $('#aiKey').value = '';
  $('#aiKey').placeholder = st.ai.hasKey ? '已保存（留空就不改）' : '粘贴你的 API Key，比如智谱的 xxxxx.xxxxx';
  setHint('#aiSaveHint', '', '');

  $('#wdUser').value = st.webdav.user || '';
  $('#wdPass').value = '';
  $('#wdPass').placeholder = st.webdav.hasPass ? '已保存（留空就不改）' : '坚果云应用密码（不是登录密码）';
  setHint('#wdHint', '', '');

  $$('#themeSeg button').forEach((b) => b.classList.toggle('active', b.dataset.theme === st.theme));
  if (!capturingHotkey) $('#hotkeyShow').textContent = st.hotkey;
  const note = $('#hotkeyNote');
  note.className = 'set-note';
  note.textContent = `在任何软件里选中单词或短句，按一下快捷键就自动复制并收进单词本（最多 200 个字符）。${st.hotkey} 在部分软件里是「重做」，如果被占用，这里会提示你换一个。`;
  $('#aboutText').textContent = `涛涛单词 v${S.meta.version} · 数据保存在本机（%APPDATA%\\taotao-wordbook），通过坚果云和手机端互通 · 仓库 github.com/houyvtao/taotao-wordbook`;
  refreshSettingsDynamic(true);
}

function setHint(sel, text, cls) {
  const el = $(sel);
  if (!el) return;
  el.textContent = text || '';
  el.className = 'save-hint' + (cls ? ' ' + cls : '');
}

function refreshSettingsDynamic(initial) {
  if (!settingsOpen || !S.settings) return;
  const st = S.settings;
  $$('#themeSeg button').forEach((b) => b.classList.toggle('active', b.dataset.theme === st.theme));
  if (!capturingHotkey) $('#hotkeyShow').textContent = st.hotkey;
  if (initial) {
    if (st.webdav.configured) {
      const sy = S.sync || {};
      if (sy.syncing) setHint('#wdHint', '正在同步…', '');
      else if (sy.lastSyncAt) setHint('#wdHint', (sy.lastSyncOk ? '上次同步：' : '上次同步失败：') + fmtDateTime(sy.lastSyncAt) + (sy.lastSyncOk ? '' : ' · ' + (sy.lastSyncMsg || '')), sy.lastSyncOk ? 'ok' : 'err');
      else setHint('#wdHint', '已保存账号，等待同步', '');
    }
  }
}

async function saveAiSettings() {
  const base = $('#aiBase').value.trim();
  const model = $('#aiModel').value.trim();
  const key = $('#aiKey').value.trim();
  if (!base) { setHint('#aiSaveHint', '请填写接口地址', 'err'); return; }
  if (!model) { setHint('#aiSaveHint', '请填写模型名', 'err'); return; }
  if (!key && !S.settings.ai.hasKey) { setHint('#aiSaveHint', '请填写 API Key', 'err'); return; }
  setHint('#aiSaveHint', '正在保存…', '');
  const cfg = { base, model };
  if (key) cfg.key = key;
  else cfg.keepKey = true;
  try {
    await api.saveAI(cfg);
    $('#aiKey').value = '';
    $('#aiKey').placeholder = '已保存（留空就不改）';
    setHint('#aiSaveHint', '已保存，缺讲解的词会从后台自动开始生成', 'ok');
    showToast('AI 设置已保存', 'ok');
  } catch (e) {
    setHint('#aiSaveHint', '保存失败，请重试', 'err');
  }
}

async function saveSyncSettings() {
  const user = $('#wdUser').value.trim();
  const pass = $('#wdPass').value.trim();
  if (!user) { setHint('#wdHint', '请填写坚果云账号（注册邮箱）', 'err'); return; }
  if (!pass && !S.settings.webdav.hasPass) { setHint('#wdHint', '请填写坚果云应用密码', 'err'); return; }
  setHint('#wdHint', '正在同步，请稍等…', '');
  let res;
  try {
    res = await api.saveSync(pass ? { user, pass } : { user });
  } catch (e) {
    res = { ok: false, error: '请求失败，请重试' };
  }
  if (res && res.ok) {
    $('#wdPass').value = '';
    $('#wdPass').placeholder = '已保存（留空就不改）';
    setHint('#wdHint', '同步成功，手机和电脑已是最新', 'ok');
    showToast('云同步配置成功', 'ok');
  } else if (res && res.pending) {
    setHint('#wdHint', '正在同步，稍等一下看左下角状态', '');
  } else {
    setHint('#wdHint', '同步失败：' + ((res && res.error) || '未知错误'), 'err');
  }
}

async function syncNowFromSettings() {
  if (!S.sync || !S.sync.configured) { setHint('#wdHint', '先把账号和应用密码填好并点「保存并同步」', 'err'); return; }
  setHint('#wdHint', '正在同步…', '');
  let res;
  try { res = await api.syncNow(); } catch (e) { res = { ok: false, error: '请求失败' }; }
  if (res && res.ok) setHint('#wdHint', '同步成功，手机和电脑已是最新', 'ok');
  else if (res && res.pending) setHint('#wdHint', '正在同步中…', '');
  else setHint('#wdHint', '同步失败：' + ((res && res.error) || '未知错误'), 'err');
}

/* ---------------- 快捷键修改 ---------------- */
function startHotkeyCapture() {
  capturingHotkey = true;
  const k = $('#hotkeyShow');
  k.textContent = '请按下新的快捷键…';
  k.classList.add('capturing');
  const note = $('#hotkeyNote');
  note.className = 'set-note';
  note.textContent = '直接按下组合键（要带上 Ctrl / Alt / Shift 中的至少一个，比如 Ctrl+Alt+D）；按 Esc 取消。';
}
function endHotkeyCapture() {
  if (!capturingHotkey) return;
  capturingHotkey = false;
  const k = $('#hotkeyShow');
  k.classList.remove('capturing');
  k.textContent = (S.settings && S.settings.hotkey) || 'Ctrl+Shift+Z';
}
async function handleHotkeyCapture(e) {
  e.preventDefault();
  e.stopPropagation();
  if (e.key === 'Escape') {
    endHotkeyCapture();
    const note = $('#hotkeyNote');
    note.className = 'set-note';
    note.textContent = '已取消修改，快捷键保持不变。';
    return;
  }
  const mods = [];
  if (e.ctrlKey) mods.push('Ctrl');
  if (e.altKey) mods.push('Alt');
  if (e.shiftKey) mods.push('Shift');
  if (e.metaKey) mods.push('Super');
  const code = e.code || e.key || '';
  let main = '';
  if (/^Key[A-Z]$/.test(code)) main = code.slice(3);
  else if (/^Digit[0-9]$/.test(code)) main = code.slice(5);
  else if (/^F([1-9]|1[0-2])$/.test(code)) main = code;
  else {
    const map = { Space: 'Space', Enter: 'Enter', Tab: 'Tab', Backspace: 'Backspace', Insert: 'Insert', Delete: 'Delete', Home: 'Home', End: 'End', PageUp: 'PageUp', PageDown: 'PageDown', ArrowUp: 'Up', ArrowDown: 'Down', ArrowLeft: 'Left', ArrowRight: 'Right', BracketLeft: '[', BracketRight: ']', Semicolon: ';', Quote: "'", Comma: ',', Period: '.', Slash: '/', Backslash: '\\', Minus: '-', Equal: '=', Backquote: '`' };
    main = map[code] || '';
  }
  if (!main) return; // 只按了修饰键
  const isFn = /^F([1-9]|1[0-2])$/.test(main);
  if (mods.length === 0 && !isFn) {
    const note = $('#hotkeyNote');
    note.className = 'set-note err';
    note.textContent = '快捷键要带上 Ctrl / Alt / Shift 中的至少一个，再按一次试试。';
    return;
  }
  const accel = [...mods, main].join('+');
  endHotkeyCapture();
  let res = null;
  try { res = await api.setSettings({ hotkey: accel }); } catch (err) { res = null; }
  const note = $('#hotkeyNote');
  if (res && res.hotkeyOk) {
    $('#hotkeyShow').textContent = res.hotkey;
    note.className = 'set-note ok';
    note.textContent = `已改成 ${res.hotkey}，马上生效。`;
  } else {
    $('#hotkeyShow').textContent = (S.settings && S.settings.hotkey) || 'Ctrl+Shift+Z';
    note.className = 'set-note err';
    note.textContent = (res && res.hotkeyError) || '这个快捷键被其它软件占用了，换一个试试。';
  }
}

/* ============================ 事件绑定 ============================ */
function bindEvents() {
  // 侧栏导航
  $$('.nav-item[data-view]').forEach((btn) => {
    btn.addEventListener('click', () => {
      if (searchOpen) closeSearch();
      switchView(btn.dataset.view);
    });
  });
  $('#btnSettings').addEventListener('click', () => openSettings());

  // 同步状态点
  $('#syncChip').addEventListener('click', async () => {
    if (!S.sync || !S.sync.configured) { openSettings(); return; }
    if (S.sync.syncing) { showToast('正在同步中，稍等…'); return; }
    showToast('正在同步…');
    let res;
    try { res = await api.syncNow(); } catch (e) { res = { ok: false, error: '请求失败' }; }
    if (res && res.ok) showToast('同步成功，手机和电脑已是最新', 'ok');
    else if (res && res.pending) { /* 会在下一轮同步 */ }
    else showToast('同步失败：' + ((res && res.error) || '未知错误'), 'error', 4200);
  });

  // 排序
  $('#sortSelect').addEventListener('change', (e) => {
    sortMode = e.target.value;
    api.setSettings({ sort: sortMode });
    renderWordList();
  });

  // 搜索按钮
  $('#btnSearch').addEventListener('click', () => openSearch());

  // 单词列表点选
  $('#wordList').addEventListener('click', (e) => {
    const sp = e.target.closest('[data-speak]');
    if (sp) { e.stopPropagation(); speak(sp.dataset.speak); return; }
    const row = e.target.closest('.word-row');
    if (!row) return;
    selectWord(row.dataset.key);
  });
  // 单词列表右键：删掉
  $('#wordList').addEventListener('contextmenu', (e) => {
    const row = e.target.closest('.word-row');
    if (!row) return;
    e.preventDefault();
    openRowMenu(e.clientX, e.clientY, row.dataset.key);
  });
  $('#rowMenu').addEventListener('click', (e) => {
    const btn = e.target.closest('[data-row-action="delete"]');
    if (!btn) return;
    const key = rowMenuKey;
    closeRowMenu();
    const w = S.words.find((x) => x.key === key);
    if (w) deleteWordNow(w.key, w.word);
  });
  document.addEventListener('mousedown', (e) => {
    if (!e.target.closest('#rowMenu')) closeRowMenu();
  }, true);
  $('#wordList').addEventListener('scroll', closeRowMenu, { passive: true });
  window.addEventListener('blur', closeRowMenu);

  // 列表底部输入栏
  const addInput = $('#addInput');
  addInput.addEventListener('keydown', async (e) => {
    if (e.key !== 'Enter') return;
    e.preventDefault();
    const text = addInput.value.trim();
    if (!text) return;
    addInput.disabled = true;
    try {
      const res = await api.addWord(text);
      if (res && res.ok) {
        addInput.value = '';
        flashKey = res.key;
        showToast('已记下：' + clip(res.word, 30), 'ok', 1800);
      } else if (res && res.existed) {
        addInput.value = '';
        showToast('单词本里已经有了，帮你打开了');
        if (mainView !== 'words') switchView('words');
        selectWord(res.key);
      } else {
        showToast((res && res.error) || '没记下来，再试一次', 'error');
      }
    } finally {
      addInput.disabled = false;
      addInput.focus();
    }
  });

  // 详情栏点击（委托）
  $('#detailInner').addEventListener('click', (e) => {
    const sp = e.target.closest('[data-speak]');
    if (sp) { e.stopPropagation(); speak(sp.dataset.speak); return; }
    const term = e.target.closest('[data-search-term]');
    if (term) { openSearch(term.dataset.searchTerm); return; }
    const regen = e.target.closest('[data-regen]');
    if (regen) {
      api.regenerate(regen.dataset.regen).then((r) => {
        if (r && !r.ok) showToast(r.error === 'NO_KEY' ? '先在设置里填一下 AI 的 API Key' : (r.error || '重试失败'), 'error');
      });
      return;
    }
    if (e.target.closest('[data-open-settings]')) { openSettings('ai'); return; }
    if (e.target.closest('#detailClose')) { closeDetail(); return; }
    if (e.target.closest('#detailDelete')) { handleDeleteSelected(); return; }
  });

  // 统计页
  $('#statsScroll').addEventListener('click', (e) => {
    if (e.target.closest('#quoteBtn')) { api.nextQuote(); return; }
    const nav = e.target.closest('[data-cal-nav]');
    if (nav) {
      const delta = Number(nav.dataset.calNav) || 0;
      const d = new Date(calViewYear, calViewMonth + delta, 1);
      calViewYear = d.getFullYear();
      calViewMonth = d.getMonth();
      renderStats();
      return;
    }
    if (e.target.closest('[data-cal-today]')) {
      const now = new Date();
      calViewYear = now.getFullYear();
      calViewMonth = now.getMonth();
      renderStats();
      return;
    }
  });

  // 搜索页
  $('#searchBack').addEventListener('click', () => closeSearch());
  $('#searchGo').addEventListener('click', () => runSearch($('#searchInput').value));
  const sInput = $('#searchInput');
  sInput.addEventListener('input', onSearchInput);
  sInput.addEventListener('keydown', (e) => {
    if (e.key === 'ArrowDown' && currentSugList.length && !$('#suggestPanel').classList.contains('hidden')) {
      e.preventDefault();
      activeSugIndex = Math.min(currentSugList.length - 1, activeSugIndex + 1);
      updateSuggestHighlight();
      return;
    }
    if (e.key === 'ArrowUp' && currentSugList.length && !$('#suggestPanel').classList.contains('hidden')) {
      e.preventDefault();
      activeSugIndex = Math.max(0, activeSugIndex - 1);
      updateSuggestHighlight();
      return;
    }
    if (e.key === 'Enter') {
      e.preventDefault();
      if (activeSugIndex >= 0 && currentSugList[activeSugIndex]) runSearch(currentSugList[activeSugIndex].word);
      else runSearch(sInput.value);
    }
  });
  $('#suggestPanel').addEventListener('click', (e) => {
    const item = e.target.closest('.sug-item');
    if (item) runSearch(item.dataset.word);
  });
  $('#historyChips').addEventListener('click', (e) => {
    const chip = e.target.closest('[data-history]');
    if (chip) runSearch(chip.dataset.history);
  });
  $('#searchResult').addEventListener('click', async (e) => {
    const sp = e.target.closest('[data-speak]');
    if (sp) { speak(sp.dataset.speak); return; }
    const term = e.target.closest('[data-search-term]');
    if (term) { runSearch(term.dataset.searchTerm); return; }
    const t = e.target.closest('[data-action]');
    if (!t) return;
    const act = t.dataset.action;
    if (act === 'fav') { favoriteFromSearch(searchState.entry); return; }
    if (act === 'unfav') { unfavoriteFromSearch(); return; }
    if (act === 'open-in-book') {
      const k = keyOf(searchState.word);
      closeSearch();
      switchView('words');
      selectWord(k);
      return;
    }
    if (act === 'fav-anyway') {
      searchState.ai = { status: 'idle', text: '', error: '', saved: false };
      await favoriteFromSearch(null);
      return;
    }
    if (act === 'ask-ai-anyway') {
      searchState.mode = 'en';
      searchState.entry = {};
      searchState.aiMeaning = '';
      renderSearchResult();
      requestSearchAi(searchState.reqId, false);
      return;
    }
    if (act === 'retry-ai') {
      requestSearchAi(searchState.reqId, false);
      return;
    }
    if (act === 'regen-search-ai') {
      requestSearchAi(searchState.reqId, true);
      return;
    }
    if (act === 'open-settings-ai') {
      openSettings('ai');
      return;
    }
  });

  // 设置弹窗
  $('#settingsClose').addEventListener('click', () => closeSettings());
  $('#settingsOverlay').addEventListener('mousedown', (e) => { if (e.target === $('#settingsOverlay')) closeSettings(); });
  $('#aiPresets').addEventListener('click', (e) => {
    const chip = e.target.closest('[data-preset]');
    if (!chip) return;
    const id = chip.dataset.preset;
    const presets = (S.settings && S.settings.ai.presets) || [];
    const p = presets.find((x) => x.id === id);
    if (p) {
      $('#aiBase').value = p.base;
      $('#aiModel').value = p.model;
      renderAiPresets(p.base);
    } else {
      renderAiPresets('__custom__');
    }
    setHint('#aiSaveHint', '', '');
  });
  $('#aiSave').addEventListener('click', saveAiSettings);
  $('#wdSave').addEventListener('click', saveSyncSettings);
  $('#wdSyncNow').addEventListener('click', syncNowFromSettings);
  $('#themeSeg').addEventListener('click', (e) => {
    const b = e.target.closest('button[data-theme]');
    if (!b) return;
    api.setSettings({ theme: b.dataset.theme });
  });
  $('#hotkeyChange').addEventListener('click', () => { if (!capturingHotkey) startHotkeyCapture(); });

  // 确认框
  $('#confirmOk').addEventListener('click', () => finishConfirm(true));
  $('#confirmCancel').addEventListener('click', () => finishConfirm(false));
  $('#confirmOverlay').addEventListener('mousedown', (e) => { if (e.target === $('#confirmOverlay')) finishConfirm(false); });

  // 全局键盘
  window.addEventListener('keydown', (e) => {
    if (capturingHotkey) { handleHotkeyCapture(e); return; }
    if ((e.ctrlKey || e.metaKey) && !e.shiftKey && !e.altKey && (e.code === 'KeyK' || e.key.toLowerCase() === 'k')) {
      e.preventDefault();
      if (!searchOpen) openSearch();
      else $('#searchInput').focus();
      return;
    }
    if (e.key === 'Escape') {
      if (!$('#rowMenu').classList.contains('hidden')) { closeRowMenu(); return; }
      if (!$('#confirmOverlay').classList.contains('hidden')) { finishConfirm(false); return; }
      if (settingsOpen) { closeSettings(); return; }
      if (searchOpen) {
        if (!$('#suggestPanel').classList.contains('hidden')) { hideSuggest(); return; }
        closeSearch();
        return;
      }
      if (selectedKey) { closeDetail(); return; }
    }
  }, true);

  // 拖放文件别把页面带跑
  window.addEventListener('dragover', (e) => e.preventDefault());
  window.addEventListener('drop', (e) => e.preventDefault());
}

function switchView(v) {
  mainView = v;
  $$('.nav-item[data-view]').forEach((b) => b.classList.toggle('active', b.dataset.view === v));
  $('#viewWords').classList.toggle('active', v === 'words');
  $('#viewStats').classList.toggle('active', v === 'stats');
  if (v === 'stats') renderStats();
}

/* ============================ 主进程事件 ============================ */
function onAiDelta(payload) {
  if (!payload) return;
  const { key, text } = payload;
  partialAi.set(key, text || '');
  if (!searchOpen && selectedKey === key) {
    const box = document.getElementById('detailAiText');
    if (box) box.innerHTML = esc(text || '') + '<span class="cursor"></span>';
    else renderDetail();
  }
}
function onAiDone(payload) {
  if (!payload) return;
  partialAi.delete(payload.key);
  const w = S.words.find((x) => x.key === payload.key);
  if (w) { w.aiNote = payload.text || ''; w.aiStatus = 'done'; w.updatedAt = Date.now(); }
  if (!searchOpen && selectedKey === payload.key) renderDetail();
}
function onAiError(payload) {
  if (!payload) return;
  partialAi.delete(payload.key);
  const w = S.words.find((x) => x.key === payload.key);
  if (w) { w.aiStatus = 'error'; w.aiError = payload.error || '生成失败'; if (payload.retryCount != null) w.aiRetryCount = payload.retryCount; }
  if (!searchOpen && selectedKey === payload.key) renderDetail();
}

/* ============================ 启动 ============================ */
async function init() {
  loadHistory();
  bindEvents();

  api.on('state:push', (s) => applyState(s));
  api.on('ai:delta', onAiDelta);
  api.on('ai:done', onAiDone);
  api.on('ai:error', onAiError);
  api.on('search-ai:delta', onSearchAiDelta);
  api.on('toast', (t) => { if (t && t.msg) showToast(t.msg, t.type || 'info', 4200); });

  try {
    const s = await api.getState();
    applyState(s);
  } catch (e) {
    console.error('初始化失败', e);
  }
  setTimeout(() => { const el = $('#addInput'); if (el) el.focus(); }, 200);
}

document.addEventListener('DOMContentLoaded', init);
