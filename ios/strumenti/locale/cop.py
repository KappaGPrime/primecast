import sys; from PIL import Image, ImageChops
l=sys.argv[1:]; W=440; H=954; im=Image.new('RGB',(len(l)*(2*W+20),H),'#a0a')
for i,n in enumerate(l):
    for k,d in enumerate(('/tmp/rif/foto/','/tmp/ios/foto/')):
        try: im.paste(Image.open(d+n+'.png').convert('RGB').resize((W,H),Image.LANCZOS),(i*(2*W+20)+k*(W+4),0))
        except Exception as e: print(e)
im.save('/tmp/ios/cop.png')
