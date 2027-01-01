#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Actual installed IME + synthetic editor; no test-only path in product."""
import subprocess,time,re,sys,os,json,base64,pathlib,traceback
def run(*a,timeout=25,check=True):
 p=subprocess.run(['adb',*a],capture_output=True,text=True,timeout=timeout)
 if check and p.returncode:raise RuntimeError('adb '+str(a)+': '+p.stderr[-300:])
 return p.stdout
def failure(typ,value,tb):
 traceback.print_exception(typ,value,tb)
 try:
  print('ANDROID_AUDIO_RECORD',run('shell','dumpsys','audio',timeout=5,check=False)[-2500:])
  print('ANDROID_RUNTIME_ERRORS',run('logcat','-d','-t','150','-s','AndroidRuntime:E','*:S',check=False)[-3000:])
  print('VISIBLE_VOICE_UI',[(label(n),n.get('bounds')) for n in ui() if label(n).strip() and 'native_probe_editor' not in label(n)][:35])
 except Exception:pass
sys.excepthook=failure
def poll(call,sec=30):
 until=time.monotonic()+sec
 while time.monotonic()<until:
  r=call()
  if r:return r
  time.sleep(1)
 raise AssertionError('timed out '+getattr(call,'__name__','condition'))
def ui():
 raw=run('shell','am','instrument','-w','-r','publicvoice.observer/.UiProbe',timeout=15,check=False)
 m=re.search(r'nodes64=([A-Za-z0-9+/=]+)',raw)
 if not m:
  raise AssertionError('observer did not return real interactive windows: '+raw[-400:])
 return json.loads(base64.b64decode(m.group(1)))
def label(n):return (n.get('text','')+' '+n.get('content-desc','')).lower()
def node(predicate):return next((n for n in ui() if predicate(n)),None)
def coords(n):
 p=[int(x) for x in re.findall(r'\d+',n.get('bounds',''))];assert len(p)==4
 return p
def tap(n):
 name=(n.get('content-desc','') or n.get('text','')).strip()
 if name:
  b=base64.b64encode(name.encode()).decode()
  r=run('shell','am','instrument','-w','-r','-e','click64',b,'publicvoice.observer/.UiProbe',timeout=15,check=False)
  if 'clicked=true' in r:return
 p=coords(n)
 print('ACTUAL_COORDINATE_TAP',name,p,flush=True)
 run('shell','input','tap',str((p[0]+p[2])//2),str((p[1]+p[3])//2))
def log():return run('logcat','-d','-s','NATIVE_PROBE:I','*:S')
def latest():
 t=re.findall(r'TEXT:(.*)',log());return t[-1].strip() if t else 'LEFT RIGHT'
def mic():
 return node(lambda n:any(k in label(n) for k in ('voice input','voice typing','microphone','голосовой ввод','микрофон','голосовой набор','voice','голос')) and 'остановить' not in label(n) and 'отменить' not in label(n))
def stop():return node(lambda n:'остановить и вставить текст' in label(n))
def cancel():return node(lambda n:'отменить диктовку' in label(n))
# Prove current emulator transport independently. If it is silent,
# continue the actual keyboard's normal key/Stop/Cancel function checks and
# honestly distinguish these from the prior nonempty voice insertion.
speech=os.environ.get('VOICE_FIXTURE')
transport_ok=bool(speech)
diagnostic=bool(os.environ.get('CAPTURE_COMPARE_PY'))
if speech:
 try:
  run('shell','pm','grant','publicvoice.smoke','android.permission.RECORD_AUDIO')
  run('logcat','-c')
  run('shell','am','start','-W','-n','publicvoice.smoke/.ProbeActivity','--ez','calibrate','true','--ez','retainPublic','true' if diagnostic else 'false')
  poll(lambda:'CAL_READY' in log(),12)
  try:rpc_code=subprocess.run(['/usr/bin/python3','native-ime/inject_audio.py',speech],timeout=30).returncode
  except subprocess.TimeoutExpired:rpc_code=-1
  cal=poll(lambda:re.search(r'CAL_RESULT:(\d+):(\d+):([0-9.Ee-]+)',log()),12)
  frames,nz,peak=int(cal.group(1)),int(cal.group(2)),float(cal.group(3))
  print('INDEPENDENT_ANDROID_MIC_PCM',frames,nz,peak,flush=True)
  transport_ok=rpc_code==0 and frames>32000 and nz>800 and peak>.015
  if not transport_ok:
   print('EMULATOR_TRANSPORT_UNAVAILABLE',flush=True)
   if not diagnostic:raise AssertionError('official emulator microphone injection did not reach actual Android AudioRecord')
  if diagnostic and transport_ok:
   captured=pathlib.Path(os.environ['CAPTURE_COMPARE_DIR'])/'known-public-captured.pcm'
   try:
    raw=subprocess.check_output(['adb','exec-out','run-as','publicvoice.smoke','cat','cache/known-public.pcm'],timeout=10)
    assert len(raw)==frames*2 and len(raw)<400000,'unexpected ephemeral known-public PCM size'
    captured.write_bytes(raw)
    run('shell','run-as','publicvoice.smoke','rm','cache/known-public.pcm')
    subprocess.run([os.environ['CAPTURE_COMPARE_PY'],'native-ime/compare_capture.py',os.environ['CAPTURE_COMPARE_APK'],speech,str(captured),os.environ['VOICE_EXPECTED']],check=True,timeout=90)
    assert not captured.exists()
   except Exception as e:
    print('CAPTURE_COMPARISON_BLOCKED',type(e).__name__,flush=True)
   finally:
    if captured.exists():captured.unlink()
  elif diagnostic:
   run('shell','run-as','publicvoice.smoke','rm','-f','cache/known-public.pcm')
 except Exception as e:
  transport_ok=False
  print('EMULATOR_TRANSPORT_PRECONDITION_UNAVAILABLE',type(e).__name__,flush=True)
  if not diagnostic:raise
 finally:
  if diagnostic:run('shell','run-as','publicvoice.smoke','rm','-f','cache/known-public.pcm',check=False)
  run('shell','am','force-stop','publicvoice.smoke',check=False)
IME='pro.veor.phantom.keyboard.ime/helium314.keyboard.latin.LatinIME'
run('shell','ime','enable',IME);run('shell','ime','set',IME)
assert IME in run('shell','settings','get','secure','default_input_method')
run('shell','pm','grant','pro.veor.phantom.keyboard.ime','android.permission.RECORD_AUDIO')
run('logcat','-c')
run('shell','am','start','-W','-n','publicvoice.smoke/.ProbeActivity',timeout=30)
poll(lambda:'READY:LEFT RIGHT' in log() and 'CURSOR:5:5' in log(),20)
# UIAutomator exposes the real keyboard's pinned voice key. Fail truthfully if not visible.
try: micnode=poll(mic,30)
except Exception:
 print('VISIBLE_NODES',[(label(n),n.get('resource-id'),n.get('bounds')) for n in ui() if label(n).strip()][:40]);raise
print('IME_UI_MIC',micnode.get('content-desc'))
# Prioritize the actual user voice path; ordinary Cyrillic typing is checked
# immediately after its real final insertion, in the same editor session.
tap(poll(mic,20))
poll(stop,25)
# Recorder readiness is exposed by the ordinary voice strip, not a fake success.
poll(lambda:node(lambda n:'говори' in label(n) or 'распознавание' in label(n)),60)
ref=pathlib.Path(os.environ['VOICE_EXPECTED']).read_text().strip() if speech else ''
if transport_ok:
 cfg=run('shell','dumpsys','audio',timeout=6,check=False).splitlines()
 print('PRODUCT_ANDROID_RECORDING',[(i,line.strip()) for i,line in enumerate(cfg) if any(x in line.lower() for x in ('silenced','recordactivity','pro.veor.phantom.keyboard.ime','active recording'))][-30:],flush=True)
 try:product_rpc=subprocess.run(['/usr/bin/python3','native-ime/inject_audio.py',speech],timeout=30).returncode
 except subprocess.TimeoutExpired:product_rpc=-1
 if product_rpc:
  print('PRODUCT_EMULATOR_MIC_RPC_FAILED',flush=True)
  if not diagnostic:raise AssertionError('official emulator audio injection failed')
  transport_ok=False
 time.sleep(.8)
else:time.sleep(2)
tap(poll(stop,8))
poll(lambda:mic() if stop() is None else None,50)
final=latest()
assert final.startswith('LEFT ') and final.endswith('RIGHT'),final
norm=lambda t:' '.join(re.findall(r'[^\W_]+',t.casefold().replace('ё','е')))
actual=norm(final[5:-5])
if actual:
 events=re.findall(r'TEXT:(.*)',log())
 assert len(set(events))==1,'more than one distinct voice editor write'
 print('REAL_RUSSIAN_MIC_INSERTION_PASS',flush=True)
 if actual==ref:
  print('ACOUSTIC_EXACT_REFERENCE_PASS',len(ref.split()),flush=True)
 else:
  print('ACOUSTIC_REFERENCE_DIFFERENT',len(ref.split()),len(actual.split()),'first_word_matches',bool(ref and actual.split()[0]==ref.split()[0]),flush=True)
  if not diagnostic:raise AssertionError('exact public speech fixture not recognized')
else:
 assert final=='LEFT RIGHT','silent capture inserted text'
 if not diagnostic:raise AssertionError('actual voice did not insert any text')
 print('NATIVE_SILENT_STOP_IDLE_PASS',flush=True)
 if transport_ok: print('ACOUSTIC_EMPTY_CURRENT_TRANSPORT',flush=True)
# Real ordinary Cyrillic key interaction after the actual Stop, in same editor.
nodes=ui()
letters=[n for n in nodes if any(n.get(k,'').strip().lower() in ('й','ф','ц','ы','у','в','а') for k in ('text','content-desc')) and n.get('clickable')=='true']
print('ACTUAL_CYRILLIC_KEYS',[(n.get('text'),n.get('content-desc'),n.get('bounds')) for n in letters][:6],flush=True)
for kn in letters[:2]:
 tap(kn); time.sleep(.8)
 if latest()!=final:break
if latest()==final:
 micrect=coords(poll(mic,10))
 vv=next((n for n in nodes if n.get('class','').endswith('MainKeyboardView') or n.get('resource-id','').endswith('/keyboard_view')),None)
 if vv is None:vv=next((n for n in nodes if n.get('class')=='IME_WINDOW'),None)
 assert vv is not None
 x1,y1,x2,y2=coords(vv);y1=max(y1,micrect[3])
 assert y2-y1>80 and x2-x1>100,(micrect,coords(vv))
 print('ACTUAL_KEYBOARD_REGION',x1,y1,x2,y2,flush=True)
 for fraction in (.32,.48,.64):
  if latest()!=final:break
  run('shell','input','tap',str(x1+int((x2-x1)*.15)),str(y1+int((y2-y1)*fraction)))
  time.sleep(.8)
after=poll(lambda:latest() if latest()!=final else None,6)
assert after.startswith(final[:-5]) and after.endswith('RIGHT') and len(after)>len(final) and re.search(r'[А-Яа-яЁё]',after[len(final)-5:-5]),after
print('ORDINARY_TYPING_AFTER_VOICE_PASS' if actual else 'ORDINARY_TYPING_AFTER_SILENT_STOP_PASS',flush=True)
# New microphone session after release, and cancel preparation/recording.
before_cancel=latest();tap(poll(mic,15));tap(poll(cancel,15));poll(lambda:mic() if stop() is None else None,45)
assert latest()==before_cancel,'Cancel unexpectedly changed text'
print('NATIVE_START_STOP_START_CANCEL_PASS')
