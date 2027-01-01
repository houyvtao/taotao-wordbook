'use strict';
/**
 * AI 单词讲解（OpenAI 兼容接口）。
 * 默认：智谱 GLM-4.7-Flash（免费），base https://open.bigmodel.cn/api/paas/v4
 * 备选：硅基流动（免费）、DeepSeek（付费）、自定义。
 * 提示词、版式校验、流式解析与手机端 AiHelper.kt 保持完全一致，保证两端口径相同、讲解可互相通用。
 */

const PRESETS = [
  {
    id: 'zhipu',
    label: '智谱 GLM（免费）',
    base: 'https://open.bigmodel.cn/api/paas/v4',
    model: 'glm-4.7-flash',
    note: 'GLM-4.7-Flash 免费：去 bigmodel.cn（智谱开放平台）注册登录 → 控制台 → API Keys → 新建一个，粘贴到下面即可。'
  },
  {
    id: 'siliconflow',
    label: '硅基流动（免费）',
    base: 'https://api.siliconflow.cn/v1',
    model: 'Qwen/Qwen3-8B',
    note: '9B 以下开源模型永久免费不限量，但免费池较慢：去 cloud.siliconflow.cn 注册创建 API Key。'
  },
  {
    id: 'deepseek',
    label: 'DeepSeek（付费）',
    base: 'https://api.deepseek.com',
    model: 'deepseek-flash',
    note: '国内最快一档；按量计费很便宜：去 platform.deepseek.com 充值并创建 API Key。'
  }
];
const DEFAULT_BASE = 'https://open.bigmodel.cn/api/paas/v4';
const DEFAULT_MODEL = 'glm-4.7-flash';

const SYSTEM_PROMPT =
  '你是一位资深雅思老师，雅思 8.5 分水平，熟悉雅思口语和写作评分标准（词汇资源 Lexical Resource 7~8 分的要求：灵活使用多样词汇、地道搭配、准确语域）。你擅长用中文帮学生记单词、短语和地道表达，回答不加 Markdown 标记。';

/** 去掉模型可能输出的思考过程块 */
function stripThink(raw) {
  let out = String(raw || '');
  const open = '<' + 'think' + '>';
  const close = '<' + '/' + 'think' + '>';
  for (;;) {
    const a = out.indexOf(open);
    if (a < 0) break;
    const b = out.indexOf(close, a);
    out = b < 0 ? out.substring(0, a) : out.substring(0, a) + out.substring(b + close.length);
  }
  return out;
}

/** 已保存的讲解是否是当前正常新版式（带小数评分、空格没被吞、没有 null 残留），否则重讲 */
function isFreshNote(note) {
  const n = String(note || '');
  if (!n.includes('【重要程度】')) return false;
  if (n.includes('nullnull') || n.includes('【重要程度】null')) return false;
  if (!/\d+\.\d\s*\/\s*10/.test(n)) return false;
  let spaces = 0;
  for (const ch of n) if (ch === ' ') spaces++;
  if (spaces < 3) return false;
  return /[A-Za-z]{2,} [A-Za-z]{2,}/.test(n);
}

function buildUserPrompt(word, meaning, zhMode) {
  const brief = String(meaning || '')
    .split('\n')
    .map((s) => s.trim())
    .filter(Boolean)
    .slice(0, 2)
    .join('；');
  if (zhMode) {
    let s = '';
    s += `中文「${word}」对应多个英文表达。请以雅思 8 分标准，给正在冲 8 分的学生梳理，用中文输出下面几部分（每个小标题单独起行，标题用【】，不要用任何 markdown 符号）：\n`;
    s += '【重要程度】给这个中文意思在雅思听说读写里的重要程度打分，满分 10 分，格式「X.X/10」，保留一位小数（如 8.5/10、7.0/10），按重要程度更细致地区分，再用一句话说明原因（如口语 Part 1/3、写作 Task 2 常不常考，是否值得优先背）。\n';
    s += '【推荐表达】列出 6~10 个最常用的英文单词/短语（优先雅思高频，基础词和 8 分升级表达都要有），每个后面用括号标注：词性、语域（正式/中性/口语）、是 6~7 分常用还是 8 分升级表达、常见搭配。\n';
    s += '【作文例句】从推荐里选最合适的一个书面表达，写 1 个雅思写作 Task 2 议论文风格的例句（英文 + 中文翻译）。\n';
    s += '【口语例句】从推荐里选最合适的一个口语表达，写 1 个雅思口语 Part 3 自然口语句子（英文 + 中文翻译）。\n';
    s += '【高分例句】再写 1 个通用高分例句（英文 + 中文翻译），体现地道搭配或高级句式。\n';
    if (brief) s += `词典候选（可参考，不必全列）：${brief}。\n`;
    s += '用中文，总共 300~400 字。不要用 markdown 符号（如 **、#、- 列表）。';
    return s;
  }
  let s = `请以雅思 8 分标准，给正在冲 8 分的学生讲词条 "${word}"（可能是单词、短语或句子）。`;
  if (brief) s += `参考释义：${brief}。`;
  s += '\n请用中文输出下面几部分（每个小标题单独起行，标题用【】，不要用任何 markdown 符号）：\n';
  s += '【重要程度】给这个词条在雅思里的重要程度打分，满分 10 分，格式「X.X/10」，保留一位小数（如 8.5/10、7.0/10），按重要程度更细致地区分；再用一句话说明原因（在雅思口语/写作/阅读里出现的频率、是否值得优先背）。\n';
  s += '【8 分搭配与近义】给 4~6 个高频搭配、近义短语或升级表达，每个附简短中文；标出哪些是 8 分加分表达。\n';
  s += '【作文例句】写 1 个雅思写作 Task 2 议论文风格的例句（正式书面语境，英文 + 中文翻译）。\n';
  s += '【口语例句】写 1 个雅思口语 Part 3 自然口语句子（英文 + 中文翻译）。\n';
  s += '【高分例句】写 1 个通用高分例句（英文 + 中文翻译），体现地道搭配或高级句式。\n';
  s += '【易错提醒】常见中式英语或误用提醒；没有就写「无」。\n';
  s += '总共 300~400 字，信息要具体、可背可用，不要泛泛而谈。';
  return s;
}

function endpointOf(base) {
  const b = String(base || DEFAULT_BASE).trim().replace(/\/+$/, '');
  return b.endsWith('/chat/completions') ? b : b + '/chat/completions';
}

function friendlyError(status) {
  switch (status) {
    case 401:
    case 403:
      return 'API Key 无效或已过期，请重新填写';
    case 402:
      return '账户余额不足，请更换免费模型或充值';
    case 429:
      return '请求太频繁或免费额度用完了，歇一会儿再试';
    default:
      return `AI 服务暂时不可用（${status}），稍后再试`;
  }
}

/**
 * 流式讲解。
 * @param {object} opts {base, key, model, word, meaning, zhMode, onDelta, signal}
 * @returns {Promise<{ok:boolean,text?:string,error?:string,aborted?:boolean}>}
 */
async function streamExplain(opts) {
  const { base, key, model, word, meaning, zhMode, onDelta, signal } = opts;
  if (!key || !String(key).trim()) return { ok: false, error: '还没有填写 API Key' };

  const payload = {
    model: model || DEFAULT_MODEL,
    stream: true,
    temperature: 0.6,
    max_tokens: 1400,
    messages: [
      { role: 'system', content: SYSTEM_PROMPT },
      { role: 'user', content: buildUserPrompt(word, meaning, zhMode) }
    ]
  };
  if (String(base).includes('bigmodel.cn')) {
    // 智谱：关闭深度思考，直接出讲解，速度快很多
    payload.thinking = { type: 'disabled' };
  } else if (String(base).includes('siliconflow') && String(model).toLowerCase().includes('qwen3')) {
    payload.enable_thinking = false;
  }

  let res;
  try {
    res = await fetch(endpointOf(base), {
      method: 'POST',
      headers: {
        Authorization: 'Bearer ' + String(key).trim(),
        'Content-Type': 'application/json',
        Accept: 'text/event-stream'
      },
      body: JSON.stringify(payload),
      signal
    });
  } catch (e) {
    if (e && (e.name === 'AbortError' || e.code === 'ABORT_ERR')) return { ok: false, aborted: true, error: '已取消' };
    return { ok: false, error: '网络连接失败，请检查网络后重试' };
  }

  if (!res.ok) {
    // 有些兼容接口忽略 stream 直接返回整段结果
    let detail = '';
    try { detail = await res.text(); } catch (_) { /* ignore */ }
    let msg = friendlyError(res.status);
    if (detail && res.status !== 401 && res.status !== 403) {
      try {
        const j = JSON.parse(detail);
        const m = j?.error?.message || j?.message;
        if (m) msg = `${msg}`;
      } catch (_) { /* ignore */ }
    }
    return { ok: false, error: msg, status: res.status };
  }

  const ctype = (res.headers.get('content-type') || '').toLowerCase();
  // 返回的是普通 JSON（接口不支持流式）时直接解析
  if (ctype.includes('application/json') && !ctype.includes('event-stream')) {
    try {
      const j = await res.json();
      const content = stripThink(j?.choices?.[0]?.message?.content || '').trim();
      if (!content) return { ok: false, error: 'AI 没有返回内容，请重试' };
      if (onDelta) onDelta(content);
      return { ok: true, text: content };
    } catch (e) {
      return { ok: false, error: 'AI 返回的内容无法解析，请重试' };
    }
  }

  const decoder = new TextDecoder('utf-8');
  const reader = res.body.getReader();
  let buf = '';
  let acc = '';
  let lastEmit = 0;
  let done = false;
  try {
    while (!done) {
      const { value, done: streamDone } = await reader.read();
      if (streamDone) break;
      buf += decoder.decode(value, { stream: true });
      let nl;
      while ((nl = buf.indexOf('\n')) >= 0) {
        const line = buf.slice(0, nl).trim();
        buf = buf.slice(nl + 1);
        if (!line.startsWith('data:')) continue;
        const data = line.replace(/^data:\s*/, '').trim();
        if (!data) continue;
        if (data === '[DONE]') { done = true; break; }
        try {
          const j = JSON.parse(data);
          const delta = j?.choices?.[0]?.delta?.content;
          if (typeof delta === 'string' && delta.length) {
            acc += delta;
            const now = Date.now();
            if (onDelta && now - lastEmit >= 24) {
              lastEmit = now;
              onDelta(stripThink(acc));
            }
          }
        } catch (_) { /* 忽略单行解析错误 */ }
      }
    }
  } catch (e) {
    if (e && (e.name === 'AbortError' || e.code === 'ABORT_ERR')) return { ok: false, aborted: true, error: '已取消' };
    return { ok: false, error: '网络连接中断，请检查网络后重试' };
  }

  const text = stripThink(acc).trim();
  if (!text) return { ok: false, error: 'AI 没有返回内容，请重试' };
  if (onDelta) onDelta(text);
  return { ok: true, text };
}

module.exports = {
  PRESETS,
  DEFAULT_BASE,
  DEFAULT_MODEL,
  isFreshNote,
  stripThink,
  buildUserPrompt,
  streamExplain
};
