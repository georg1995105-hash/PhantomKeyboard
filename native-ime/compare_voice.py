#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Focused exact public PCM / pinned stock E2E and VAD comparison. No product mutation."""
import pathlib,sys,zipfile,hashlib,wave,math,re,os,json,io
import numpy as np
import soundfile as sf
from scipy.signal import resample_poly
import sherpa_onnx as sh
P=pathlib.Path;apk=P(sys.argv[1]);out=P(sys.argv[2]);model=out/'exact-model';model.mkdir()
pins={'encoder.int8.onnx':'fb46dc31e87e4984dae9a2505dceb2cb9bf7b45dc12992dd09425dc0a773ce9d','decoder.onnx':'af4b2b18119edd8886f7f1707e425fdf6d33b04fecee10694946c097b75073d2','joiner.onnx':'5dd00da87105cefba92ee239a04d6e1fdb8b22c3e8240223aa435da732828aee','tokens.txt':'4af4f59269ff664ea6a55838b12fa0cb5e07bd5e019202b4d38b3fbc9275e923'}
with zipfile.ZipFile(apk) as z:
 for name,digest in {**pins,'silero_vad.onnx':'9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6'}.items():
  path='assets/local_voice/'+('' if name=='silero_vad.onnx' else 'rnnt/')+name
  dest=model/name
  with z.open(path) as r,dest.open('wb') as f:
   import shutil;shutil.copyfileobj(r,f)
  with dest.open('rb') as f:assert hashlib.file_digest(f,'sha256').hexdigest()==digest,name
def norm(s):return ' '.join(re.findall(r'[^\W_]+',s.casefold().replace('ё','е')))
ref=(out/'reference.txt').read_text().strip()
audio,sr=sf.read(out/'speech.wav',dtype='float32');assert sr==16000 and audio.ndim==1
assert np.isfinite(audio).all()
raw=out/'speech-source.raw'
assert raw.is_file()
prior,psr=sf.read(io.BytesIO(raw.read_bytes()),dtype='float32');assert prior.ndim==1 and psr>=16000
if psr!=16000:
 g=math.gcd(psr,16000);prior=resample_poly(prior,16000//g,psr//g).astype('f')
prior=np.clip(np.rint(prior*32768),-32768,32767).astype(np.int16).astype(np.float32)/32768.
raw.unlink()
rec=sh.OfflineRecognizer.from_transducer(encoder=str(model/'encoder.int8.onnx'),decoder=str(model/'decoder.onnx'),joiner=str(model/'joiner.onnx'),tokens=str(model/'tokens.txt'),model_type='nemo_transducer',num_threads=2,feature_dim=64,decoding_method='greedy_search',blank_penalty=0.0)
def decode(a):
 if not len(a):return ''
 s=rec.create_stream();s.accept_waveform(16000,np.asarray(a,dtype='float32'));rec.decode_stream(s);return norm(s.result.text)
def vad_parts(a):
 cfg=sh.VadModelConfig()
 cfg.silero_vad.model=str(model/'silero_vad.onnx')
 cfg.silero_vad.threshold=.5;cfg.silero_vad.min_speech_duration=.25
 cfg.silero_vad.min_silence_duration=2.;cfg.silero_vad.max_speech_duration=26.;cfg.silero_vad.window_size=512
 cfg.sample_rate=16000;cfg.num_threads=1;cfg.provider='cpu'
 v=sh.VoiceActivityDetector(cfg,buffer_size_in_seconds=60)
 parts=[]
 def drain():
  while not v.empty():
   seg=v.front
   parts.append((int(seg.start),np.asarray(seg.samples,dtype=np.float32).copy()));v.pop()
 for i in range(0,len(a),512):
  q=a[i:i+512]
  if len(q)<512:q=np.pad(q,(0,512-len(q)))
  v.accept_waveform(q);drain()
 v.flush();drain()
 return parts
def evaluate(name,a):
 seg=vad_parts(a);stock=[];lead=[];last=0;rows=[]
 for start,data in seg:
  assert 0<=start<=len(a) and len(data)>0
  begin=max(last,0,start-5120)
  prefix=a[begin:start]
  stock.append(decode(data));lead.append(decode(np.concatenate((prefix,data))))
  rows.append({'start_samples':start,'length_samples':len(data),'lead_samples':len(prefix)})
  last=start+len(data)
 whole=decode(a)
 result={'name':name,'reference':ref,'whole':whole,'vad':' '.join(x for x in stock if x),'vad_leading_320ms':' '.join(x for x in lead if x),'segments':rows,'input_samples':len(a)}
 print('EXACT_VOICE_COMPARISON',json.dumps(result,ensure_ascii=False),flush=True)
 return result
print('SOURCE_NORMALIZATION',psr,len(prior),len(audio),'peak',float(np.max(np.abs(audio))),flush=True)
# Same injected format: 200ms leading and 500ms trailing silence.
injected=np.concatenate((np.zeros(3200,np.float32),audio,np.zeros(8000,np.float32)))
# Previous real product waited ~3.7s before injected PCM and ~1.2s after.
padded=np.concatenate((np.zeros(59200,np.float32),injected,np.zeros(19200,np.float32)))
results=[evaluate('prior-exact-resample',prior),evaluate('current-injected-pcm',injected),evaluate('product-timed-pcm',padded)]
silence=vad_parts(np.zeros(104000,np.float32))
assert not silence,'silence must never produce a speech segment'
print('SILENCE_GATE_PASS',flush=True)
(out/'compare-result.json').write_text(json.dumps(results,ensure_ascii=False))
