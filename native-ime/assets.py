#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Fetch only official immutable, license-cleared public assets on GitHub Actions."""
import hashlib,pathlib,sys,urllib.request,zipfile
P=pathlib.Path
root=P(sys.argv[1]);assets=root/'app/src/main/assets/local_voice';libs=root/'app/libs'
assets.mkdir(parents=True,exist_ok=True);libs.mkdir(parents=True,exist_ok=True);(assets/'rnnt').mkdir(exist_ok=True)
base='https://huggingface.co/csukuangfj/sherpa-onnx-nemo-transducer-punct-giga-am-v4-ru-en-2026-11-28/resolve/963201ca6ea635f0c37efa8b1d1ab62f9b47cdb1/'
files=[
 (libs/'sherpa-onnx-2.0.3.aar','https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/sherpa-onnx-2.0.3.aar',52411426,'4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50'),
 (assets/'silero_vad.onnx','https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx',643854,'9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6'),
 (assets/'rnnt/encoder.int8.onnx',base+'encoder.int8.onnx',240077125,'fb46dc31e87e4984dae9a2505dceb2cb9bf7b45dc12992dd09425dc0a773ce9d'),
 (assets/'rnnt/decoder.onnx',base+'decoder.onnx',4600143,'af4b2b18119edd8886f7f1707e425fdf6d33b04fecee10694946c097b75073d2'),
 (assets/'rnnt/joiner.onnx',base+'joiner.onnx',2712927,'5dd00da87105cefba92ee239a04d6e1fdb8b22c3e8240223aa435da732828aee'),
 (assets/'rnnt/tokens.txt',base+'tokens.txt',9982,'4af4f59269ff664ea6a55838b12fa0cb5e07bd5e019202b4d38b3fbc9275e923')]
def fetch(path,url,size,sha):
 h=hashlib.sha256();n=0;t=path.with_suffix(path.suffix+'.tmp')
 try:
  with urllib.request.urlopen(urllib.request.Request(url,headers={'User-Agent':'PhantomKeyboard-public-build'}),timeout=45) as r,t.open('wb') as f:
   while chunk:=r.read(1024*1024):
    n+=len(chunk)
    if n>size:raise ValueError('oversize asset')
    h.update(chunk);f.write(chunk)
  if n!=size or h.hexdigest()!=sha:raise ValueError(f'asset mismatch {path.name} {n} {h.hexdigest()}')
  t.replace(path);print('VERIFIED',path.name,n,h.hexdigest(),flush=True)
 finally:
  if t.exists():t.unlink()
for item in files:fetch(*item)
def license(name,url,size,blob):
 data=urllib.request.urlopen(urllib.request.Request(url,headers={'User-Agent':'PhantomKeyboard-public-build'}),timeout=30).read(size+1)
 assert len(data)==size and hashlib.sha1(f'blob {size}\0'.encode()+data).hexdigest()==blob,name
 (assets/name).write_bytes(data)
license('GigaAM-MIT-LICENSE',base+'LICENSE',1061,'ce2b0fb3073e5598c938252c71033711ee9977e1')
license('Sherpa-ONNX-Apache-LICENSE','https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/38016c6e0622e90bf417c35e8b47e0eb805af417/LICENSE',11358,'d645695673349e3947e8e5ae42332d0ac3164cd7')
license('Silero-VAD-MIT-LICENSE','https://raw.githubusercontent.com/snakers4/silero-vad/446da2ad95fc90d67a3b12e12ea3f5410b9b3ec4/LICENSE',1075,'0bf5e90cac691b999d4a35044f97167d7bbbf0b9')
with zipfile.ZipFile(files[0][0]) as z:
 names=z.namelist()
 for abi in ('arm64-v8a','x86_64'):
  assert any(x.startswith('jni/'+abi+'/') and x.endswith('.so') for x in names),abi
 for n in names:
  if n.upper().startswith('META-INF/') and any(w in n.upper() for w in ('LICENSE','NOTICE','COPYING')):
   if not n.endswith('/'):(assets/('Sherpa-AAR-'+n.rsplit('/',1)[-1])).write_bytes(z.read(n))
print('PUBLIC_ASSETS_READY')
