#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""One short previously authorized public CC BY 4.0 Russian DEV recording.
No user audio, no audio upload, no new model benchmark."""
import csv,hashlib,io,json,pathlib,re,subprocess,sys,urllib.request,zipfile,os
P=pathlib.Path;out=P(sys.argv[1])
BASE='https://huggingface.co/datasets/speechbrain/common_language'
REV='16ea653dd7d6a92f8fd80839466b1c6be1df300a'
SIZE=3778055905
ARCHIVE_SHA='8c986677cd5a6d1067fbbee8fbff3ffa862e14cdc214a47eb364afe738b1a84d'
MEMBER='eb6ac2426bceac6a89e52ab6bfe8e9b72dc8680d369cbe225b3d114e07ee46b8'
REF='985229bdcf217dca3ab675b03b705eeb183740c8f13be402bad7b7181febdb91'
META='000dd9d873b935d626edfec90b4e8c8988c323a1719a9895cee3eae19ae31cda'
def sha(b):return hashlib.sha256(b).hexdigest()
def norm(s):return ' '.join(re.findall(r'[^\W_]+',s.casefold().replace('ё','е')))
class DataSlice(io.RawIOBase):
 def __init__(self,url):self.url=url;self.pos=0;self.got=0
 def readable(self):return True
 def seekable(self):return True
 def tell(self):return self.pos
 def seek(self,offset,whence=0):
  if whence==1:offset+=self.pos
  elif whence==2:offset+=SIZE
  if not 0<=offset<=SIZE:raise OSError('range seek')
  self.pos=offset;return self.pos
 def read(self,n=-1):
  n=min(SIZE-self.pos,n if n>=0 else SIZE-self.pos)
  if not n:return b''
  if n>16*1024*1024 or self.got+n>56*1024*1024:raise OSError('refuse overbroad download')
  start=self.pos;end=start+n-1;u=self.url+'?qa_bytes='+str(start)+'-'+str(end)
  req=urllib.request.Request(u,headers={'Range':f'bytes={start}-{end}','Accept-Encoding':'identity'})
  with urllib.request.urlopen(req,timeout=22) as r:
   if r.status!=206 or r.headers.get('Content-Range')!=f'bytes {start}-{end}/{SIZE}':raise OSError('server did not honor exact bounded range')
   b=r.read(n+1)
  if len(b)!=n:raise OSError('unexpected body length')
  self.got+=n;self.pos+=n;return b
official=BASE.replace('/datasets/','/api/datasets/')+'/tree/'+REV+'/data?limit=100'
td=json.load(urllib.request.urlopen(official,timeout=22))
assert any(x.get('path')=='data/CommonLanguage.zip' and x['lfs']['oid']==ARCHIVE_SHA and x['size']==SIZE for x in td)
prefix='common_voice_kpd/Russian/';found=False
with zipfile.ZipFile(DataSlice(BASE+'/resolve/'+REV+'/data/CommonLanguage.zip')) as z:
 md=z.read(prefix+'dev.csv');assert sha(md)==META
 rows=csv.reader(io.StringIO(md.decode('utf-16')),delimiter='\t');next(rows)
 for _,speaker,name,reference,_,_ in rows:
  p=prefix+'dev/'+speaker+'/'+name
  if sha(p.encode())!=MEMBER:continue
  info=z.getinfo(p)
  assert info.header_offset==2928026763 and info.CRC==0x2add4dc4 and info.compress_size==60975 and info.file_size==92972
  assert sha(norm(reference).encode())==REF
  raw=out/'speech-source.raw';raw.write_bytes(z.read(info))
  subprocess.run(['ffmpeg','-nostdin','-v','error','-y','-i',str(raw),'-ar','16000','-ac','1','-c:a','pcm_s16le',str(out/'speech.wav')],check=True,timeout=25)
  if os.environ.get('COMPARE_MODE')!='1':raw.unlink()
  (out/'reference.txt').write_text(norm(reference));found=True;break
assert found
import wave
with wave.open(str(out/'speech.wav')) as w:
 assert w.getframerate()==16000 and w.getnchannels()==1 and w.getsampwidth()==2 and 0<w.getnframes()<=160000
print('PUBLIC_NATURAL_RUSSIAN_DEV_FIXTURE_READY',MEMBER,'CC BY 4.0 SpeechBrain CommonLanguage Russian DEV',flush=True)
