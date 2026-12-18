const { app, BrowserWindow, Menu, ipcMain, session } = require('electron');
const path = require('path');
const fs = require('fs');

let win;
// per-host request headers some streams insist on (filled in from the playlist)
let headerRules = {};

function create() {
  win = new BrowserWindow({
    width: 1280, height: 720, minWidth: 900, minHeight: 520,
    backgroundColor: '#0a0c12', title: 'Monke TV',
    icon: path.join(__dirname, 'assets', 'icon.png'),
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true, nodeIntegration: false,
      webSecurity: false,          // streams and guide come from many hosts
      autoplayPolicy: 'no-user-gesture-required'
    }
  });
  Menu.setApplicationMenu(null);
  win.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  win.webContents.on('will-navigate', (e) => e.preventDefault());
  win.loadFile('index.html');

  // test hook: save a picture of the window and quit
  if (process.env.MONKE_SHOT) {
    const shots = process.env.MONKE_SHOT.split(',');
    const keys = (process.env.MONKE_KEYS || '').split('|');
    let i = 0;
    const next = () => {
      win.webContents.capturePage().then((img) => {
        fs.writeFileSync(shots[i], img.toJPEG(80));
        i++;
        if (i >= shots.length) return app.quit();
        const js = keys[i - 1] || '';
        win.webContents.executeJavaScript(js).catch(() => {}).then(() => setTimeout(next, 2500));
      });
    };
    setTimeout(next, Number(process.env.MONKE_WAIT || 12000));
  }
}

ipcMain.on('header-rules', (_e, rules) => { headerRules = rules || {}; });
ipcMain.on('fullscreen', () => { if (win) win.setFullScreen(!win.isFullScreen()); });

app.whenReady().then(() => {
  session.defaultSession.webRequest.onBeforeSendHeaders((details, cb) => {
    const h = details.requestHeaders;
    try {
      const rule = headerRules[new URL(details.url).host];
      if (rule) {
        if (rule.referrer) h['Referer'] = rule.referrer;
        if (rule.agent) h['User-Agent'] = rule.agent;
      }
    } catch (e) { /* leave headers alone */ }
    cb({ requestHeaders: h });
  });
  create();
});
app.on('window-all-closed', () => app.quit());
