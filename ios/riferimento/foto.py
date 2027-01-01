# Fotografa le schermate dell'app Android vera (modalità «Prova senza account») e salva la posizione di ogni vista.
# Serve da modello: la versione iPhone deve venire uguale.
import subprocess, sys, re, time, os
OUT = sys.argv[1]; os.makedirs(OUT, exist_ok=True)
PK = 'com.kappagprime.primebroadcaster'
def sh(*a, **k): return subprocess.run(['adb', *a], capture_output=True, timeout=k.get('t', 60))
def shell(c): return sh('shell', c).stdout.decode('utf8', 'replace')
def albero(): return shell(f'dumpsys activity {PK}/.MainActivity')
def viste(d):
    out = []; pila = []; dentro = False
    for l in d.splitlines():
        if 'View Hierarchy:' in l: dentro = True; continue
        if not dentro: continue
        m = re.match(r'^(\s*)([\w.$]+)\{\w+ ([A-Z.]{9}) [A-Z.]{8,9} (-?\d+),(-?\d+)-(-?\d+),(-?\d+)(.*)\}', l)
        if not m: 
            if out: break
            continue
        liv = len(m[1]); 
        while pila and pila[-1][0] >= liv: pila.pop()
        x, y, r, b = map(int, m.groups()[3:7]); px, py = (pila[-1][1], pila[-1][2]) if pila else (0, 0); vis = m[3][0] == 'V' and (pila[-1][3] if pila else True)
        i = re.search(r'id/(\w+)', m[8]); out.append((i[1] if i else '', m[2], px + x, py + y, px + r, py + b, vis, liv)); pila.append((liv, px + x, py + y, vis))
    return out
def foto(n):
    open(f'{OUT}/{n}.png', 'wb').write(sh('exec-out', 'screencap', '-p').stdout)
    with open(f'{OUT}/{n}.txt', 'w') as f:
        for v in viste(albero()): f.write('%s%s %s %d,%d %d,%d %s\n' % (' ' * v[7], v[0] or '-', v[1], v[2], v[3], v[4], v[5], 'V' if v[6] else 'G'))
    print('foto', n, flush=True)
def tocca(i, k=0, lungo=False):
    l = [v for v in viste(albero()) if v[0] == i and v[6]]
    if len(l) <= k: print('!! non trovato', i, flush=True); return False
    v = l[k]; x = (v[2] + v[4]) // 2; y = (v[3] + v[5]) // 2
    shell(f'input swipe {x} {y} {x} {y} 700' if lungo else f'input tap {x} {y}'); time.sleep(1.6); return True
def testo(t):
    for _ in range(3):
        shell('uiautomator dump /sdcard/u.xml'); x = shell('cat /sdcard/u.xml')
        m = re.search(r'text="' + re.escape(t) + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)
        if m: a = list(map(int, m.groups())); shell(f'input tap {(a[0]+a[2])//2} {(a[1]+a[3])//2}'); time.sleep(1.6); return True
        time.sleep(1)
    print('!! testo non trovato', t, flush=True); return False
def indietro(): shell('input keyevent 4'); time.sleep(1.2)
def su(d=900): shell(f'input swipe 590 1700 590 {1700-d} 500'); time.sleep(1.5)

def davanti():
    if PK not in shell('dumpsys activity activities | grep ResumedActivity') + shell('dumpsys window | grep mCurrentFocus'): print('!! riapro l\'app', flush=True); shell(f'am start -n {PK}/.MainActivity'); time.sleep(4)
def chiudi():  # chiude finestre e fogli, non l'app
    for _ in range(4):
        f = shell('dumpsys window windows | grep -c "Window{.*' + PK + '"').strip()
        if int(f or 0) <= 1: return
        indietro()
def finestra(i, n, k=0, lungo=False):
    davanti()
    if tocca(i, k, lungo): time.sleep(1); foto(n)
    chiudi(); davanti()
def dentro(t, n):  # dentro una finestra: tocca una scritta e fotografa
    if testo(t): time.sleep(1); foto(n); return True

davanti(); foto('benvenuto')
tocca('welcomeDemo'); time.sleep(3); foto('home'); su(); foto('home2'); su(-900)
finestra('homeAccount', 'home_account')
tocca('navSend'); time.sleep(1); foto('invia'); su(1200); foto('invia2'); su(-1400); su(-1400)
tocca('navRegia'); time.sleep(3); foto('regia')
for v in ('viewChat', 'viewFeed', 'viewPos', 'viewControls', 'viewBoth'):
    if tocca(v): time.sleep(1); foto('regia_' + v)
finestra('regiaChannel', 'regia_canale'); finestra('regiaTeam', 'regia_team'); finestra('regiaAlerts', 'regia_avvisi'); finestra('regiaStream', 'regia_stop'); finestra('regiaProgram', 'regia_programma'); finestra('regiaRecord', 'regia_registra')
davanti(); tocca('navLive'); time.sleep(5); foto('diretta')
def sveglia(): shell('input tap 420 1000'); time.sleep(0.5)  # i tasti della diretta si nascondono dopo 5 secondi
for a, b in (('fsSettings', 'diretta_impostazioni'), ('fsTitle', 'diretta_titolo'), ('fsSources', 'diretta_fonti'), ('fsCenter', 'diretta_vai'), ('fsMic', 'diretta_mic')): sveglia(); finestra(a, b)
tocca('fsMic')
for a, b in (('fsAlerts', 'diretta_avvisi'), ('fsExposure', 'diretta_luce')):
    sveglia()
    if tocca(a): time.sleep(1); foto(b); tocca(a)
sveglia()
if tocca('fsPositions'): time.sleep(2); foto('diretta_sposta'); indietro(); time.sleep(1)
# telefono in orizzontale
davanti(); shell('settings put system user_rotation 1'); shell('cmd window user-rotation lock 1'); time.sleep(7); foto('orizz_diretta')
for a, b in (('navHome', 'orizz_home'), ('navSend', 'orizz_invia'), ('navRegia', 'orizz_regia')):
    if tocca(a): time.sleep(2); foto(b)
davanti(); shell('settings put system user_rotation 0'); shell('cmd window user-rotation lock 0'); time.sleep(5)
davanti(); foto('fine')
