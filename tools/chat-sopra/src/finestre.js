// Funzioni di Windows per trovare Discord, seguirne la finestra e "attaccarci" la chat.
let api = null;
try {
  if (process.platform === 'win32') {
    const koffi = require('koffi');
    const user32 = koffi.load('user32.dll');
    const kernel32 = koffi.load('kernel32.dll');
    koffi.struct('RECT_CS', { left: 'long', top: 'long', right: 'long', bottom: 'long' });
    api = {
      GetForegroundWindow: user32.func('intptr_t __stdcall GetForegroundWindow()'),
      GetWindowThreadProcessId: user32.func('uint32_t __stdcall GetWindowThreadProcessId(intptr_t hWnd, _Out_ uint32_t *pid)'),
      GetWindowRect: user32.func('bool __stdcall GetWindowRect(intptr_t hWnd, _Out_ RECT_CS *rect)'),
      IsIconic: user32.func('bool __stdcall IsIconic(intptr_t hWnd)'),
      IsWindow: user32.func('bool __stdcall IsWindow(intptr_t hWnd)'),
      IsWindowVisible: user32.func('bool __stdcall IsWindowVisible(intptr_t hWnd)'),
      SetWindowLongPtrW: user32.func('intptr_t __stdcall SetWindowLongPtrW(intptr_t hWnd, int index, intptr_t value)'),
      OpenProcess: kernel32.func('intptr_t __stdcall OpenProcess(uint32_t access, bool inherit, uint32_t pid)'),
      QueryFullProcessImageNameW: kernel32.func('bool __stdcall QueryFullProcessImageNameW(intptr_t h, uint32_t flags, void *buf, _Inout_ uint32_t *size)'),
      CloseHandle: kernel32.func('bool __stdcall CloseHandle(intptr_t h)'),
    };
  }
} catch (e) { console.error('finestre', e); api = null; }

const nomiProcessi = new Map(); // pid -> nome exe
function nomeProcesso(pid) {
  if (nomiProcessi.has(pid)) return nomiProcessi.get(pid);
  let nome = '';
  const h = api.OpenProcess(0x1000, false, pid);
  if (h) {
    const buf = Buffer.alloc(2080);
    const dim = [1040];
    if (api.QueryFullProcessImageNameW(h, 0, buf, dim)) nome = buf.toString('utf16le', 0, dim[0] * 2).split('\\').pop().toLowerCase();
    api.CloseHandle(h);
  }
  if (nomiProcessi.size > 300) nomiProcessi.clear();
  nomiProcessi.set(pid, nome);
  return nome;
}

function rettangolo(hwnd) {
  const r = {};
  if (!api.GetWindowRect(hwnd, r)) return null;
  return { x: r.left, y: r.top, width: r.right - r.left, height: r.bottom - r.top };
}

// La finestra che stai usando adesso: { hwnd, pid, exe, rect }
function finestraInPrimoPiano() {
  if (!api) return null;
  const hwnd = api.GetForegroundWindow();
  if (!hwnd) return null;
  const pid = [0];
  api.GetWindowThreadProcessId(hwnd, pid);
  return { hwnd, pid: pid[0], exe: nomeProcesso(pid[0]), rect: rettangolo(hwnd) };
}

// Stato di una finestra precisa (quella di Discord)
function stato(hwnd) {
  if (!api || !hwnd || !api.IsWindow(hwnd)) return null;
  return { visibile: api.IsWindowVisible(hwnd), ridotta: api.IsIconic(hwnd), rect: rettangolo(hwnd) };
}

// Attacca la finestra della chat a quella di Discord: sta sempre appena sopra Discord,
// ma sotto alle altre finestre che metti davanti, e sparisce se riduci Discord.
function attacca(hwndChat, hwndDiscord) {
  if (!api) return;
  api.SetWindowLongPtrW(hwndChat, -8 /* GWLP_HWNDPARENT */, hwndDiscord || 0);
}

function eDiscord(exe) { return /^discord(canary|ptb)?\.exe$/.test(exe || ''); }

module.exports = { disponibile: () => !!api, finestraInPrimoPiano, stato, attacca, eDiscord };
