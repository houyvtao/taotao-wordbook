'use strict';
/**
 * 联网查词典（与手机端 DictionaryApi.kt 同一套数据源）：
 * 主通道：有道词典 jsonapi（音标 / 中文释义 / 双语例句 / 词形 / 近义词）
 * 兜底：dictionaryapi.dev + Tatoeba + Datamuse + MyMemory
 * 另有：有道 suggest 边打边猜（英文前缀、中文查英文候选）
 */

const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36';
const cache = new Map();

function cachePut(k, v) {
  if (cache.size > 200) cache.clear();
  cache.set(k, v);
}
const normalize = (w) => String(w || '').trim().toLowerCase();

async function fetchWithTimeout(url, opts = {}, ms = 12000) {
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), ms);
  try {
    const res = await fetch(url, { ...opts, signal: ctl.signal });
    return res;
  } finally {
    clearTimeout(timer);
  }
}

const stripHtml = (s) => String(s || '').replace(/<[^>]+>/g, '').replace(/\s+/g, ' ').trim();

function trimMeaning(raw) {
  const s = String(raw || '').replace(/<[^>]+>/g, '').replace(/\s+/g, ' ').trim();
  return s.length > 90 ? s.slice(0, 90).trimEnd() + '…' : s;
}
function tagOf(line) {
  if (line.startsWith('n.')) return 'noun';
  if (line.startsWith('v.') || line.startsWith('vt.') || line.startsWith('vi.')) return 'verb';
  if (line.startsWith('adj.')) return 'adjective';
  if (line.startsWith('adv.')) return 'adverb';
  return null;
}

// ============================ 主通道：有道 ============================

async function fetchYoudao(word) {
  try {
    const url = 'https://dict.youdao.com/jsonapi?q=' + encodeURIComponent(word);
    const res = await fetchWithTimeout(url, { headers: { 'User-Agent': UA } }, 10000);
    if (!res.ok) return null;
    const json = await res.json();

    const ecWord = json?.ec?.word?.[0] || null;
    const simpleWord = json?.simple?.word?.[0] || null;

    let phonetic = '';
    const us = ecWord?.usphone || '';
    const uk = ecWord?.ukphone || '';
    if (us) phonetic = `/${us}/`;
    else if (uk) phonetic = `/${uk}/`;
    else {
      const su = simpleWord?.usphone || '';
      const sk = simpleWord?.ukphone || '';
      phonetic = su ? `/${su}/` : sk ? `/${sk}/` : '';
    }

    const meaningLines = [];
    const posTags = new Set();
    const trs = ecWord?.trs;
    if (Array.isArray(trs)) {
      for (let i = 0; i < Math.min(trs.length, 5); i++) {
        const tr = trs[i]?.tr;
        const j0 = tr?.[0];
        const ii = j0?.l?.i;
        if (!Array.isArray(ii) || !ii.length) continue;
        const line = trimMeaning(ii[0]);
        if (!line) continue;
        meaningLines.push(line);
        const t = tagOf(line);
        if (t) posTags.add(t);
      }
    }
    const chineseDef = meaningLines.join('\n');

    let example = '';
    let exampleZh = '';
    const pairs = json?.blng_sents_part?.['sentence-pair'];
    if (Array.isArray(pairs)) {
      for (const p of pairs) {
        const en = stripHtml(p?.sentence || '');
        const zh = String(p?.['sentence-translation'] || '').trim();
        if (!en) continue;
        example = en;
        exampleZh = zh;
        if (en.length <= 110 && zh) break;
      }
    }

    const synonyms = [];
    const synos = json?.syno?.synos;
    if (Array.isArray(synos)) {
      for (const s of synos) {
        const ws = s?.syno?.ws;
        if (!Array.isArray(ws)) continue;
        for (const item of ws) {
          const w = String(item?.w || '').trim();
          if (w && !w.includes(' ') && w.toLowerCase() !== normalize(word) && !synonyms.includes(w)) synonyms.push(w);
        }
      }
    }

    const forms = [];
    const wfs = ecWord?.wfs;
    if (Array.isArray(wfs)) {
      for (const item of wfs) {
        const wf = item?.wf;
        if (!wf) continue;
        const name = String(wf.name || '').trim();
        const value = String(wf.value || '').trim();
        if (name && value) forms.push({ label: name, word: value });
      }
    }

    if (!phonetic && !chineseDef) return null;

    return {
      phonetic,
      englishDef: '',
      chineseDef,
      example,
      exampleZh,
      synonyms: synonyms.slice(0, 8),
      posTags: Array.from(posTags),
      forms
    };
  } catch (e) {
    return null;
  }
}

// ============================ 兜底通道 ============================

async function fetchEnglish(word) {
  try {
    const url = 'https://api.dictionaryapi.dev/api/v2/entries/en/' + encodeURIComponent(word);
    const res = await fetchWithTimeout(url, {}, 10000);
    if (!res.ok) return null;
    const arr = await res.json();
    if (!Array.isArray(arr) || !arr.length) return null;
    const posSet = new Set();
    let phonetic = '';
    let def = '';
    let example = '';
    for (const entry of arr) {
      if (!phonetic) phonetic = entry.phonetic || '';
      const phonetics = entry.phonetics || [];
      if (!phonetic) {
        for (const ph of phonetics) {
          if (ph?.text) { phonetic = ph.text; break; }
        }
      }
      for (const m of entry.meanings || []) {
        const pos = m.partOfSpeech || '';
        if (pos) posSet.add(pos);
        if (!def && m.definitions?.length) {
          const d0 = m.definitions[0];
          if (d0?.definition) {
            def = pos ? `${pos}. ${d0.definition}` : d0.definition;
            example = d0.example || '';
          }
        }
      }
    }
    if (!phonetic && !def && !posSet.size) return null;
    return { phonetic, definition: def, example, posTags: Array.from(posSet) };
  } catch (e) {
    return null;
  }
}

async function fetchTatoebaExample(word) {
  try {
    const w = String(word || '').trim().toLowerCase();
    if (w.includes(' ')) return null;
    const url = 'https://api.tatoeba.org/unstable/sentences?lang=eng&q=' + encodeURIComponent(w) + '&sort=relevance&limit=10';
    const res = await fetchWithTimeout(url, {}, 10000);
    if (!res.ok) return null;
    const json = await res.json();
    const data = json?.data || [];
    let best = null;
    for (const item of data) {
      const text = String(item?.text || '');
      const ok = text && text.length <= 110 && text.toLowerCase().split(/[^a-z']/).includes(w);
      if (ok && (!best || text.length < best.length)) best = text;
    }
    return best;
  } catch (e) {
    return null;
  }
}

async function fetchSynonyms(word) {
  try {
    const url = 'https://api.datamuse.com/words?rel_syn=' + encodeURIComponent(word) + '&max=8';
    const res = await fetchWithTimeout(url, {}, 8000);
    if (!res.ok) return [];
    const arr = await res.json();
    return (arr || []).map((o) => o.word).filter((w) => w && !w.includes(' '));
  } catch (e) {
    return [];
  }
}

async function translate(text) {
  try {
    const url = 'https://api.mymemory.translated.net/get?q=' + encodeURIComponent(text) + '&langpair=en|zh-CN';
    const res = await fetchWithTimeout(url, {}, 10000);
    if (!res.ok) return null;
    const json = await res.json();
    const t = json?.responseData?.translatedText || '';
    if (t && !/MYMEMORY WARNING/i.test(t)) return t;
    return null;
  } catch (e) {
    return null;
  }
}

async function lookupFallback(word) {
  const english = await fetchEnglish(word);
  const chinese = await translate(word);
  let example = english?.example || '';
  if (!example) example = (await fetchTatoebaExample(word)) || '';
  const exampleZh = example ? (await translate(example)) || '' : '';
  const synonyms = await fetchSynonyms(word);
  return {
    phonetic: english?.phonetic || '',
    englishDef: english?.definition || '',
    chineseDef: chinese || '',
    example,
    exampleZh,
    synonyms,
    posTags: english?.posTags || [],
    forms: []
  };
}

async function lookup(word) {
  const key = normalize(word);
  if (cache.has(key)) return cache.get(key);
  const youdao = await fetchYoudao(word);
  if (youdao) { cachePut(key, youdao); return youdao; }
  const fb = await lookupFallback(word);
  cachePut(key, fb);
  return fb;
}

/** 联想词：英文前缀 → 候选 + 中文提示 */
async function suggest(prefix, limit = 10) {
  try {
    const url = 'https://dict.youdao.com/suggest?num=' + limit + '&ver=3.0&doctype=json&cache=false&le=en&q=' + encodeURIComponent(String(prefix).trim());
    const res = await fetchWithTimeout(url, { headers: { 'User-Agent': UA } }, 8000);
    if (!res.ok) return [];
    const body = await res.json();
    const entries = body?.data?.entries || [];
    const out = [];
    const seen = new Set();
    const p = String(prefix).trim().toLowerCase();
    for (const o of entries) {
      const w = String(o?.entry || '').trim();
      if (!w || !w.toLowerCase().startsWith(p)) continue;
      const k = w.toLowerCase();
      if (seen.has(k)) continue;
      seen.add(k);
      let ex = stripHtml(o?.explain || '');
      if (ex.length > 46) ex = ex.slice(0, 46).trimEnd() + '…';
      out.push({ word: w, explain: ex });
      if (out.length >= limit) break;
    }
    return out;
  } catch (e) {
    return [];
  }
}

/** 中文 → 英文候选：用有道 suggest 的中文词条表拆出英文对应词 */
async function suggestZh(query, limit = 18) {
  try {
    const url = 'https://dict.youdao.com/suggest?num=10&ver=3.0&doctype=json&cache=false&le=zh&q=' + encodeURIComponent(String(query).trim());
    const res = await fetchWithTimeout(url, { headers: { 'User-Agent': UA } }, 8000);
    if (!res.ok) return [];
    const body = await res.json();
    const entries = body?.data?.entries || [];
    const out = [];
    const seen = new Set();
    const english = /^[A-Za-z][A-Za-z'\- ]*$/;
    const singleStarts = new Set(); // 已经收录的单词（用来过滤 "important people" 这类凑数短语）
    for (const o of entries) {
      const zh = String(o?.entry || '').trim();
      const ex = String(o?.explain || '').trim();
      if (!zh || !ex) continue;
      for (const token of ex.split(/[;；]/)) {
        let w = token.trim().replace(/[.…]+$/, '').trim();
        if (!w) continue;
        if (/\b(sth|sb|one's)\b/i.test(w)) continue;
        if (!english.test(w)) continue;
        if (w.length > 32 || w.split(' ').length > 4) continue;
        const lw = w.toLowerCase();
        if (seen.has(lw)) continue;
        // "important people / important things" 这类：已经有 important 就不再凑数
        const words = lw.split(' ');
        if (words.length > 1 && singleStarts.has(words[0])) continue;
        seen.add(lw);
        if (words.length === 1) singleStarts.add(lw);
        out.push({ word: w, zh });
        if (out.length >= limit) return out;
      }
    }
    return out;
  } catch (e) {
    return [];
  }
}

function clearCache() { cache.clear(); }

module.exports = { lookup, suggest, suggestZh, translate, clearCache };
