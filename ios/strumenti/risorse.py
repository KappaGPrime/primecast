#!/usr/bin/env python3
"""Dalle risorse Android ricava R.kt e BuildConfig.kt per la versione iPhone e copia i file che servono all'app.
Uso: risorse.py <cartella android/app/src/main> <cartella sorgenti generati> <cartella risorse>"""
import os, re, sys, shutil, json, hashlib
main, out, dst = sys.argv[1:4]
res = os.path.join(main, 'res')
os.makedirs(out, exist_ok=True)
shutil.rmtree(dst, ignore_errors=True); os.makedirs(dst)
R = {}
def add(t, n): R.setdefault(t, {}).setdefault(n.replace('.', '_'), n)
for d in sorted(os.listdir(res)):
    t = d.split('-')[0]
    for f in sorted(os.listdir(os.path.join(res, d))):
        p = os.path.join(res, d, f)
        if t == 'values':
            s = re.sub(r'<!--.*?-->', '', open(p, encoding='utf8').read(), flags=re.S)
            for n in re.findall(r'<color name="([^"]+)"', s): add('color', n)
            for n in re.findall(r'<string name="([^"]+)"', s): add('string', n)
            for n in re.findall(r'<style name="([^"]+)"', s): add('style', n)
            for n in re.findall(r'<item name="([^"]+)" type="id"', s): add('id', n)
        elif t in ('mipmap', 'xml', 'raw'):
            if t == 'mipmap': add('mipmap', f.split('.')[0])
            continue
        else:
            add(t, f.split('.')[0])
        os.makedirs(os.path.join(dst, 'res', d), exist_ok=True)
        shutil.copy(p, os.path.join(dst, 'res', d, f))
        if f.endswith('.xml'):
            for n in re.findall(r'@\+id/(\w+)', open(p, encoding='utf8').read()): add('id', n)
add('mipmap', 'ic_launcher')
if os.path.isdir(os.path.join(main, 'assets')): shutil.copytree(os.path.join(main, 'assets'), os.path.join(dst, 'assets'))
# frasi che valgono solo su Android, riscritte per iPhone (e la traduzione inglese)
FRASI = {
    'Quando Android lo chiede scegli «Una singola app»: notifiche e messaggi non finiscono in live.': ('Quando l’iPhone lo chiede premi «Avvia trasmissione»: si vede tutto lo schermo. Per non mostrare le notifiche: Impostazioni → Notifiche → Condivisione schermo, spegni «Consenti notifiche» (basta una volta).', 'When iPhone asks, tap «Start Broadcast»: the whole screen is shown. To keep notifications out: Settings → Notifications → Screen Sharing, turn off «Allow Notifications» (just once).'),
    'Quando Android lo chiede scegli «Una singola app».': ('Quando l’iPhone lo chiede premi «Avvia trasmissione».', 'When iPhone asks, tap «Start Broadcast».'),
}
for d in os.listdir(os.path.join(dst, 'res')):
    if not d.startswith('layout'): continue
    for f in os.listdir(os.path.join(dst, 'res', d)):
        q = os.path.join(dst, 'res', d, f); t = open(q, encoding='utf8').read(); n = t
        for a, (b, _) in FRASI.items(): n = n.replace(a, b)
        if n != t: open(q, 'w', encoding='utf8').write(n)
q = os.path.join(dst, 'assets/i18n/en.json'); en = json.load(open(q, encoding='utf8')); en.update({b: c for b, c in FRASI.values()})
en.update({"L'iPhone chiede di avviare la trasmissione a ogni diretta (è una regola del telefono, non si può dare una volta per sempre): serve solo per far sentire in diretta i suoni degli overlay, come gli avvisi. Lo schermo non va in onda.": "iPhone asks you to start the broadcast every stream (it's a phone rule, it can't be granted once and for all): it's only needed so overlay sounds, like alerts, can be heard in the stream. The screen doesn't go live.", 'Nessuna voce trovata: scaricala da Impostazioni, Accessibilità, Contenuto letto ad alta voce.': 'No voice found: download one from Settings, Accessibility, Spoken Content.'})
for k in list(en):
    if k.startswith('Android non ha permesso'): en[k.replace('Android', "L'iPhone", 1)] = en[k].replace('Android', 'iPhone', 1)
json.dump(en, open(q, 'w', encoding='utf8'), ensure_ascii=False, indent=0)
types = sorted(R)
L = ['// Generato da ios/strumenti/risorse.py: non modificare a mano', 'package com.kappagprime.primebroadcaster', '', 'object R {']
table = []
for ti, t in enumerate(types):
    L.append(f'    object {t} {{')
    for i, n in enumerate(sorted(R[t])):
        v = 0x7f000000 | (ti + 1) << 16 | i
        L.append(f'        const val {n} = {v}')
        table.append((v, t, R[t][n]))
    L.append('    }')
L += ['}', '']
open(os.path.join(out, 'R.kt'), 'w').write('\n'.join(L))
open(os.path.join(dst, 'tabella.txt'), 'w').write('\n'.join(f'{v}\t{t}\t{n}' for v, t, n in table))
spec = json.load(open(os.path.join(main, '../../../../buildspec.json')))
ver = spec['version']; a = [int(x) for x in ver.split('.')]
commit = os.environ.get('GITHUB_SHA', '')
open(os.path.join(out, 'BuildConfig.kt'), 'w').write(f'''// Generato da ios/strumenti/risorse.py: non modificare a mano
package com.kappagprime.primebroadcaster

object BuildConfig {{
    const val DEBUG = false
    const val APPLICATION_ID = "com.kappagprime.primebroadcaster"
    const val VERSION_CODE = {a[0]*10000+a[1]*100+a[2]}
    const val VERSION_NAME = "{ver}"
    const val COMMIT = "{commit}"
    const val PLAY = true // niente aggiornamento automatico dell'app: lo fa l'App Store
    const val CHANNEL = "prova"
}}
''')
print(len(table), 'risorse')
