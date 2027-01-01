#!/usr/bin/env python3
"""Public local speech developer study. No application, private inputs or transcript output."""
import collections, csv, hashlib, importlib.util, io, json, math, os, re, statistics, subprocess, sys, tarfile, time, urllib.request, zipfile
from pathlib import Path
import numpy as np
import soundfile as sf
from scipy.signal import resample_poly
import torch
import sherpa_onnx as sh

HERE=Path(__file__).resolve().parent
PINS=json.loads((HERE/'model-pins.json').read_text())
MAN=json.loads((HERE/'dev-corpus.json').read_text())
def need(x,m):
    if not x:raise RuntimeError(m)
need(os.getenv('GITHUB_ACTIONS')=='true' and os.getenv('RUNNER_ENVIRONMENT')=='github-hosted','public hosted CI only')
need(sys.version_info[:2]==(3,12),'exact wheel ABI')
need(not any(os.environ.get(k) for k in ('HF_TOKEN','GH_TOKEN','GITHUB_TOKEN','HUGGING_FACE_HUB_TOKEN')),'no authentication needed')
END=time.monotonic()+max(0,int(os.environ['STUDY_DEADLINE'])-time.time())
def remaining():
    n=int(END-time.monotonic())
    need(n>0,'PUBLIC_STUDY_BUDGET_EXPIRED')
    return n
def sha(x):return hashlib.sha256(x).hexdigest()
def h(s):return sha(s.encode())
def digest(p):
    with open(p,'rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def get(url,path,n,d,gitblob=False):
    remaining();p=Path(path)
    need(url.startswith(('https://huggingface.co/','https://github.com/')),'fixed public model/corpus URL required')
    subprocess.run(['curl','-fsSL','--retry','1','--max-time',str(min(190,remaining())),url,'-o',str(p)],check=True,timeout=remaining())
    need(p.is_file() and p.stat().st_size==n,'pinned resource size')
    if gitblob:
        b=p.read_bytes()
        need(hashlib.sha1(b'blob '+str(len(b)).encode()+b'\0'+b).hexdigest()==d,'pinned git blob')
    else:need(digest(p)==d,'pinned resource SHA256')
def tokens(s):
    return re.findall(r'[^\W_]+',s.casefold().replace('ё','е'))
def q16(v):
    return np.clip(np.rint(v*32768),-32768,32767).astype('>i2').tobytes()
def pcm(raw):
    a,sr=sf.read(io.BytesIO(raw),dtype='float32')
    need(a.ndim==1 and sr>=16000 and np.isfinite(a).all(),'unexpected speech channel/rate')
    if sr!=16000:
        g=math.gcd(sr,16000);a=resample_poly(a,16000//g,sr//g).astype('f')
    b=q16(a)
    need(0<len(b)<=2*27*16000 and len(b)%2==0,'bounded speech PCM')
    return b
def asf(p):
    return np.frombuffer(p,'>i2').astype(np.float32)/32768.
class DataSlice(io.RawIOBase):
    def __init__(self,url,size,limit):self.url=url;self.size=size;self.limit=limit;self.got=0;self.pos=0
    def readable(self):return True
    def seekable(self):return True
    def tell(self):return self.pos
    def seek(self,offset,whence=0):
        if whence==1:offset+=self.pos
        elif whence==2:offset+=self.size
        if not 0<=offset<=self.size:raise OSError('range seek')
        self.pos=offset;return self.pos
    def read(self,n=-1):
        n=min(self.size-self.pos,n if n>=0 else self.size-self.pos)
        if not n:return b''
        if n>16*1024*1024 or self.got+n>self.limit:raise OSError('refuse overbroad download')
        start=self.pos;end=start+n-1;u=self.url+'?qa_bytes='+str(start)+'-'+str(end)
        req=urllib.request.Request(u,headers={'Range':'bytes=%d-%d'%(start,end),'Accept-Encoding':'identity'})
        with urllib.request.urlopen(req,timeout=min(22,remaining())) as r:
            if r.status!=206 or r.headers.get('Content-Range')!='bytes %d-%d/%d'%(start,end,self.size):raise OSError('server did not honor exact bounded range')
            b=r.read(n+1)
        if len(b)!=n:raise OSError('unexpected body length')
        self.got+=n;self.pos+=n;return b
def public_dev():
    need(set(MAN)=={'speechbrain','mswc'},'only two previously registered public DEV sources')
    # Both source rosters predate this hypothesis. No test/holdout reader exists here.
    sb=MAN['speechbrain'];cfg=sb['dev'];rev=sb['revision']
    need(sb['license']=='CC BY 4.0','public license required')
    official=sb['source'].replace('/datasets/','/api/datasets/')+'/tree/'+rev+'/data?limit=100'
    td=json.load(urllib.request.urlopen(official,timeout=22))
    need(any(x.get('path')=='data/CommonLanguage.zip' and x['lfs']['oid']==sb['archive_sha256'] and x['size']==sb['archive_bytes'] for x in td),'immutable SpeechBrain release drift')
    url=sb['source']+'/resolve/'+rev+'/data/CommonLanguage.zip'
    stream=DataSlice(url,sb['archive_bytes'],56*1024*1024)
    by={x['member_sha256']:x for x in cfg['rows']};seen=set();speakers=set();pre='common_voice_kpd/Russian/'
    need(len(by)==24,'DEV phrase roster')
    phrases=[]
    with zipfile.ZipFile(stream) as z:
        md=z.read(pre+'dev.csv')
        need(sha(md)==cfg['metadata_csv_sha'],'metadata changed')
        rd=csv.reader(io.StringIO(md.decode('utf-16')),delimiter='\t');next(rd)
        for _,sp,name,ref,_,_ in rd:
            path=pre+'dev/'+sp+'/'+name;key=h(path)
            if key not in by:continue
            item=by[key];info=z.getinfo(path)
            need(key not in seen and info.header_offset==item['header_offset'] and info.CRC==int(item['zip_crc32'],16) and info.compress_size==item['compressed_bytes'] and info.file_size==item['file_bytes'] and h(' '.join(tokens(ref)))==item['ref_sha256'],'selected evidence mismatch')
            need(bool(sp),'DEV phrase speaker metadata')
            seen.add(key);speakers.add(sp);phrases.append(('public_phrases',ref,pcm(z.read(info))))
    need(seen==set(by) and len(speakers)==cfg['distinct_speakers'],'missing known DEV phrase or roster speakers')
    print('PUBLIC_DEV_PHRASES',len(phrases),'distinct speakers',len(speakers),flush=True)
    dat=MAN['mswc'];cfg=dat['dev'];base=dat['source']+'/resolve/'+dat['revision']+'/'
    need(dat['license']=='CC BY 4.0','public license required')
    meta=Path('mswc-split-meta.tar.gz')
    get(base+'data/splits/ru/splits.tar.gz',meta,12162098,'9bde855b5915d288020f55a6895d627d2447ee0f42d2f62f661d58caccf7534c')
    with tarfile.open(meta,'r:gz') as t:
        row=t.extractfile('dev.csv')
        need(row is not None,'DEV labels exist');v=row.read()
    need(sha(v)==cfg['metadata_csv_sha'],'split changed')
    rd=csv.reader(io.StringIO(v.decode()));next(rd)
    by={x['member_sha256']:x for x in cfg['rows']};labels={};speakers=set()
    need(len(by)==48,'DEV single word roster')
    for path,word,valid,speaker,_ in rd:
        key=h(os.path.splitext('_'.join(path.split('/')))[0]+'.opus')
        if key in by:
            need(key not in labels and valid=='True' and h(word)==by[key]['ref_sha256'] and bool(speaker),'label or speaker changed')
            labels[key]=word;speakers.add(speaker)
    need(set(by)==set(labels) and len(speakers)==cfg['distinct_speakers'],'lost DEV labels or roster speakers');meta.unlink()
    local=Path('mswc-dev.tgz')
    get(base+cfg['archive'],local,cfg['archive_bytes'],cfg['archive_sha256']);seen=set();words=[]
    with tarfile.open(local,'r|gz') as t:
        for i in t:
            name=h(i.name.removeprefix('./'))
            if name not in by:continue
            need(i.isfile() and name not in seen and 0<i.size<=300000,'unsafe member')
            seen.add(name);f=t.extractfile(i);need(f is not None,'DEV member readable')
            b=pcm(f.read());need(0<len(b)<=2*2*16000,'not a short labelled example')
            words.append(('public_single_words',labels[name],b))
    need(seen==set(by),'missing selected DEV member');local.unlink()
    print('PUBLIC_DEV_SINGLE_WORDS',len(words),'distinct speakers',len(speakers),flush=True)
    return phrases+words
def generated():
    cmd=os.environ['STUDY_ESPEAK']
    texts=(
        'не останавливай загрузку','останови загрузку',
        'не удаляй запись','удаляй запись',
        'версия один точка двадцать восемь','версия один точка двадцать девять',
        'кодекс проверяет гитхаб','кодекс не меняет гитхаб',
        'андроид запускает питон','андроид не запускает питон',
    )
    out=[]
    for i,t in enumerate(texts):
        p=Path('speech-'+str(i)+'.wav')
        subprocess.run([cmd,'-v','ru','-s','150','-w',str(p),t],check=True,timeout=min(15,remaining()),stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        b=pcm(p.read_bytes());p.unlink();out.append(('synthetic_critical',t,b))
    # Deterministic non-speech controls, no external recordings or music.
    rng=np.random.default_rng(128129)
    for n in (16000,32000):
        out.append(('synthetic_silence','',q16(np.zeros(n,dtype='float32'))))
        for amplitude in (.004,.025):
            noise=rng.standard_normal(n).astype('float32')*amplitude
            out.append(('synthetic_noise','',q16(noise)))
    return out
def models():
    current=Path('current');official=Path('official');current.mkdir();official.mkdir()
    for name,meta in PINS['current'].items():get(PINS['current_url']+name,current/name,*meta)
    start=time.perf_counter()
    a=sh.OfflineRecognizer.from_transducer(encoder=str(current/'encoder.int8.onnx'),decoder=str(current/'decoder.onnx'),joiner=str(current/'joiner.onnx'),tokens=str(current/'tokens.txt'),model_type='nemo_transducer',num_threads=2,feature_dim=64,decoding_method='greedy_search',blank_penalty=0.0)
    print('PINNED_INT8_GREEDY_LOAD_MS',round(1000*(time.perf_counter()-start)),flush=True)
    for name,meta in PINS['official'].items():
        n,d,*g=meta;get(PINS['official_url']+name,official/name,n,d,bool(g and g[0]))
    need((official/'LICENSE').stat().st_size==1061 and (current/'LICENSE').stat().st_size==1061,'MIT license pins')
    os.environ['HF_HUB_OFFLINE']='1';os.environ['TRANSFORMERS_OFFLINE']='1'
    torch.set_num_threads(2);torch.set_num_interop_threads(1)
    spec=importlib.util.spec_from_file_location('verified_gigaam_v4',official/'modeling_gigaam.py')
    need(spec is not None and spec.loader is not None,'reference source loader')
    mod=importlib.util.module_from_spec(spec);sys.modules[spec.name]=mod;spec.loader.exec_module(mod)
    start=time.perf_counter()
    o=mod.GigaAMModel.from_pretrained(str(official.resolve()),local_files_only=True,device='cpu',fp16_encoder=False,torch_dtype=torch.float32).eval()
    model=o.model
    need(set(model.heads.keys())=={'e2e','raw'} and set(model.decodings.keys())=={'e2e','raw'},'exact official dual RNNT heads')
    need(next(model.parameters()).device.type=='cpu','CPU reference only')
    for k in ('e2e','raw'):
        head=model.heads[k];need(head.decoder.embed.num_embeddings==1025 and head.decoder.lstm.num_layers==1 and head.decoder.pred_hidden==320 and head.joint.enc_hidden==768,'checkpoint head geometry')
    need(model.decodings['raw'].tokenizer.model.get_piece_size()==1024 and model.decodings['e2e'].tokenizer.model.get_piece_size()==1024,'matched tokenizer geometry')
    print('OFFICIAL_SHARED_ENCODER_LOAD_MS',round(1000*(time.perf_counter()-start)),flush=True)
    return a,model
def a_decode(a,p):
    t=time.perf_counter()
    st=a.create_stream();st.accept_waveform(16000,asf(p));a.decode_stream(st);q=st.result
    return q.text,(time.perf_counter()-t)*1000
@torch.inference_mode()
def bc_decode(model,p):
    wav=torch.from_numpy(asf(p)).unsqueeze(0);lens=torch.tensor([wav.shape[-1]],dtype=torch.long)
    t=time.perf_counter();encoded,lengths=model.forward(wav,lens,language=None,future_context_ms=None)
    ems=(time.perf_counter()-t)*1000;out={}
    # Both heads consume the exact same encoded tensor and length.
    for k in ('e2e','raw'):
        remaining();t=time.perf_counter()
        v=model._decode_head(model.heads[k],model.decodings[k],encoded,lengths,lens,False)
        need(len(v)==1 and isinstance(v[0][0],str),'actual official head result')
        out[k]=(v[0][0],(time.perf_counter()-t)*1000)
    return out,ems
def aligned(ref,hyp):
    n,m=len(ref),len(hyp)
    d=[[0]*(m+1) for _ in range(n+1)]
    for i in range(n+1):d[i][0]=i
    for j in range(m+1):d[0][j]=j
    for i in range(1,n+1):
        for j in range(1,m+1):
            d[i][j]=min(d[i-1][j]+1,d[i][j-1]+1,d[i-1][j-1]+(ref[i-1]!=hyp[j-1]))
    rows=[];i=n;j=m
    while i or j:
        if i and j and ref[i-1]==hyp[j-1] and d[i][j]==d[i-1][j-1]:
            rows.append((ref[i-1],hyp[j-1],'ok'));i-=1;j-=1
        elif i and j and d[i][j]==d[i-1][j-1]+1:
            rows.append((ref[i-1],hyp[j-1],'S'));i-=1;j-=1
        elif i and d[i][j]==d[i-1][j]+1:
            rows.append((ref[i-1],'','D'));i-=1
        else:
            need(j and d[i][j]==d[i][j-1]+1,'alignment');rows.append(('',hyp[j-1],'I'));j-=1
    return list(reversed(rows))
NEG={'не','нет','ни','нельзя','без'}
TECH={'гитхаб':'github','github':'github','кодекс':'codex','codex':'codex','андроид':'android','android':'android','питон':'python','python':'python'}
def semantic(s):
    s=s.casefold().replace('ё','е')
    for spoken,num in (('один точка двадцать восемь','128'),('один точка двадцать девять','129')):
        s=re.sub(r'(?<!\w)'+spoken+r'(?!\w)',' version'+num+' ',s)
    s=re.sub(r'(?<!\d)1[.,]28(?!\d)',' version128 ',s)
    s=re.sub(r'(?<!\d)1[.,]29(?!\d)',' version129 ',s)
    return [TECH.get(v,v) for v in tokens(s)]
def score(ref,hyp,synthetic):
    rr,hh=tokens(ref),tokens(hyp)
    a=aligned(rr,hh);c=collections.Counter(op for _,_,op in a)
    neg_miss=sum(r in NEG and r!=h for r,h,_ in a)
    neg_extra=sum(h in NEG and r!=h for r,h,_ in a)
    sm=semantic(ref);shh=semantic(hyp)
    sa=aligned(sm,shh)
    critical=lambda x:x in NEG or x in {'github','codex','android','python','version128','version129'} or x.isdigit()
    cm=sum(critical(r) and r!=h for r,h,_ in sa)
    ca=sum(critical(h) and r!=h for r,h,_ in sa)
    return {'words':len(rr),'S':c['S'],'D':c['D'],'I':c['I'],'neg_missing':neg_miss,'neg_extra':neg_extra,
            'critical_missing':cm,'critical_extra':ca,'empty':bool(rr and not hh),'false_words':len(hh) if not rr else 0,
            'false_clip':bool(not rr and hh),'lexical_exact':rr==hh,'semantic_exact':sm==shh}
def percentile(x,p):
    return round(float(np.percentile(x,p)),2)
def summarize(rows,groups,arms):
    reports={}
    keys=['words','S','D','I','neg_missing','neg_extra','critical_missing','critical_extra','empty','false_words','false_clip','lexical_exact','semantic_exact']
    for group in groups:
        group_rows=[r for r in rows if r['group']==group or group=='all_public' and r['group'].startswith('public_')]
        if not group_rows:continue
        one={}
        for arm in arms:
            score0={k:sum(r[arm][k] for r in group_rows) for k in keys}
            if score0['words']:
                score0['WER_pct']=round(100*sum(score0[x] for x in ('S','D','I'))/score0['words'],3)
            else:score0['WER_pct']=None
            ts=[r[arm]['ms'] for r in group_rows];rtf=[r[arm]['ms']/1000/r['seconds'] for r in group_rows]
            score0.update(clips=len(group_rows),p50_ms=percentile(ts,50),p95_ms=percentile(ts,95),p95_RTF=percentile(rtf,95))
            one[arm]=score0
        # Count paired wins/losses even if aggregate WER looks better.
        es=lambda d:sum(d[x] for x in ('S','D','I'))
        one['raw_vs_e2e']={'wins':sum(es(r['RAW'])<es(r['E2E']) for r in group_rows),'losses':sum(es(r['RAW'])>es(r['E2E']) for r in group_rows),'critical_regressions':sum(r['RAW']['critical_missing']+r['RAW']['critical_extra']>r['E2E']['critical_missing']+r['E2E']['critical_extra'] for r in group_rows)}
        reports[group]=one
    return reports
def main():
    need(score('не удаляй','удаляй',False)['neg_missing']==1 and score('версия один точка двадцать восемь','версия 1.28',True)['semantic_exact'],'metric selfcheck')
    cases=public_dev()+generated()
    need(len(cases)==88,'frozen 72 DEV + 10 critical + 6 non-speech cases')
    print('PCM_ROSTER_SHA256',sha(b''.join(hashlib.sha256(p).digest() for _,_,p in cases)),flush=True)
    a,m=models()
    # Ignore one fixed synthetic warm-up (not a measured row).
    warm=q16(np.zeros(16000,dtype='float32'));a_decode(a,warm);bc_decode(m,warm)
    rows=[];encoder=[]
    for i,(group,ref,p) in enumerate(cases,1):
        remaining();digest0=sha(p);av,at=a_decode(a,p);heads,emt=bc_decode(m,p)
        need(sha(p)==digest0,'same exact PCM for all three decoders')
        row={'group':group,'seconds':len(p)/32000}
        for name,(hyp,ms) in [('INT8_GREEDY',(av,at)),('E2E',(heads['e2e'][0],emt+heads['e2e'][1])),('RAW',(heads['raw'][0],emt+heads['raw'][1]))]:
            val=score(ref,hyp,group.startswith('synthetic_'));val['ms']=ms;row[name]=val
        encoder.append(emt);rows.append(row)
        if i%12==0:print('VOICE_DEV_PROGRESS',i,'of',len(cases),flush=True)
    need(len(rows)==len(cases),'complete roster')
    report=summarize(rows,['all_public','public_phrases','public_single_words','synthetic_critical','synthetic_silence','synthetic_noise'],['INT8_GREEDY','E2E','RAW'])
    print('VOICE_DEV_RESULT',json.dumps({'summary':report,'shared_encoder_p95_ms':percentile(encoder,95),'cpu_threads':2,'official_same_encoder_and_pcm':True,'existing_int8_raw_decoder_no_gate':True,'public_dev_only':True,'no_transcripts':True,'no_vivo_or_product_claim':True},sort_keys=True),flush=True)
if __name__=='__main__':main()
