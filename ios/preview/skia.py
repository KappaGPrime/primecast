# Disegna con Skia quello che chiede l'anteprima (stessa libreria grafica che userà l'iPhone)
import sys, struct, skia, uharfbuzz as hb
FONT = sys.argv[1]
I = sys.stdin.buffer; O = sys.stdout.buffer
def rd(f): 
    n = struct.calcsize(f); return struct.unpack(f, I.read(n))
def i32(): return rd('>i')[0]
def f32(): return rd('>f')[0]
def txt(): return I.read(i32()).decode('utf8', 'replace')
faces = {}; hbf = {}; bmps = {}; srf = {}; cnv = {}; imgs = {}
def var(path, pos):
    tf = skia.Typeface.MakeFromFile(path); a = skia.FontArguments()
    V = skia.FontArguments.VariationPosition; co = V.Coordinates([V.Coordinate(int.from_bytes(k.encode(), 'big'), v) for k, v in pos.items()]) if hasattr(V, 'Coordinates') else [V.Coordinate(int.from_bytes(k.encode(), 'big'), v) for k, v in pos.items()]
    a.setVariationDesignPosition(V(co)); return tf.makeClone(a)
def faccia(i, nome, dati):
    if '@' in nome:
        fam, p = nome.split('@'); it = p.endswith('i'); w = float(p.rstrip('i')); pos = {'wght': w, 'wdth': 75.0 if fam == 'stretto' else 100.0, 'ital': 1.0 if it else 0.0}
        faces[i] = var(FONT + '/Roboto-Regular.ttf', pos); f = hb.Font(hb.Face(hb.Blob.from_file_path(FONT + '/Roboto-Regular.ttf'))); f.set_variations(pos)
    else: faces[i] = skia.Typeface.MakeFromData(skia.Data.MakeWithCopy(dati)); f = hb.Font(hb.Face(hb.Blob(dati)))
    f.scale = (65536, 65536); hbf[i] = f
emoji = skia.Typeface.MakeFromFile(FONT + '/NotoColorEmoji.ttf'); hbe = hb.Font(hb.Face(hb.Blob.from_file_path(FONT + '/NotoColorEmoji.ttf'))); hbe.scale = (65536, 65536)
faces[-1] = emoji; hbf[-1] = hbe
rob = None
SIMB = []
import glob
for kk, ff in enumerate(sorted(glob.glob(FONT + '/NotoSansSymbols*'))): faces[-10 - kk] = skia.Typeface.MakeFromFile(ff); fx = hb.Font(hb.Face(hb.Blob.from_file_path(ff))); fx.scale = (65536, 65536); hbf[-10 - kk] = fx; SIMB.append(-10 - kk)
def forma(face, s):
    # spezza il testo fra il carattere scelto e quello di riserva (Roboto, emoji)
    global rob
    if rob is None: rob = -2; faccia(-2, 'roboto@400', None)
    tf = faces[face]; run = []; cur = None
    for k, ch in enumerate(s):
        c = ord(ch)
        if c in (0xFE0F, 0x200D) and cur is not None: run[-1][1].append(ch); continue
        g = face if tf.unicharToGlyph(c) else (rob if faces[rob].unicharToGlyph(c) else next((q for q in SIMB if faces[q].unicharToGlyph(c)), -1 if emoji.unicharToGlyph(c) else face))
        if 0x1F000 <= c: g = -1
        if g != cur: run.append([g, []]); cur = g
        run[-1][1].append(ch)
    return [(g, ''.join(l)) for g, l in run]
cacheS = {}
def shape(face, s, size, sp):
    k = (face, s, size, sp)
    if k in cacheS: return cacheS[k]
    out = []; x = 0.0
    for g, t in forma(face, s):
        b = hb.Buffer(); b.add_str(t); b.guess_segment_properties(); hb.shape(hbf[g], b, {'liga': sp == 0, 'clig': sp == 0} if sp else {})
        gl = []; ps = []; last = -1
        for inf, po in zip(b.glyph_infos, b.glyph_positions):
            if last != inf.cluster and last >= 0: pass
            gl.append(inf.codepoint); ps.append(skia.Point(x + po.x_offset * size / 65536, -po.y_offset * size / 65536)); x += po.x_advance * size / 65536 + (sp * size if po.x_advance else 0); last = inf.cluster
        out.append((g, gl, ps))
    if x > 0: x -= sp * size  # Android 15: niente spazio ai bordi
    if len(cacheS) > 20000: cacheS.clear()
    cacheS[k] = (x, out); return cacheS[k]
TM = [skia.TileMode.kClamp, skia.TileMode.kRepeat, skia.TileMode.kMirror]
BM = [skia.BlendMode.kClear, skia.BlendMode.kSrc, skia.BlendMode.kDst, skia.BlendMode.kSrcOver, skia.BlendMode.kDstOver, skia.BlendMode.kSrcIn, skia.BlendMode.kDstIn, skia.BlendMode.kSrcOut, skia.BlendMode.kDstOut, skia.BlendMode.kSrcATop, skia.BlendMode.kDstATop, skia.BlendMode.kXor, skia.BlendMode.kPlus, skia.BlendMode.kModulate, skia.BlendMode.kScreen]
def paint():
    p = skia.Paint(); fl, col, sw, cap, join = rd('>iifii'); p.setAntiAlias(True); p.setColor(col & 0xFFFFFFFF); st = fl & 3
    p.setStyle([skia.Paint.kFill_Style, skia.Paint.kStroke_Style, skia.Paint.kStrokeAndFill_Style][st]); p.setStrokeWidth(sw); p.setStrokeCap([skia.Paint.kButt_Cap, skia.Paint.kRound_Cap, skia.Paint.kSquare_Cap][cap]); p.setStrokeJoin([skia.Paint.kMiter_Join, skia.Paint.kRound_Join, skia.Paint.kBevel_Join][join])
    if fl & 4:
        t = i32(); m = skia.Matrix()
        if fl & 64: m.set9(list(rd('>9f')))
        if t == 3: b, tx, ty = rd('>iii'); p.setShader(img(b).makeShader(TM[tx], TM[ty], skia.SamplingOptions(skia.FilterMode.kLinear), m))
        else:
            g = rd('>4f' if t == 1 else '>3f'); n = i32(); cs = [c & 0xFFFFFFFF for c in rd('>%di' % n)]; ps = list(rd('>%df' % n)) if i32() else None; tl = TM[i32()]
            p.setShader(skia.GradientShader.MakeLinear([skia.Point(g[0], g[1]), skia.Point(g[2], g[3])], cs, ps, tl, 0, m) if t == 1 else skia.GradientShader.MakeRadial(skia.Point(g[0], g[1]), max(g[2], 0.01), cs, ps, tl, 0, m))
    if fl & 8: p.setBlendMode(BM[i32()])
    if fl & 16: c, m = rd('>ii'); p.setColorFilter(skia.ColorFilters.Blend(c & 0xFFFFFFFF, BM[m]))
    if fl & 32: n = i32(); iv = list(rd('>%df' % n)); ph = f32(); p.setPathEffect(skia.DashPathEffect.Make(iv, ph))
    sh = rd('>fffi') if fl & 128 else None
    return p, sh
def img(b):
    if b in bmps: return bmps[b]
    im = srf[b].makeImageSnapshot(); return im
def ombra(c, p, sh, f):
    if sh and sh[0] > 0:
        q = skia.Paint(AntiAlias=True, Style=p.getStyle(), StrokeWidth=p.getStrokeWidth()); a = (sh[3] >> 24 & 255); q.setColor(sh[3] & 0xFFFFFFFF); q.setMaskFilter(skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, sh[0] * 0.57735 + 0.5)); c.save(); c.translate(sh[1], sh[2]); f(q); c.restore()
def path():
    pt = skia.Path(); eo, n = rd('>ii'); ops = I.read(n); m = i32(); f = rd('>%df' % m); k = 0
    pb = pt
    for o in ops:
        if o == 0: pb.moveTo(f[k], f[k+1]); k += 2
        elif o == 1: pb.lineTo(f[k], f[k+1]); k += 2
        elif o == 2: pb.quadTo(f[k], f[k+1], f[k+2], f[k+3]); k += 4
        elif o == 3: pb.cubicTo(*f[k:k+6]); k += 6
        else: pb.close()
    pt.setFillType(skia.PathFillType.kEvenOdd if eo else skia.PathFillType.kWinding); return pt
while True:
    h = I.read(1)
    if not h: break
    op = h[0]
    if op == 1: i = i32(); n = txt(); k = i32(); faccia(i, n, I.read(k) if k else None)
    elif op == 2: # misura
        fc, sz, sp = rd('>iff'); O.write(struct.pack('>f', shape(fc, txt(), sz, sp)[0])); O.flush()
    elif op == 3: # metrica
        fc, sz = rd('>if'); m = skia.Font(faces[fc], sz).getMetrics(); O.write(struct.pack('>4f', m.fTop, m.fAscent, m.fDescent, m.fBottom)); O.flush()
    elif op == 10:
        fc, sz = rd('>if'); r = [0.0] * 4
        for g, _ in forma(fc, txt()):
            if g != fc: m = skia.Font(faces[g], sz).getMetrics(); r = [min(r[0], m.fTop), min(r[1], m.fAscent), max(r[2], m.fDescent), max(r[3], m.fBottom)]
        O.write(struct.pack('>4f', *r)); O.flush()
    elif op == 4: i, w, hh = rd('>iii'); srf[i] = skia.Surface(w, hh); srf[i].getCanvas().clear(0); cnv[i] = srf[i].getCanvas()
    elif op == 5: # decodifica
        i, n = rd('>ii'); im = skia.Image.MakeFromEncoded(skia.Data.MakeWithCopy(I.read(n)))
        if im: bmps[i] = im.makeRasterImage() if hasattr(im, 'makeRasterImage') else im
        O.write(struct.pack('>ii', im.width() if im else 0, im.height() if im else 0)); O.flush()
    elif op == 6: # salva png
        i = i32(); f = txt(); img(i).save(f, skia.kPNG); O.write(b'k'); O.flush()
    elif op == 7: i = i32(); im = img(i); a = im.toarray(colorType=skia.kBGRA_8888_ColorType, alphaType=skia.kUnpremul_AlphaType) if hasattr(im, 'toarray') else im.numpy(); O.write(a.tobytes()); O.flush()
    elif op == 8: i, w, hh = rd('>iii'); import numpy as np; a = np.frombuffer(I.read(w * hh * 4), dtype=np.uint8).reshape(hh, w, 4).copy(); bmps[i] = skia.Image.fromarray(a, colorType=skia.kBGRA_8888_ColorType)
    elif op == 9: i = i32(); bmps.pop(i, None); srf.pop(i, None); cnv.pop(i, None)
    else:
        c = cnv[i32()]
        if op == 20: c.save()
        elif op == 21: l, t, r, b, a = rd('>5f'); c.saveLayerAlpha(skia.Rect(l, t, r, b), int(a * 255))
        elif op == 22: c.restore()
        elif op == 24: c.translate(*rd('>2f'))
        elif op == 25: c.scale(*rd('>2f'))
        elif op == 26: c.rotate(f32())
        elif op == 27: l, t, r, b = rd('>4f'); c.clipRect(skia.Rect(l, t, r, b), skia.ClipOp.kIntersect, True)
        elif op == 28: c.clipPath(path(), skia.ClipOp.kIntersect, True)
        elif op == 29: m = skia.Matrix(); m.set9(list(rd('>9f'))); c.concat(m)
        elif op == 30: R = skia.Rect(*rd('>4f')); p, s = paint(); ombra(c, p, s, lambda q: c.drawRect(R, q)); c.drawRect(R, p)
        elif op == 31:
            R = skia.Rect(*rd('>4f')); k = rd('>8f'); p, s = paint(); rr = skia.RRect(); rr.setRectRadii(R, [skia.Point(k[0], k[1]), skia.Point(k[2], k[3]), skia.Point(k[4], k[5]), skia.Point(k[6], k[7])]); ombra(c, p, s, lambda q: c.drawRRect(rr, q)); c.drawRRect(rr, p)
        elif op == 32: R = skia.Rect(*rd('>4f')); p, s = paint(); ombra(c, p, s, lambda q: c.drawOval(R, q)); c.drawOval(R, p)
        elif op == 33: R = skia.Rect(*rd('>4f')); a, w, k = rd('>ffi'); p, s = paint(); c.drawArc(R, a, w, bool(k), p)
        elif op == 34: l = rd('>4f'); p, s = paint(); c.drawLine(*l, p)
        elif op == 35: pt = path(); p, s = paint(); ombra(c, p, s, lambda q: c.drawPath(pt, q)); c.drawPath(pt, p)
        elif op == 36:
            fc, sz, sp, fk, x, y = rd('>iffiff'); t = txt(); p, s = paint()
            def scrivi(q):
                for g, gl, ps in shape(fc, t, sz, sp)[1]:
                    f = skia.Font(faces[g], sz); f.setEdging(skia.Font.Edging.kAntiAlias); f.setSubpixel(True); f.setHinting(skia.FontHinting.kNone); f.setLinearMetrics(True)
                    if fk and g == fc: f.setEmbolden(True)
                    b = skia.TextBlobBuilder(); b.allocRunPos(f, gl, ps); bl = b.make()
                    if bl: c.drawTextBlob(bl, x, y, q)
            ombra(c, p, s, scrivi); scrivi(p)
        elif op == 37:
            i, hp = rd('>ii'); a = rd('>8f'); p = paint()[0] if hp else skia.Paint(AntiAlias=True); im = img(i)
            c.drawImageRect(im, skia.Rect(*a[:4]), skia.Rect(*a[4:]), skia.SamplingOptions(skia.FilterMode.kLinear, skia.MipmapMode.kNone), p, skia.Canvas.kFast_SrcRectConstraint)
        elif op == 38: c.drawColor(0xFF6B5B4B, skia.BlendMode.kSrc)  # al posto del video
