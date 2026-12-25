"""Fecha o aplicativo a forca com o robo ligado e olha se os alarmes do vigia e da atualizacao voltam."""
import os,re,subprocess,sys,time
ADB=[os.environ['ANDROID_HOME']+'/platform-tools/adb','-s','emulator-5580']; P='com.adegaflow.app'
D=f'/data/data/{P}/shared_prefs'; OUV=f'{P}/com.barberflow.app.messaging.WhatsAppNotificationService'
def a(*x,t=120):
    try: r=subprocess.run(ADB+list(x),capture_output=True,timeout=t)
    except subprocess.TimeoutExpired: return 'TEMPO'
    return (r.stdout+r.stderr).decode('utf-8','replace').replace('\r','')
def sh(c,t=60): return a('shell',c,t=t).strip()
def agora(): return float(sh('cat /proc/uptime').split()[0])*1000
n=0
def alarmes(rotulo):
    """So os alarmes pendentes: cada um comeca com '<TIPO> #n: Alarm{... pacote}' e traz a linha tag logo abaixo."""
    global n
    x=sh('dumpsys alarm'); n+=1; open(f'saida/alarm-{n:03d}-{rotulo}.txt','w').write(x)
    r={'vigia':[], 'versao':[], 'outros':[]}; ls=x.split('\n')
    for i,l in enumerate(ls):
        if not re.match(r'\s*(ELAPSED|RTC)(_WAKEUP)? #\d+: Alarm\{',l) or P not in l: continue
        tag=next((q for q in ls[i+1:i+4] if 'tag=' in q),''); w=re.search(r'(?:whenElapsed|when) (\d+)',l)
        k='vigia' if 'ROBOT_WATCHDOG_TICK' in tag else 'versao' if 'UPDATE' in tag.upper() else 'outros'
        r[k].append(int(w.group(1)) if w else tag.strip())
    return r
def falta(r,t): return {k:[(round((v-t)/1000) if isinstance(v,int) else v) for v in q] for k,q in r.items() if q or k!='outros'}
def abre(): sh(f'monkey -p {P} -c android.intent.category.LAUNCHER 1')
def olha(rotulo): r=alarmes(rotulo); f=falta(r,agora()); print(f'  {rotulo:<22} segundos que faltam: {f}  processo {sh("pidof "+P) or "nenhum"}',flush=True); return r
subprocess.run(ADB+['wait-for-device'],timeout=300)
for _ in range(150):
    if sh('getprop sys.boot_completed')=='1': break
    time.sleep(3)
time.sleep(15); a('root'); time.sleep(5); subprocess.run(ADB+['wait-for-device'],timeout=60)
API=int(sh('getprop ro.build.version.sdk')); print('ANDROID',sh('getprop ro.build.version.release'),'API',API,flush=True); resumo=[]
for nome in [x for x in ('velha','nova') if os.path.exists(f'apk/{x}.apk')]:
    sh(f'pm uninstall {P}'); print('=====',nome,a('install',f'apk/{nome}.apk',t=300).strip().split('\n')[-1])
    print(sh(f'dumpsys package {P} | grep -m1 versionName'))
    abre(); time.sleep(15); sh(f'am force-stop {P}'); time.sleep(3)
    dono=sh(f'stat -c %u:%g {D}')
    # robo ligado e em pausa: o vigia funciona do mesmo jeito e nada e enviado
    open('/tmp/m.xml','w').write("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n<boolean name=\"operational\" value=\"true\" />\n<boolean name=\"paused\" value=\"true\" />\n</map>\n")
    a('push','/tmp/m.xml',f'{D}/messaging_safety.xml'); sh(f'chown {dono} {D}/messaging_safety.xml; chmod 660 {D}/messaging_safety.xml; restorecon -R {D}')
    sh(f'cmd notification allow_listener {OUV}'); abre(); time.sleep(12)
    print('ouvinte',sh(f'dumpsys notification | grep -c {OUV}'))
    for v in range(1,7):
        print(f'-- {nome} vez {v}'); antes=olha(f'{nome}{v}-antes'); sh('input keyevent 3'); time.sleep(1)
        sh('logcat -c'); sh(f'am force-stop {P}'); time.sleep(12); fechado=olha(f'{nome}{v}-fechado')
        print('   ',' | '.join(re.findall(r'(?:Force stopping|Start proc)[^\n]*',sh('logcat -d'))[:3])[:260])
        abre(); time.sleep(10); aberto=olha(f'{nome}{v}-aberto')
        resumo.append((nome,v,[len(q['vigia']) for q in (antes,fechado,aberto)],[len(q['versao']) for q in (antes,fechado,aberto)],
          [round((q['vigia'][0]-antes['vigia'][0])/1000) if q['vigia'] and antes['vigia'] and isinstance(q['vigia'][0],int) and isinstance(antes['vigia'][0],int) else None for q in (fechado,aberto)]))
        if not aberto['vigia'] or not aberto['versao']:
            # devolve os alarmes para a proxima vez comecar igual: reinstalar por cima dispara MY_PACKAGE_REPLACED
            a('install','-r',f'apk/{nome}.apk',t=300); time.sleep(8); abre(); time.sleep(8)
print('\nRESUMO API',API,'(quantos alarmes: antes, fechado a forca, app aberto de novo; e quanto a hora do vigia andou, em segundos)')
for r in resumo: print(r[0],'vez',r[1],'vigia',r[2],'versao',r[3],'andou',r[4])
nova=[r for r in resumo if r[0]=='nova']; ok=all(r[2][0]==1 and r[2][2]==1 and r[3][0]==1 and r[3][2]==1 for r in nova) if nova else True
crash=sh('logcat -d -b crash').count(P); print('travamentos',crash); print('RESULTADO','CERTO' if ok and not crash else 'ERRADO'); sys.exit(0 if ok and not crash else 1)
