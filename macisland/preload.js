const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('api', {
  mouse: over => ipcRenderer.send('mouse', !!over),
  notify: (t, b) => ipcRenderer.send('notify', t, b),
  copy: t => ipcRenderer.send('copy', t),
  music: cmd => ipcRenderer.invoke('music', cmd),
  clips: () => ipcRenderer.invoke('clips'),
  onClips: cb => ipcRenderer.on('clips', (_e, c) => cb(c)),
});
