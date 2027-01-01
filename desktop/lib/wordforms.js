'use strict';
/**
 * 词形变化：内置不规则动词表 + 规则变形（与手机端 WordForms.kt 保持一致）。
 */

const IRREGULAR = {
  be: ['was/were', 'been'], have: ['had', 'had'], do: ['did', 'done'], go: ['went', 'gone'],
  say: ['said', 'said'], get: ['got', 'gotten'], make: ['made', 'made'], know: ['knew', 'known'],
  take: ['took', 'taken'], see: ['saw', 'seen'], come: ['came', 'come'], think: ['thought', 'thought'],
  give: ['gave', 'given'], find: ['found', 'found'], tell: ['told', 'told'], feel: ['felt', 'felt'],
  leave: ['left', 'left'], put: ['put', 'put'], bring: ['brought', 'brought'], begin: ['began', 'begun'],
  keep: ['kept', 'kept'], hold: ['held', 'held'], write: ['wrote', 'written'], stand: ['stood', 'stood'],
  hear: ['heard', 'heard'], let: ['let', 'let'], mean: ['meant', 'meant'], meet: ['met', 'met'],
  run: ['ran', 'run'], pay: ['paid', 'paid'], sit: ['sat', 'sat'], speak: ['spoke', 'spoken'],
  lie: ['lay', 'lain'], lead: ['led', 'led'], read: ['read', 'read'], grow: ['grew', 'grown'],
  lose: ['lost', 'lost'], fall: ['fell', 'fallen'], send: ['sent', 'sent'], build: ['built', 'built'],
  understand: ['understood', 'understood'], draw: ['drew', 'drawn'], break: ['broke', 'broken'],
  spend: ['spent', 'spent'], cut: ['cut', 'cut'], rise: ['rose', 'risen'], drive: ['drove', 'driven'],
  buy: ['bought', 'bought'], wear: ['wore', 'worn'], choose: ['chose', 'chosen'], eat: ['ate', 'eaten'],
  sleep: ['slept', 'slept'], fight: ['fought', 'fought'], drink: ['drank', 'drunk'], win: ['won', 'won'],
  teach: ['taught', 'taught'], catch: ['caught', 'caught'], sell: ['sold', 'sold'], beat: ['beat', 'beaten'],
  sing: ['sang', 'sung'], hit: ['hit', 'hit'], swim: ['swam', 'swum'], ring: ['rang', 'rung'],
  shake: ['shook', 'shaken'], blow: ['blew', 'blown'], fly: ['flew', 'flown'], ride: ['rode', 'ridden'],
  show: ['showed', 'shown'], throw: ['threw', 'thrown'], stick: ['stuck', 'stuck'], strike: ['struck', 'struck'],
  forget: ['forgot', 'forgotten'], hide: ['hid', 'hidden'], steal: ['stole', 'stolen'], tear: ['tore', 'torn'],
  wake: ['woke', 'woken'], weave: ['wove', 'woven'], seek: ['sought', 'sought'], hurt: ['hurt', 'hurt'],
  shut: ['shut', 'shut'], spread: ['spread', 'spread'], mistake: ['mistook', 'mistaken']
};

function isCvc(w) {
  if (w.length < 3) return false;
  const vowels = 'aeiou';
  const a = w[w.length - 3].toLowerCase();
  const b = w[w.length - 2].toLowerCase();
  const c = w[w.length - 1].toLowerCase();
  if ('wxy'.includes(c)) return false;
  return !vowels.includes(a) && vowels.includes(b) && !vowels.includes(c);
}
const endsWithConsonantY = (w) => w.endsWith('y') && w.length > 1 && !'aeiou'.includes(w[w.length - 2]);

function regularPast(w) {
  if (w.endsWith('e')) return w + 'd';
  if (endsWithConsonantY(w)) return w.slice(0, -1) + 'ied';
  if (isCvc(w)) return w + w[w.length - 1] + 'ed';
  return w + 'ed';
}
function regularIng(w) {
  if (w.endsWith('ie')) return w.slice(0, -2) + 'ying';
  if (w.endsWith('e') && !w.endsWith('ee') && w !== 'be') return w.slice(0, -1) + 'ing';
  if (isCvc(w)) return w + w[w.length - 1] + 'ing';
  return w + 'ing';
}
function regularThird(w) {
  if (['s', 'x', 'z'].some((c) => w.endsWith(c)) || w.endsWith('ch') || w.endsWith('sh')) return w + 'es';
  if (endsWithConsonantY(w)) return w.slice(0, -1) + 'ies';
  return w + 's';
}
const regularPlural = regularThird;
function comparative(w) {
  if (endsWithConsonantY(w)) return w.slice(0, -1) + 'ier';
  if (w.endsWith('e')) return w + 'r';
  if (isCvc(w) && w.length <= 6) return w + w[w.length - 1] + 'er';
  return 'more ' + w;
}
function superlative(w) {
  if (endsWithConsonantY(w)) return w.slice(0, -1) + 'iest';
  if (w.endsWith('e')) return w + 'st';
  if (isCvc(w) && w.length <= 6) return w + w[w.length - 1] + 'est';
  return 'most ' + w;
}

/** posTags: array/set of 'noun' | 'verb' | 'adjective' | 'adverb' ... */
function forWord(word, posTags) {
  const w = String(word || '').trim().toLowerCase();
  if (!w || w.includes(' ') || w.length > 24) return [];
  const tags = Array.from(posTags || []).map((t) => String(t).toLowerCase());
  const isVerb = tags.some((t) => t.startsWith('verb'));
  const isNoun = tags.some((t) => t.startsWith('noun'));
  const isAdj = tags.some((t) => t.startsWith('adjective'));
  if (!isVerb && !isNoun && !isAdj) return [];
  const forms = [];
  if (isVerb) {
    const ir = IRREGULAR[w];
    if (ir) {
      forms.push({ label: '过去式', word: ir[0] });
      forms.push({ label: '过去分词', word: ir[1] });
    } else {
      forms.push({ label: '过去式', word: regularPast(w) });
      forms.push({ label: '过去分词', word: regularPast(w) });
    }
    forms.push({ label: '现在分词', word: regularIng(w) });
    forms.push({ label: '三单', word: regularThird(w) });
  }
  if (isNoun) forms.push({ label: '复数', word: regularPlural(w) });
  if (isAdj) {
    forms.push({ label: '比较级', word: comparative(w) });
    forms.push({ label: '最高级', word: superlative(w) });
  }
  return forms.filter((f) => f.word);
}

/** 从释义文本里解析词性，供本地推算词形 */
function posTagsFromMeaning(meaning) {
  const tags = new Set();
  const text = String(meaning || '');
  const lines = text.split('\n');
  for (let line of lines) {
    line = line.trim();
    if (!line) continue;
    const m = line.match(/^([a-zA-Z]{1,5})\.\s/);
    const token = m ? m[1].toLowerCase() : '';
    if (token === 'n' || token === 'noun') tags.add('noun');
    else if (token === 'v' || token === 'vt' || token === 'vi' || token === 'verb') tags.add('verb');
    else if (token === 'adj' || token === 'adjective') tags.add('adjective');
    else if (token === 'adv' || token === 'adverb') tags.add('adverb');
  }
  if (text.includes('noun.')) tags.add('noun');
  if (text.includes('verb.')) tags.add('verb');
  if (text.includes('adjective.')) tags.add('adjective');
  return tags;
}

module.exports = { forWord, posTagsFromMeaning, IRREGULAR };
