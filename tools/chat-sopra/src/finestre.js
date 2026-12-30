// Legge da Windows quale finestra è in primo piano e dove si trova (per seguire Discord).
let api = null;
try {
  if (process.platform === 'win32') {
    const koffi = require('koffi');
    const user32 = koffi.load('user32.dll');
    const kernel32 = koffi.load('kernel32.dll');
    const RECT = koffi.struct('RECT_CS', { left: 'long', top: 'long', right: 'long', bottom: 'long' });
    api = {
      RECT,
      GetForegroundWindow: user32.func('void * __stdcall GetForegroundWindow()'),
      GetWindowThreadProcessId: user32.func('uint32_t __stdcall GetWindowThreadProcessId(void *hWnd, _Out_ uint32_t *pid)'),
      GetWindowRect: user32.func('bool __stdcall GetWindowRect(void *hWnd, _Out_ RECT_CS *rect)'),
      IsIconic: user32.func('bool __stdcall IsIconic(void *hWnd)'),
      OpenProcess: kernel32.func('void * __stdcall OpenProcess(uint32_t access, bool inherit, uint32_t pid)'),
      QueryFullProcessImageNameW: kernel32.func('bool __stdcall QueryFullProcessImageNameW(void *h, uint32_t flags, void *buf, _Inout_ uint32_t *size)'),
      CloseHandle: kernel32.func('bool __stdcall CloseHandle(void *h)'),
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
    if (api.QueryFullProcessImageNameW(h, 0, buf, dim)) {
      nome = buf.toString('utf16le', 0, dim[0] * 2).split('\\').pop().toLowerCase();
    }
    api.CloseHandle(h);
  }
  if (nomiProcessi.size > 300) nomiProcessi.clear();
  nomiProcessi.set(pid, nome);
  return nome;
}

// Restituisce { pid, exe, rect: {x,y,width,height}, ridotta } della finestra in primo piano, oppure null
function finestraInPrimoPiano() {
  if (!api) return null;
  const hwnd = api.GetForegroundWindow();
  if (!hwnd) return null;
  const pid = [0];
  api.GetWindowThreadProcessId(hwnd, pid);
  const r = {};
  api.GetWindowRect(hwnd, r);
  return {
    pid: pid[0],
    exe: nomeProcesso(pid[0]),
    ridotta: api.IsIconic(hwnd),
    rect: { x: r.left, y: r.top, width: r.right - r.left, height: r.bottom - r.top },
  };
}

function eDiscord(exe) { return /^discord(canary|ptb)?\.exe$/.test(exe || ''); }

module.exports = { disponibile: () => !!api, finestraInPrimoPiano, eDiscord };
