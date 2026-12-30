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
agora=int(time.time())
open('/tmp/d.sql','w',encoding='utf-8').write(open('dados.sql',encoding='utf-8').read().replace('AGORA',str(agora)+'000'))
a('push','/tmp/d.sql','/data/local/tmp/d.sql'); print(sh(f'sqlite3 {B} < /data/local/tmp/d.sql'))
def arruma(): sh(f'chown {dono} /data/data/{P}/databases/*; restorecon -R /data/data/{P}/databases')
arruma(); diz(sh(f'sqlite3 {B} "select totalCents from orders where orderNumber=9001"')=='123450','pedido de ensaio gravado'); arruma()
W,H=map(int,re.findall(r'\d+',sh('wm size'))[-2:])
def desce(): sh(f'input swipe {W//2} {int(H*.70)} {W//2} {int(H*.35)} 300'); time.sleep(1.2)
def rola(txt,exato=True,vezes=12):
    for _ in range(vezes):
        q=[n for n in achar(nos(),txt,exato) if cx(n)[3]<=H]
        if q: return q[-1]
        desce()
def serie(nome,n=6):
    antes=None
    for k in range(n):
        T=[(x['text'],x['bounds']) for x in nos() if x.get('text')]
        if T==antes: break
        foto(f'{nome}-{k}'); antes=T; desce()
abre(); N=nos()
for x in N:
    if x['text'] in ('Recusar','Aceitar','CLIENTE NOVO') or '9001' in x['text'] or '1.234' in x['text']: print('pedido novo',x['text'],x['bounds'])
serie('10-pedidos',5)
N=nos()
for t in ('Pedidos','Cardápio','Clientes','Adega'):
    q=[x for x in achar(N,t) if cx(x)[1]>H*.8]; diz(bool(q),'aba '+t+' embaixo '+(q[-1]['bounds'] if q else ''))
print('avisos',[(x['text'][:60],x['bounds']) for x in N if x['text'] and x['package']==P][:12])
for t,nome in (('Cardápio','60-cardapio'),('Clientes','61-clientes'),('Adega','62-adega')):
    q=[x for x in achar(nos(),t) if cx(x)[1]>H*.8]
    if q: tap(q[-1]); serie(nome,5)
def aba(t):
    sh(f'am force-stop {P}'); abre(); q=[x for x in achar(nos(),t) if cx(x)[1]>H*.8]
    if q: tap(q[-1])
def visita(t,caminho,nome,n=5):
    aba(t)
    for c in caminho:
        q=rola(c,vezes=14); diz(q is not None,'achou '+c+' em '+t)
        if q is None: return
        tap(q); time.sleep(1.5)
    serie(nome,n)
visita('Pedidos',['Marcos Silva'],'20-pedido-aberto')
visita('Pedidos',['Julia Retira'],'21-retirada-pronta')
visita('Pedidos',['Pedro Retira'],'22-retirada-aceita')
visita('Cardápio',['Cerveja Ensaio'],'30-produto')
visita('Adega',['Bairros e taxas'],'40-bairros')
visita('Adega',['Bairros e taxas','Retirar na loja'],'43-bairro-retirada')
visita('Adega',['Bairros e taxas','+ Bairro'],'44-bairro-novo')
visita('Adega',['Horário de funcionamento'],'41-horario')
visita('Adega',['Parar álcool a partir de'],'42-alcool')
sh(f'am force-stop {P}'); abre(); q=achar(nos(),'Instalação',False); diz(bool(q),'achou Instalação')
if q:
    tap(q[-1]); serie('50-instalacao',4); [sh(f'input swipe {W//2} {int(H*.35)} {W//2} {int(H*.75)} 200') for _ in range(5)]; time.sleep(1); q=rola('Ativar o aparelho'); diz(q is not None,'achou Ativar o aparelho')
    if q is not None:
        tap(q); time.sleep(2); foto('70-ativacao')
        for t in ('Copiar','Enviar pelo WhatsApp','Colar','Ativar'):
            q=rola(t,vezes=6); diz(q is not None,'botão '+t+' '+(q['bounds'] if q else ''))
            foto('71-'+t.split()[0].lower())
q=sh('logcat -d -b crash').count(P); diz(q==0,f'travamentos {q}'); sys.exit(1 if ruim else 0)
