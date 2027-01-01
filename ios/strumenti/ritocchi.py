# Ritocchi al codice Android che Kotlin per iPhone non capisce: @Synchronized (funzione intera dentro synchronized)
import sys, re, glob
for f in glob.glob(sys.argv[1] + '/*.kt'):
    s = open(f, encoding='utf8').read(); o = s
    while True:
        m = re.search(r'@Synchronized\s+((?:private |internal |override )*fun [^\n]*?\{)', s)
        if not m: break
        i = m.end(); n = 1
        while n: n += {'{': 1, '}': -1}.get(s[i], 0); i += 1
        corpo = s[m.end():i - 1]; testa = m.group(1); ret = re.search(r'\)\s*:\s*[\w<>?]+\s*\{$', testa)
        s = s[:m.start()] + testa + (' return' if ret else '') + ' synchronized(this) {' + (re.sub(r'\breturn\s+(?=[^\n])', 'return@synchronized ', corpo) if ret else re.sub(r'\breturn\b', 'return@synchronized', corpo)) + '} }' + s[i:]
    s = s.replace('object : LinkedHashMap<String, String>(256', 'object : java.util.MappaRecente<String, String>(256')
    if s != o: open(f, 'w', encoding='utf8').write(s)
