'use strict';
/**
 * 云同步：坚果云 WebDAV 单文件 + 按修改时间合并（与手机端 SyncManager.kt 用同一份格式）。
 *
 * 同步文档结构：
 * {
 *   app: "taotao-wordbook", version: 1, updatedAt: 1767...,
 *   words: [{ word, phonetic, meaning, example, exampleZh, synonyms, forms, aiNote,
 *             createdAt, updatedAt, deleted, deletedAt }],
 *   stats: { days: { "yyyy-MM-dd": { words: ["key"...], secBy: { deviceId: seconds } } } }
 * }
 */

// 坚果云第三方应用授权不能直接往 /dav/ 根目录写新文件（会返回 404 ObjectNotFound），
// 必须放在已授权的文件夹里，默认用坚果云自带的「我的坚果云」目录。
const SYNC_URL = 'https://dav.jianguoyun.com/dav/我的坚果云/taotao-wordbook-sync.json';
const FIELDS = ['phonetic', 'meaning', 'example', 'exampleZh', 'synonyms', 'forms', 'aiNote'];

const keyOf = (s) => String(s || '').trim().replace(/\s+/g, ' ').toLowerCase();
const num = (v) => {
  const n = Number(v);
  return Number.isFinite(n) ? n : 0;
};
const str = (v) => (v === null || v === undefined ? '' : String(v));

function normalizeWord(w) {
  let forms = w.forms;
  if (Array.isArray(forms)) {
    try { forms = JSON.stringify(forms); } catch (_) { forms = ''; }
  }
  const out = { word: str(w.word).trim() };
  for (const f of FIELDS) out[f] = f === 'forms' ? str(forms) : str(w[f]);
  out.createdAt = num(w.createdAt);
  out.updatedAt = num(w.updatedAt);
  out.deleted = !!w.deleted;
  out.deletedAt = out.deleted ? num(w.deletedAt) || out.updatedAt : 0;
  if (out.deleted) {
    // 墓碑不携带内容
    for (const f of FIELDS) out[f] = '';
  }
  return out;
}

/** 合并同一个词的本地版本与远端版本 */
function mergeWord(a, b) {
  a = normalizeWord(a);
  b = normalizeWord(b);
  const aU = a.updatedAt;
  const bU = b.updatedAt;
  const newer = bU > aU ? b : a;
  const older = newer === a ? b : a;

  const out = { ...newer };
  const cA = a.createdAt || Infinity;
  const cB = b.createdAt || Infinity;
  const c = Math.min(cA, cB);
  out.createdAt = Number.isFinite(c) ? c : Date.now();
  out.updatedAt = Math.max(aU, bU);

  if (newer.deleted) {
    out.deleted = true;
    out.deletedAt = newer.deletedAt || out.updatedAt;
    for (const f of FIELDS) out[f] = '';
  } else {
    out.deleted = false;
    out.deletedAt = 0;
    if (!older.deleted) {
      // 一方缺的字段用另一方补齐（例如电脑端只收了词，手机端已生成 AI 讲解）
      for (const f of FIELDS) {
        if (!out[f] && older[f]) out[f] = older[f];
      }
    }
  }
  return normalizeWord(out);
}

/** 学习统计合并：每天的词取并集，秒数按设备分别累计 */
function mergeDays(aDays, bDays) {
  const out = {};
  const a = aDays || {};
  const b = bDays || {};
  const keys = new Set([...Object.keys(a), ...Object.keys(b)]);
  for (const date of keys) {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) continue;
    const da = a[date] || {};
    const db = b[date] || {};
    const words = [];
    const seen = new Set();
    for (const src of [da.words, db.words]) {
      if (!Array.isArray(src)) continue;
      for (const w of src) {
        const k = keyOf(w);
        if (k && !seen.has(k)) { seen.add(k); words.push(k); }
      }
    }
    const secBy = {};
    for (const src of [da.secBy, db.secBy]) {
      if (!src || typeof src !== 'object') continue;
      for (const [dev, sec] of Object.entries(src)) {
        const n = num(sec);
        if (!dev) continue;
        secBy[dev] = Math.max(secBy[dev] || 0, n);
      }
    }
    out[date] = { words, secBy };
  }
  return out;
}

/** 合并两份同步文档（本地、远端），返回合并后的文档 */
function mergeDocs(localDoc, remoteDoc) {
  const map = new Map();
  const put = (w) => {
    if (!w || !w.word) return;
    const k = keyOf(w.word);
    if (!k) return;
    if (map.has(k)) map.set(k, mergeWord(map.get(k), w));
    else map.set(k, normalizeWord(w));
  };
  for (const w of (localDoc && localDoc.words) || []) put(w);
  for (const w of (remoteDoc && remoteDoc.words) || []) put(w);
  return {
    app: 'taotao-wordbook',
    version: 1,
    updatedAt: Date.now(),
    words: Array.from(map.values()),
    stats: { days: mergeDays(localDoc?.stats?.days, remoteDoc?.stats?.days) }
  };
}

// ============================ WebDAV ============================

function basicAuth(user, pass) {
  return 'Basic ' + Buffer.from(`${user}:${pass}`, 'utf8').toString('base64');
}

async function fetchTimeout(url, opts, ms) {
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), ms);
  try {
    return await fetch(url, { ...opts, signal: ctl.signal });
  } catch (e) {
    if (e && (e.name === 'AbortError' || e.name === 'TimeoutError')) {
      const err = new Error('连接坚果云超时，请检查网络');
      throw err;
    }
    const err = new Error('连不上坚果云（网络异常）：' + (e && e.message ? e.message : '未知错误'));
    throw err;
  } finally {
    clearTimeout(timer);
  }
}

/** 下载同步文件；文件不存在时返回 {exists:false} */
async function webdavGet(user, pass, url = SYNC_URL) {
  const res = await fetchTimeout(url, {
    method: 'GET',
    headers: {
      Authorization: basicAuth(user, pass),
      'Cache-Control': 'no-cache',
      'User-Agent': 'TaoTaoWordbook-Desktop/4.0'
    }
  }, 30000);
  if (res.status === 404) return { exists: false, doc: null };
  if (res.status === 401) throw new Error('坚果云账号或应用密码不对（401）');
  if (res.status === 403) throw new Error('坚果云拒绝访问（403），请确认账号与应用密码');
  if (res.status === 503) throw new Error('坚果云服务暂时不可用（503），稍后再试');
  if (res.status === 429) throw new Error('坚果云请求太频繁（429），稍后再试');
  if (!res.ok) throw new Error(`坚果云返回异常状态（${res.status}）`);
  const text = await res.text();
  if (!text || !text.trim()) return { exists: false, doc: null };
  let doc;
  try {
    doc = JSON.parse(text);
  } catch (e) {
    throw new Error('云端同步文件不是有效的 JSON，已跳过本次同步');
  }
  if (!doc || typeof doc !== 'object' || !Array.isArray(doc.words)) {
    throw new Error('云端同步文件格式不对（缺少 words），已跳过本次同步');
  }
  return { exists: true, doc };
}

/** 上传合并后的同步文件 */
async function webdavPut(user, pass, doc, url = SYNC_URL) {
  const body = JSON.stringify(doc);
  const res = await fetchTimeout(url, {
    method: 'PUT',
    headers: {
      Authorization: basicAuth(user, pass),
      'Content-Type': 'application/json; charset=utf-8',
      'User-Agent': 'TaoTaoWordbook-Desktop/4.0'
    },
    body
  }, 30000);
  if (res.status === 401) throw new Error('坚果云账号或应用密码不对（401）');
  if (res.status === 403) throw new Error('坚果云拒绝访问（403），请确认账号与应用密码');
  if (res.status === 404) throw new Error('上传到坚果云失败（404）：同步目录不存在或没有写入权限，请确认坚果云授权了「我的坚果云」文件夹');
  if (!res.ok) throw new Error(`上传到坚果云失败（${res.status}）`);
  return true;
}

module.exports = {
  SYNC_URL,
  FIELDS,
  keyOf,
  normalizeWord,
  mergeWord,
  mergeDays,
  mergeDocs,
  webdavGet,
  webdavPut
};
