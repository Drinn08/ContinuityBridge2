// Острівець з котом: прозоре вікно під рядком меню, без Dock, лише кнопки й кіт.
const { app, BrowserWindow, Tray, Menu, ipcMain, screen, clipboard, Notification, nativeImage } = require('electron');
const { execFile } = require('child_process');
const path = require('path');
const fs = require('fs');

// Журнал запуску: ~/Library/Logs/CatIsland.log (без жодних особистих даних)
function log(...a) {
  try { fs.appendFileSync(path.join(app.getPath('home'), 'Library', 'Logs', 'CatIsland.log'), new Date().toISOString() + ' ' + a.join(' ') + '\n'); } catch (_) {}
}
process.on('uncaughtException', e => log('uncaughtException', e && e.stack));
log('start', 'electron', process.versions.electron, 'arch', process.arch, 'macOS', process.getSystemVersion ? process.getSystemVersion() : '?', 'path', app.getAppPath());
if (!app.requestSingleInstanceLock()) { log('вже запущено'); app.quit(); }

const W = 520, H = 360;
let win, tray;
let clips = [];   // історія буфера лише в пам'яті, на диск не пишемо

function place() {
  const d = screen.getPrimaryDisplay();
  // workArea.y — одразу під рядком меню, тож виріз MacBook острівцю не заважає
  win.setBounds({ x: Math.round(d.bounds.x + (d.bounds.width - W) / 2), y: d.workArea.y, width: W, height: H });
}

function createWindow() {
  win = new BrowserWindow({
    width: W, height: H, frame: false, transparent: true, resizable: false, hasShadow: false,
    skipTaskbar: true, focusable: true, show: false, backgroundColor: '#00000000',
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, nodeIntegration: false, sandbox: true },
  });
  win.setAlwaysOnTop(true, 'screen-saver');
  win.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true });
  win.setIgnoreMouseEvents(true, { forward: true });
  place();
  win.loadFile(path.join(__dirname, 'renderer', 'index.html'));
  let shown = false;
  const show = why => { if (shown || win.isDestroyed()) return; shown = true; place(); win.showInactive(); log('вікно показано', why, JSON.stringify(win.getBounds())); };
  win.once('ready-to-show', () => show('ready-to-show'));
  win.webContents.on('did-finish-load', () => { log('сторінка завантажена'); setTimeout(() => show('did-finish-load'), 500); });
  win.webContents.on('did-fail-load', (_e, c, d) => log('did-fail-load', c, d));
  win.webContents.on('render-process-gone', (_e, d) => log('render-process-gone', d.reason));
  win.webContents.on('console-message', (_e, lvl, msg) => { if (lvl >= 2) log('renderer:', msg); });
  screen.on('display-metrics-changed', place);
}

function pollClipboard() {
  let last = clipboard.readText();
  setInterval(() => {
    const t = clipboard.readText();
    if (t && t !== last) {
      last = t;
      clips = [t, ...clips.filter(c => c !== t)].slice(0, 8);
      if (win && !win.isDestroyed()) win.webContents.send('clips', clips);
    }
  }, 1200);
}

// Музика через AppleScript: Music або Spotify, що з них запущено
function osa(script) {
  return new Promise(res => execFile('osascript', ['-e', script], { timeout: 3000 }, (e, out) => res(e ? '' : String(out).trim())));
}
async function music(cmd) {
  const apps = ['Spotify', 'Music'];
  for (const a of apps) {
    const running = await osa(`application "${a}" is running`);
    if (running !== 'true') continue;
    if (cmd === 'info') {
      const st = await osa(`tell application "${a}" to player state as string`);
      const info = await osa(`tell application "${a}" to (name of current track) & " — " & (artist of current track)`);
      return { app: a, playing: st === 'playing', title: info };
    }
    const verb = { toggle: 'playpause', next: 'next track', prev: 'previous track' }[cmd];
    if (verb) await osa(`tell application "${a}" to ${verb}`);
    return { app: a };
  }
  return { app: null };
}

app.whenReady().then(() => {
  log('ready');
  if (app.dock) app.dock.hide();
  createWindow();
  pollClipboard();

  const img = nativeImage.createFromPath(path.join(__dirname, 'cat', 'cat.png')).crop({ x: 0, y: 80, width: 58, height: 40 }).resize({ height: 16 });
  tray = new Tray(img);
  tray.setToolTip('Cat Island');
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: 'Показати острівець', click: () => { place(); win.showInactive(); } },
    { label: 'Автозапуск', type: 'checkbox', checked: app.getLoginItemSettings().openAtLogin, click: m => app.setLoginItemSettings({ openAtLogin: m.checked }) },
    { type: 'separator' },
    { label: 'Вийти', click: () => app.quit() },
  ]));

  ipcMain.on('mouse', (_e, over) => win.setIgnoreMouseEvents(!over, { forward: true }));
  ipcMain.on('notify', (_e, title, body) => { if (Notification.isSupported()) new Notification({ title: String(title).slice(0, 80), body: String(body || '').slice(0, 200) }).show(); });
  ipcMain.on('copy', (_e, t) => clipboard.writeText(String(t)));
  ipcMain.handle('music', (_e, cmd) => music(cmd));
  ipcMain.handle('clips', () => clips);
  ipcMain.on('quit', () => app.quit());
});
app.on('window-all-closed', () => {});
