# confronta posizione e misura di ogni vista: dif.py <schermata> [quante]
import sys
def leggi(f):
    out=[]; 
    for l in open(f):
        s=l.rstrip('\n'); liv=len(s)-len(s.lstrip()); p=s.split(); 
        if len(p)<5: continue
        out.append((liv,p[0],p[1].split('.')[-1].replace('AppCompat','').replace('Material','') ,tuple(map(int,p[2].split(','))),tuple(map(int,p[3].split(','))),p[4]))
    i=next(k for k,v in enumerate(out) if v[1]=='pages'); b=out[i][0]; r=[]
    for v in out[i:]:
        r.append(v)
    return r
def albero(l):
    st=[]; root=None
    for v in l:
        n=[v,[]]
        while st and st[-1][0][0]>=v[0]: st.pop()
        if st: st[-1][1].append(n)
        elif root is None: root=n
        else: extra.append(n); 
        st.append(n)
    return root
extra=[]
n=sys.argv[1]; mx=int(sys.argv[2]) if len(sys.argv)>2 else 60
A=albero(leggi(f'/tmp/rif/foto/{n}.txt')); eA=extra; extra=[]; B=albero(leggi(f'/tmp/ios/foto/{n}.txt')); eB=extra
k=0; tot=0; ok=0
def cmp(a,b,path):
    global k,tot,ok
    va,vb=a[0],b[0]
    if va[5]=='G' and vb[5]=='G': return
    tot+=1
    wa=(va[4][0]-va[3][0],va[4][1]-va[3][1]); wb=(vb[4][0]-vb[3][0],vb[4][1]-vb[3][1])
    d=max(abs(wa[0]-wb[0]),abs(wa[1]-wb[1])); dp=max(abs(va[3][0]-vb[3][0]),abs(va[3][1]-vb[3][1]))
    if d<=1 and dp<=1 and va[5]==vb[5]: ok+=1
    elif k<mx and (d>1 or va[5]!=vb[5] or (dp>1 and (path==''or True))): print(f"{path}/{va[1]}:{va[2]} misura {wa}->{wb} posto {va[3]}->{vb[3]} {va[5]}{vb[5]}"); k+=1
    if len(a[1])!=len(b[1]): print('  figli',path,va[1],va[2],len(a[1]),len(b[1]))
    for x,y in zip(a[1],b[1]): cmp(x,y,(path+'/'+va[1])[-40:])
cmp(A,B,'')
for x,y in zip(eA,eB): cmp(x,y,'')
print(f'{n}: uguali {ok} su {tot}')
