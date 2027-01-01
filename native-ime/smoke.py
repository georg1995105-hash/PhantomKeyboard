#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Actual installed IME + synthetic editor; no test-only path in product."""
import subprocess,time,re,sys,os,json,base64,pathlib
def run(*a,timeout=25,check=True):
 p=subprocess.run(['adb',*a],capture_output=True,text=True,timeout=timeout)
 if check and p.returncode:raise RuntimeError('adb '+str(a)+': '+p.stderr[-300:])
 return p.stdout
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
def tap(n):
 p=[int(x) for x in re.findall(r'\d+',n.get('bounds',''))];assert len(p)==4
 run('shell','input','tap',str((p[0]+p[2])//2),str((p[1]+p[3])//2))
def log():return run('logcat','-d','-s','NATIVE_PROBE:I','*:S')
def latest():
 t=re.findall(r'TEXT:(.*)',log());return t[-1].strip() if t else 'LEFT RIGHT'
def mic():
 return node(lambda n:any(k in label(n) for k in ('voice input','voice typing','microphone','голосовой ввод','микрофон','голосовой набор','voice','голос')) and 'остановить' not in label(n) and 'отменить' not in label(n))
def stop():return node(lambda n:'остановить и вставить текст' in label(n))
def cancel():return node(lambda n:'отменить диктовку' in label(n))
IME='pro.veor.phantom.keyboard.ime/helium314.keyboard.latin.LatinIME'
run('shell','ime','enable',IME);run('shell','ime','set',IME)
assert IME in run('shell','settings','get','secure','default_input_method')
run('shell','pm','grant','pro.veor.phantom.keyboard.ime','android.permission.RECORD_AUDIO')
run('logcat','-c')
run('shell','am','start','-W','-n','publicvoice.smoke/.ProbeActivity',timeout=30)
poll(lambda:'READY:LEFT RIGHT' in log(),20)
# UIAutomator exposes the real keyboard's pinned voice key. Fail truthfully if not visible.
try: micnode=poll(mic,30)
except Exception:
 print('VISIBLE_NODES',[(label(n),n.get('resource-id'),n.get('bounds')) for n in ui() if label(n).strip()][:40]);raise
print('IME_UI_MIC',micnode.get('content-desc'))
# Actual keyboard key via accessible virtual nodes where exposed; if framework hides
# virtual letters, use the actual keyboard window bounds and known first qwerty row.
keys=ui(); ordinary=next((n for n in keys if label(n).strip() in ('й','ф','ц','ы') and n.get('clickable')=='true'),None)
if ordinary is None:
 keyboard=next((n for n in keys if (n.get('class','').endswith('MainKeyboardView') or n.get('resource-id','').endswith('/keyboard_view'))),None)
 if keyboard is None:
  keyboard=next((n for n in keys if n.get('class')=='IME_WINDOW'),None)
 if keyboard is not None:
  x1,y1,x2,y2=[int(x) for x in re.findall(r'\d+',keyboard.get('bounds',''))]
  run('shell','input','tap',str(x1+int((x2-x1)*.15)),str(y1+int((y2-y1)*.28)))
 else:raise AssertionError('actual native key not exposed')
else:tap(ordinary)
typed=poll(lambda:latest() if latest()!='LEFT RIGHT' else None,10)
assert typed.startswith('LEFT ') and typed.endswith('RIGHT') and re.search(r'[А-Яа-яЁё]',typed[5:-5]), typed
print('NATIVE_TYPED',typed)
run('shell','am','force-stop','publicvoice.smoke')
run('logcat','-c');run('shell','am','start','-W','-n','publicvoice.smoke/.ProbeActivity');poll(lambda:'READY:LEFT RIGHT' in log(),20)
tap(poll(mic,20))
poll(stop,25)
# Recorder readiness is exposed by the ordinary voice strip, not a fake success.
poll(lambda:node(lambda n:'говори' in label(n) or 'распознавание' in label(n)),60)
speech=os.environ.get('VOICE_FIXTURE')
ref=pathlib.Path(os.environ['VOICE_EXPECTED']).read_text().strip() if speech else ''
if speech:
 p=subprocess.run(['paplay','--device=phantom_voice',speech],timeout=20)
 if p.returncode:raise AssertionError('public host sound delivery failed')
 time.sleep(.8)
else:time.sleep(2)
tap(poll(stop,8))
poll(lambda:mic() if stop() is None else None,50)
final=latest()
assert final.startswith('LEFT ') and final.endswith('RIGHT'),final
if speech:
 norm=lambda t:' '.join(re.findall(r'[^\W_]+',t.casefold().replace('ё','е')))
 actual=norm(final[5:-5])
 print('PUBLIC_RUSSIAN_REFERENCE',ref,'ACTUAL',actual,flush=True)
 assert ref and actual==ref, 'exact public speech fixture not recognized'
 print('REAL_RUSSIAN_MIC_INSERTION_PASS',flush=True)
 # Test an ordinary physical key event after the actual external InputConnection commit.
 kn=node(lambda n:label(n).strip() in ('й','ф','ц','ы') and n.get('clickable')=='true')
 if kn is not None:tap(kn)
 else:
  vv=node(lambda n:n.get('class','').endswith('MainKeyboardView') or n.get('class')=='IME_WINDOW')
  assert vv is not None
  x1,y1,x2,y2=[int(x) for x in re.findall(r'\d+',vv.get('bounds',''))]
  run('shell','input','tap',str(x1+int((x2-x1)*.15)),str(y1+int((y2-y1)*.28)))
 after=poll(lambda:latest() if latest()!=final else None,10)
 assert after.startswith(final[:-5]) and after.endswith('RIGHT') and len(after)>len(final),after
 print('ORDINARY_TYPING_AFTER_VOICE_PASS',flush=True)
else:
 assert final=='LEFT RIGHT','silent capture inserted text'
 print('NATIVE_MIC_STOP_IDLE','synthetic silent input',final)
# New microphone session after release, and cancel preparation/recording.
tap(poll(mic,15));tap(poll(cancel,15));poll(lambda:mic() if stop() is None else None,45)
print('NATIVE_START_STOP_START_CANCEL_PASS')
