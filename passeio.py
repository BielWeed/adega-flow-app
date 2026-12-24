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
ABAS=['Pedidos','Cardápio','Clientes','Adega']; vistas={}; cont=1
EVITA=re.compile(r'^(Pedidos|Cardápio|Clientes|Adega|Voltar|Fechar|Cancelar)$')
def chave(N): return hashlib.md5('|'.join(sorted(set(re.sub(r'\d','#',t) for t in textos(N)))).encode()).hexdigest()
def registra(caminho,N):
    """Fotografa tela nova, rola ate o fim e devolve se e nova."""
    global cont
    k=chave(N)
    if k in vistas or not textos(N): return False
    nome=f'{cont:02d}-'+re.sub(r'[^A-Za-z0-9]+','_',caminho)[-60:]; vistas[k]=nome; cont+=1; foto(nome)
    print('TELA',nome,'|',' · '.join(textos(N))[:170],flush=True)
    if any(n.get('scrollable')=='true' for n in N):
        W,H=map(int,re.findall(r'\d+',sh('wm size'))[-2:])
        for _ in range(4): sh(f'input swipe {W//2} {int(H*.72)} {W//2} {int(H*.25)} 250')
        time.sleep(1); foto(nome+'-fim'); vistas[chave(nos())]=nome
        for _ in range(6): sh(f'input swipe {W//2} {int(H*.3)} {W//2} {int(H*.8)} 200')
        time.sleep(1)
    return True
def base(aba):
    for _ in range(5):
        N=nos()
        if N and all(n['package']!=P for n in N if n['package']!='com.android.systemui'): volta(); abre(); continue
        for s in ('Sair sem salvar','Descartar','Agora não'):
            q=achar(N,s)
            if q: tap(q[0]); N=nos()
        q=[n for n in achar(N,aba) if cx(n)[1]>max(cx(m)[3] for m in N)*0.8]
        if q: tap(q[-1]); return nos()
        volta()
    sh(f'am force-stop {P}'); abre(); N=nos(); q=achar(N,aba)
    if q: tap(q[-1])
    return nos()
def alvos(N): return [n for n in N if n['clickable']=='true' and n['package']==P and n.get('enabled')=='true' and rot(n) and not EVITA.match(rot(n))]
def anda(aba,trilha,prof):
    """Repete a trilha a partir da aba e abre cada botao que ainda nao abriu."""
    N=base(aba)
    for r in trilha:
        q=[n for n in alvos(N) if rot(n)==r]
        if not q: return
        tap(q[0]); N=nos()
    if not registra('_'.join([aba]+trilha),N) and trilha: return
    if prof==0: return
    for r in list(dict.fromkeys(rot(n) for n in alvos(N))):
        if time.time()-T0>LIM: print('TEMPO'); return
        anda(aba,trilha+[r],prof-1)
# dados inventados gravados direto no banco, com o app fechado
sh(f'am force-stop {P}'); print(a('root')); time.sleep(5); subprocess.run(ADB+['wait-for-device'],timeout=60)
B=f'/data/data/{P}/databases/adega-flow.db'; dono=sh(f'stat -c %u:%g {B}')
open('/tmp/d.sql','w',encoding='utf-8').write(open('dados.sql',encoding='utf-8').read().replace('AGORA',str(int(time.time()))+'000'))
a('push','/tmp/d.sql','/data/local/tmp/d.sql'); print(sh(f'sqlite3 {B} < /data/local/tmp/d.sql'))
sh(f'chown {dono} /data/data/{P}/databases/*; restorecon -R /data/data/{P}/databases')
diz(sh(f'sqlite3 {B} "select count(*) from orders"')=='3','pedidos de ensaio gravados'); sh(f'chown {dono} /data/data/{P}/databases/*; restorecon -R /data/data/{P}/databases'); abre()
# teclado de verdade por cima das telas cheias
sh('settings put secure show_ime_with_hard_keyboard 1')
def ime():
    d=sh('dumpsys window'); m=[l.strip() for l in d.split('\n') if 'type=ime' in l.lower() or 'ITYPE_IME' in l]; return m[:2]
def janela():
    d=sh('dumpsys window windows'); q=d.split('Window #'); return [x[:1800] for x in q if P in x[:200]][:2]
def topo_teclado():
    N=nos(); q=[cx(n)[1] for n in N if 'inputmethod' in n['package']]; return min(q) if q else None
def mede(nome,campo_n):
    N=nos(); e=[n for n in N if n['class'].endswith('EditText')]
    if not e: diz(False,nome+': sem campo'); print(textos(N)[:20]); return
    print(nome,'campo antes',e[-1]['bounds']); foto(nome+'-1-sem-teclado'); tap(e[-1]); time.sleep(4); foto(nome+'-2-com-teclado')
    N=nos(); e=[n for n in N if n['class'].endswith('EditText') and n['package']==P]; print(nome,'campo com teclado',e[-1]['bounds'] if e else 'SUMIU'); print(nome,'visiveis',textos(N)[:14])
    print(nome,'ime',ime()); print(nome,'mInputShown',sh('dumpsys input_method | grep -m1 -i mInputShown'))
    for w in janela(): print('\n'.join(l.strip()[:220] for l in w.split('\n') if any(k in l for k in ('mAttrs','fitTypes','fitSides','sim=','frame=','Frames','pfl'))))
    sh('input text oi'); time.sleep(2); foto(nome+'-3-digitado'); volta()
N=base('Adega')
for _ in range(6):
    q=achar(nos(),'Testar o robô')
    if q: break
    W,H=map(int,re.findall(r'\d+',sh('wm size'))[-2:]); sh(f'input swipe {W//2} {int(H*.7)} {W//2} {int(H*.35)} 300'); time.sleep(1.5)
if q: tap(q[0]); time.sleep(6); mede('testar',0)
else: diz(False,'Testar o robo nao achado')
sh(f'am force-stop {P}')
for x in ('READ_CONTACTS',): print(sh(f'pm grant {P} android.permission.{x}'))
for i,(n,f) in enumerate((('Ana Paula','34999990000'),('Marcos Silva','34999990001'),('Carla Souza','34999990002'))):
    sh("content insert --uri content://com.android.contacts/raw_contacts --bind account_type:n: --bind account_name:n:"); 
    sh(f"content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:{i+1} --bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:'{n}'")
    sh(f"content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:{i+1} --bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:{f}")
abre(); N=base('Clientes'); q=achar(N,'Trazer dos contatos')
if q: tap(q[0]); time.sleep(5); foto('contatos-0'); print(textos(nos())[:25]); mede('contatos',0)
else: diz(False,'Trazer dos contatos nao achado'); print(textos(N)[:30])
crash=sh('logcat -d -b crash'); q=crash.count(P); diz(q==0,f'travamentos {q}')
if q: print(crash[-3500:])
q=sh('logcat -d').count('ANR in '+P); diz(q==0,f'congelamentos {q}')
print('telas',0,'segundos',int(time.time()-T0)); sys.exit(1 if ruim else 0)
