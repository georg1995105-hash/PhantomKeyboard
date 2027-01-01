#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Compare only the known licensed test PCM captured by the isolated guest.
No raw audio, transcript content or files are uploaded/logged."""
import sys,pathlib,zipfile,hashlib,re,json,shutil
import numpy as np
from scipy.signal import correlate
import soundfile as sf
import sherpa_onnx as sh
P=pathlib.Path;apk,original,raw,reference=map(P,sys.argv[1:5]);out=raw.parent/'capture-model';out.mkdir()
pins={'encoder.int8.onnx':'fb46dc31e87e4984dae9a2505dceb2cb9bf7b45dc12992dd09425dc0a773ce9d','decoder.onnx':'af4b2b18119edd8886f7f1707e425fdf6d33b04fecee10694946c097b75073d2','joiner.onnx':'5dd00da87105cefba92ee239a04d6e1fdb8b22c3e8240223aa435da732828aee','tokens.txt':'4af4f59269ff664ea6a55838b12fa0cb5e07bd5e019202b4d38b3fbc9275e923'}
with zipfile.ZipFile(apk) as z:
 for name,digest in {**pins,'silero_vad.onnx':'9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6'}.items():
  path='assets/local_voice/'+('' if name=='silero_vad.onnx' else 'rnnt/')+name;dest=out/name
  with z.open(path) as r,dest.open('wb') as f:shutil.copyfileobj(r,f)
  with dest.open('rb') as f:assert hashlib.file_digest(f,'sha256').hexdigest()==digest,name
x,sr=sf.read(original,dtype='float32');assert sr==16000 and x.ndim==1
y=np.fromfile(raw,dtype='<i2').astype(np.float32)/32768.;raw.unlink()
assert len(y)>=len(x)>0 and len(y)<=16000*12
def align(a,b):
 a=np.asarray(a,dtype=np.float64);b=np.asarray(b,dtype=np.float64)
 a=a-a.mean();n=len(a)
 c=correlate(b,a,mode='valid',method='fft')
 q=np.r_[0.,np.cumsum(b*b)];sum2=q[n:]-q[:-n]
 q2=np.r_[0.,np.cumsum(b)];sum1=q2[n:]-q2[:-n]
 energy=np.maximum(1e-12,sum2-sum1**2/n)
 score=c/np.sqrt(energy*np.dot(a,a))
 i=int(np.argmax(score));return i,float(score[i])
offset,corr=align(x,y);aligned=y[offset:offset+len(x)]
parts=[]
for q in range(3):
 lo=q*len(x)//3;hi=(q+1)*len(x)//3
 a=x[lo:hi];start=max(0,offset+lo-2400);end=min(len(y),offset+hi+2400)
 i,c=align(a,y[start:end]);parts.append({'part':q+1,'correlation':round(c,4),'offset_delta_samples':start+i-(offset+lo)})
rec=sh.OfflineRecognizer.from_transducer(encoder=str(out/'encoder.int8.onnx'),decoder=str(out/'decoder.onnx'),joiner=str(out/'joiner.onnx'),tokens=str(out/'tokens.txt'),model_type='nemo_transducer',num_threads=2,feature_dim=64,decoding_method='greedy_search',blank_penalty=0.0)
def tokens(s):return re.findall(r'[^\W_]+',s.casefold().replace('ё','е'))
ref=tokens(reference.read_text())
def decode(a):
 s=rec.create_stream();s.accept_waveform(16000,np.asarray(a,dtype='float32'));rec.decode_stream(s);return tokens(s.result.text)
def vad(a):
 cfg=sh.VadModelConfig();cfg.silero_vad.model=str(out/'silero_vad.onnx')
 cfg.silero_vad.threshold=.5;cfg.silero_vad.min_speech_duration=.25;cfg.silero_vad.min_silence_duration=2.;cfg.silero_vad.max_speech_duration=26.;cfg.silero_vad.window_size=512;cfg.sample_rate=16000;cfg.num_threads=1;cfg.provider='cpu'
 v=sh.VoiceActivityDetector(cfg,buffer_size_in_seconds=60);parts=[]
 def drain():
  while not v.empty():
   seg=v.front;parts.append((int(seg.start),np.asarray(seg.samples,dtype=np.float32).copy()));v.pop()
 for i in range(0,len(a),512):
  q=a[i:i+512]
  if len(q)<512:q=np.pad(q,(0,512-len(q)))
  v.accept_waveform(q);drain()
 v.flush();drain()
 words=[]
 for start,data in parts:words+=decode(data)
 return words,[(start,len(data)) for start,data in parts]
def distance(a,b):
 prev=list(range(len(b)+1))
 for i,x in enumerate(a,1):
  cur=[i]
  for j,y in enumerate(b,1):cur.append(min(cur[-1]+1,prev[j]+1,prev[j-1]+(x!=y)))
  prev=cur
 return prev[-1]
def grade(t):
 return {'category':'EXACT' if t==ref else ('EMPTY' if not t else 'DIFFERENT'),'words':len(t),'reference_words':len(ref),'word_errors':distance(ref,t),'first_word_matches':bool(t and ref and t[0]==ref[0])}
a=decode(y);b,segments=vad(y);c=decode(aligned)
print('GUEST_CAPTURE_PUBLIC_PCM',json.dumps({'frames':len(y),'reference_frames':len(x),'offset_samples':offset,'offset_ms':round(offset/16,1),'normalized_correlation':round(corr,4),'chunk_alignment':parts,'captured_whole':grade(a),'captured_vad':grade(b),'aligned_whole':grade(c),'vad_segments':segments},ensure_ascii=False),flush=True)
shutil.rmtree(out)
