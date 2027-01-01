# differenza visiva: percentuale di punti diversi, e immagine con le differenze in rosso
import sys; from PIL import Image, ImageChops; import numpy as np
for n in sys.argv[1:]:
    a=np.asarray(Image.open(f'/tmp/rif/foto/{n}.png').convert('RGB')).astype(int); b=np.asarray(Image.open(f'/tmp/ios/foto/{n}.png').convert('RGB')).astype(int)
    d=np.abs(a-b).max(2); d[:136]=0; d[2490:2530]=0; print(n, 'diversi: %.2f%%'%((d>40).mean()*100)); o=(a*0.35).astype('uint8'); o[d>40]=[255,0,0]; Image.fromarray(o).resize((590,1278)).save(f'/tmp/ios/d_{n}.png')
