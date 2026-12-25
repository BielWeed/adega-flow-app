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
FRASE='No outro celular, o robô precisa de um código novo, então é bom pedir antes a quem vendeu o app.'
W,H=map(int,re.findall(r'\d+',sh('wm size'))[-2:])
def vai(txt):
    for _ in range(6):
        q=[n for n in nos() if n['package']==P and txt in ' '.join([n.get('text',''),n.get('content-desc','')])]
        if q: tap(q[0]); return True
        sh(f'input swipe {W//2} {int(H*.72)} {W//2} {int(H*.40)} 300'); time.sleep(1)
    print('tela',textos(nos())); return False
q=[n for n in N if n['text']=='Agora não'];
if q: tap(q[0])
diz(vai('Instalação'),'abriu Instalacao'); foto('01-instalacao'); diz(vai('Cópia de segurança'),'abriu a copia'); time.sleep(2)
foto('02-copia'); N=nos(); q=[n for n in N if FRASE in n['text']]; diz(bool(q),'frase nova inteira no texto')
if q:
    b=cx(q[0]); print('area da frase',b,'tela',W,H); diz(b[3]<H*.95,'texto termina dentro da tela, sem rolar')
print(textos(N)[:12])
sh(f'input swipe {W//2} {int(H*.72)} {W//2} {int(H*.25)} 300'); time.sleep(1); foto('03-copia-rolada')
q=sh('logcat -d -b crash').count(P); diz(q==0,f'travamentos {q}'); sys.exit(1 if ruim else 0)
