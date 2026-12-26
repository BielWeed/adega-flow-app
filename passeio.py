"""Abre o aplicativo publicado com dados inventados e fotografa cada tela que encontra."""
import os, re, subprocess, sys, time, hashlib
import xml.etree.ElementTree as ET
ADB=[os.environ['ANDROID_HOME']+'/platform-tools/adb','-s','emulator-5580']; P='com.adegaflow.app'
FONTE,BOTOES=sys.argv[1],sys.argv[2]; T0=time.time(); LIM=1300; ruim=0
def a(*x,t=120,b=False):
    try: r=subprocess.run(ADB+list(x),capture_output=True,timeout=t)
    except subprocess.TimeoutExpired: return b'' if b else ''
    return r.stdout if b else (r.stdout+r.stderr).decode('utf-8','replace').replace('\r','')
def sh(c,t=60): return a('shell',c,t=t).strip()
def diz(ok,m):
    global ruim
    print(('CERTO ' if ok else 'ERRADO ')+m,flush=True); ruim+=0 if ok else 1
def nos():
    for _ in range(3):
        sh('uiautomator dump /sdcard/u.xml'); x=sh('cat /sdcard/u.xml')
        i=x.find('<hierarchy')
        try: raiz=ET.fromstring(x[i:])
        except ET.ParseError: time.sleep(1); continue
        return [n.attrib|{'filhos':[f.attrib.get('text','') for f in n.iter() if f.attrib.get('text')]} for n in raiz.iter('node')]
    return []
def cx(n): return tuple(map(int,re.findall(r'\d+',n['bounds'])))
def textos(N): return [n['text'] for n in N if n.get('text') and n['package']==P]
def tap(n): l,t,r,b=cx(n); sh(f'input tap {(l+r)//2} {(t+b)//2}'); time.sleep(1.6)
def volta(): sh('input keyevent 4'); time.sleep(1.2)
def foto(nome):
    d=a('exec-out','screencap','-p',b=True); open(f'saida/{nome}.png','wb').write(d)
def rot(n): return (n.get('text') or n.get('content-desc') or ' / '.join(n['filhos'][:2])).strip()
def achar(N,txt,exato=True): return [n for n in N if (n['text']==txt or n.get('content-desc')==txt) or (not exato and txt in (n['text']+n.get('content-desc','')))]
def abre():
    sh(f'monkey -p {P} -c android.intent.category.LAUNCHER 1'); time.sleep(6)

subprocess.run(ADB+['wait-for-device'],timeout=300)
for _ in range(150):
    if sh('getprop sys.boot_completed')=='1': break
    time.sleep(3)
diz(sh('getprop sys.boot_completed')=='1','celular ligado, Android '+sh('getprop ro.build.version.release'))
sh(f'settings put system font_scale {FONTE}')
if BOTOES=='sim': print(sh('cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton')); time.sleep(4); print(sh('cmd overlay list | grep -i navbar'))
for k in ('window_animation_scale','transition_animation_scale','animator_duration_scale'): sh(f'settings put global {k} 0')
time.sleep(12); diz('Success' in a('install','apk/android-app-release.apk',t=300),'instalado')
sh('logcat -c'); sh('logcat -b crash -c'); abre(); time.sleep(12)
print(sh('dumpsys window | grep -iE "navigationBars|type=nav" | head -4')); N=nos(); print('abertura',textos(N)[:12]); foto('00-abertura')
sh(f'am force-stop {P}'); a('root'); time.sleep(5); subprocess.run(ADB+['wait-for-device'],timeout=60)
B=f'/data/data/{P}/databases/adega-flow.db'; dono=sh(f'stat -c %u:%g {B}')
agora=int(time.time()); quando=(agora-48*3600)*1000
valores=[('PIX',6000)]*9+[('PIX',7200)]+[('CARD',6000)]*6+[('CARD',7000)]+[('CASH',4000)]*5+[('CASH',4200)]
venda='INSERT INTO orders(id,orderNumber,clientId,status,subtotalCents,depositTotalCents,deliveryFeeCents,totalCents,paymentMethod,pixPrepayRequired,neighborhoodId,neighborhoodName,deliveryAddress,deliveryReference,hasLocationPin,customerNameSnapshot,customerPhoneSnapshot,isNewCustomer,containsAlcohol,needsBottleExchange,estimatedDeliveryLabel,createdAt,acceptedAt,dispatchedAt,deliveredAt) VALUES\n'+',\n'.join(f"('ens-u{n}',{8000+n},'ens-k1','DELIVERED',{v},0,0,{v},'{m}',0,'ens-n1','Bairro Ensaio','Rua Inventada, 10','',0,'Ana Paula','34999990000',0,1,0,'40 a 60 min',{quando},{quando},{quando},{quando})" for n,(m,v) in enumerate(valores))+';\nCOMMIT;'
t0=open('dados.sql',encoding='utf-8').read().replace('AGORA',str(agora)+'000'); assert t0.count('COMMIT;')==1
open('/tmp/d.sql','w',encoding='utf-8').write(t0.replace('COMMIT;',venda))
import datetime
d=(datetime.datetime.fromtimestamp(agora-48*3600,datetime.timezone.utc)-datetime.timedelta(hours=9)).date()
DIA=['Segunda','Terça','Quarta','Quinta','Sexta','Sábado','Domingo'][d.weekday()]+f', {d.day} de '+['janeiro','fevereiro','março','abril','maio','junho','julho','agosto','setembro','outubro','novembro','dezembro'][d.month-1]
a('push','/tmp/d.sql','/data/local/tmp/d.sql'); print(sh(f'sqlite3 {B} < /data/local/tmp/d.sql'))
sh(f'chown {dono} /data/data/{P}/databases/*; restorecon -R /data/data/{P}/databases')
diz(sh(f'sqlite3 {B} "select count(*) from products"')=='6','produtos de ensaio gravados'); sh(f'chown {dono} /data/data/{P}/databases/*; restorecon -R /data/data/{P}/databases')
sh(f'am start -W -n {P}/$(cmd package resolve-activity --brief {P} | tail -1 | cut -d/ -f2)'); time.sleep(6)
W,H=map(int,re.findall(r'\d+',sh('wm size'))[-2:]); N=nos()
if not textos(N): abre(); N=nos()
esperado=(DIA,'R$ 1.284 em 23 pedidos','Pix R$ 612 · Cartão R$ 430 · Dinheiro R$ 242'); foto('01-pedidos')
def fim(nome):
    antes=None
    for k in range(9):
        sh(f'input swipe {W//2} {int(H*.72)} {W//2} {int(H*.30)} 300'); time.sleep(1); T=textos(nos())
        if T==antes: break
        antes=T
    foto(nome); return antes
T=fim('02-fim'); print(T)
for t in esperado: diz(t in T,'no fim da lista: '+t)
for _ in range(9): sh(f'input swipe {W//2} {int(H*.35)} {W//2} {int(H*.75)} 200')
time.sleep(1); q=[]
for _ in range(5):
    q=[n for n in nos() if n['text']=='Ver todos']
    if q: break
    sh(f'input swipe {W//2} {int(H*.6)} {W//2} {int(H*.45)} 300'); time.sleep(1)
diz(bool(q),'achou Ver todos')
if q:
    tap(q[-1]); T=fim('03-fim-ver-todos'); print(T)
    for t in esperado: diz(t in T,'no fim, com Ver todos: '+t)
    diz(DIA in T and T.index(DIA)>max([k for k,x in enumerate(T) if '#9003' in x or 'Ana Paula' in x] or [-1]),'depois dos encerrados')
q=sh('logcat -d -b crash').count(P); diz(q==0,f'travamentos {q}'); sys.exit(1 if ruim else 0)
