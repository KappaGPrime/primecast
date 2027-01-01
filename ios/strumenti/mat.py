# Scioglie gli stili Material/AppCompat/Android (dai file veri) nei valori finali: mat.py <cartella rif> <stile>...
import sys, re, glob, xml.etree.ElementTree as E
R = sys.argv[1]; S = {}; V = {}
fs = glob.glob(R + '/android/values/*.xml'); fs = [f for f in fs if not re.search('leanback|_car|public', f)]
for d, l in (('a', fs), ('p', glob.glob(R + '/appcompat/values/*.xml')), ('m', glob.glob(R + '/material/values/*.xml')), ('v', glob.glob(R + '/material/values-v31/*.xml')), ('x', ['/home/claude/primecast/android/app/src/main/res/values/themes.xml', '/home/claude/primecast/android/app/src/main/res/values/colors.xml'])):
    for f in l:
        for e in E.parse(f).getroot():
            n = e.get('name')
            if e.tag == 'style': S[('android:' if d == 'a' else '') + n] = (d, e.get('parent'), {i.get('name'): (''.join(i.itertext())).strip() for i in e})
            elif n: V[(e.tag if e.tag != 'item' else e.get('type'), ('android:' if d == 'a' else '') + n)] = (''.join(e.itertext())).strip()
def stile(n):
    if n not in S: return {}
    d, p, v = S[n]; a = d == 'a'
    if p is None: p = n.rsplit('.', 1)[0] if '.' in n else ''
    p = p.replace('@style/', '').replace('@android:style/', 'android:')
    if p.startswith('@*android:style/'): p = p[9:]
    if a and p and not p.startswith('android:'): p = 'android:' + p
    b = dict(stile(p)) if p else {}
    for k, x in v.items():
        if a: k = 'android:' + k; x = re.sub(r'^@(style|dimen|color|drawable|string|integer|interpolator|bool|anim)/', r'@android:\1/', x); x = re.sub(r'^\?(attr/)?(\w)', r'?android:attr/\2', x) if x.startswith('?') and 'android' not in x else x
        b[k] = x
    return b
T = stile('Theme.PrimeBroadcaster')
def val(x, n=0):
    if n > 12: return x
    m = re.match(r'^@(android:)?(\w+)/(.+)$', x)
    if m and m[2] in ('dimen', 'color', 'integer', 'bool', 'macro', 'string', 'fraction', 'item'):
        q = V.get((m[2], (m[1] or '') + m[3]))
        if q is not None:
            if m[1]: q = re.sub(r'^@(style|dimen|color|drawable)/', r'@android:\1/', q)
            return val(q, n + 1)
    m = re.match(r'^\?(attr/)?(android:)?(attr/)?(\w+)$', x)
    if m:
        k = ('android:' if m[2] else '') + m[4]
        if k in T: return val(T[k], n + 1)
    return x
if __name__ == '__main__':
    for n in sys.argv[2:]:
        if n.startswith('?'): print(n, '=', val(n)); continue
        print('==', n); s = stile(n)
        for k in sorted(s): print('  ', k, '=', s[k], '' if val(s[k]) == s[k] else '-> ' + val(s[k]))
