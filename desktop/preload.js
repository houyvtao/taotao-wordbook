'use strict';
const { contextBridge, ipcRenderer } = require('electron');

const ALLOWED_EVENTS = [
  'state:push',
  'ai:delta',
  'ai:done',
  'ai:error',
  'ai:status',
  'search-ai:delta',
  'sync:status',
  'toast'
];

contextBridge.exposeInMainWorld('api', {
  getState: () => ipcRenderer.invoke('app:getState'),
  addWord: (text) => ipcRenderer.invoke('word:add', text),
  deleteWord: (key) => ipcRenderer.invoke('word:delete', key),
  regenerate: (key) => ipcRenderer.invoke('word:regenerate', key),
  favorite: (payload) => ipcRenderer.invoke('word:favorite', payload),
  markStudied: (word) => ipcRenderer.invoke('stats:mark', word),
  nextQuote: () => ipcRenderer.invoke('quote:next'),
  lookup: (word) => ipcRenderer.invoke('dict:lookup', word),
  suggest: (q) => ipcRenderer.invoke('dict:suggest', q),
  suggestZh: (q) => ipcRenderer.invoke('dict:suggestZh', q),
  searchAi: (payload) => ipcRenderer.invoke('search:ai', payload),
  cancelSearchAi: () => ipcRenderer.invoke('search:cancelAi'),
  saveAI: (cfg) => ipcRenderer.invoke('settings:saveAI', cfg),
  saveSync: (cfg) => ipcRenderer.invoke('settings:saveSync', cfg),
  setSettings: (patch) => ipcRenderer.invoke('settings:set', patch),
  syncNow: () => ipcRenderer.invoke('sync:now'),
  openExternal: (url) => ipcRenderer.invoke('app:openExternal', url),
  on: (channel, cb) => {
    if (!ALLOWED_EVENTS.includes(channel)) return () => {};
    const handler = (_event, data) => cb(data);
    ipcRenderer.on(channel, handler);
    return () => ipcRenderer.removeListener(channel, handler);
  }
});
