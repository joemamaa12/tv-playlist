const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('monke', {
  headerRules: (rules) => ipcRenderer.send('header-rules', rules),
  fullscreen: () => ipcRenderer.send('fullscreen')
});
