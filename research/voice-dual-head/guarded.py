#!/usr/bin/env python3
"""Frozen short-segment routing experiment for the existing quantized encoder.
No application changes, no model distribution or user speech. Holdout opens once only if DEV passes.
"""
import atexit, base64, gc, json, math, os, re, subprocess, sys, time
from pathlib import Path
import numpy as np
import onnx
import onnxruntime as ort
import torch
import compare as q

CAP_SAMPLES=32000 # predeclared two-second cap, before any RAW mobile inference
BASE_ROSTER='5ea9b21c5631fbd510aa54a4b0d5fa83defc0eb7a72ccd07acdf21c2031ec7f7'
def use_raw(pcm):
    return 0<len(pcm)<=2*CAP_SAMPLES and len(pcm)%2==0
def check(x,m):q.need(x,m)

def rss_kib():
    for line in Path('/proc/self/status').read_text().splitlines():
        if line.startswith('VmRSS:'):return int(line.split()[1])
    return None

class DecoderWrapper(torch.nn.Module):
    # Same sherpa conversion contract as the pinned upstream E2E exporter.
    def __init__(self,head):
        super().__init__();self.head=head
    def forward(self,x,unused_x_len,h,c):
        emb=self.head.decoder.embed(x)
        g,(h,c)=self.head.decoder.lstm(emb.transpose(0,1),(h,c))
        return g.permute(1,2,0),unused_x_len+1,h,c

def export_raw():
    import importlib.util
    current=Path('current');official=Path('official');raw=Path('raw-head')
    for p in (current,official,raw):p.mkdir()
    for name,meta in q.PINS['current'].items():q.get(q.PINS['current_url']+name,current/name,*meta)
    for name,meta in q.PINS['official'].items():
        n,h,*g=meta;q.get(q.PINS['official_url']+name,official/name,n,h,bool(g and g[0]))
    check((official/'LICENSE').stat().st_size==1061 and (current/'LICENSE').stat().st_size==1061,'MIT license pins')
    os.environ['HF_HUB_OFFLINE']='1';os.environ['TRANSFORMERS_OFFLINE']='1'
    torch.set_num_threads(2);torch.set_num_interop_threads(1)
    spec=importlib.util.spec_from_file_location('verified_gigaam_v4',official/'modeling_gigaam.py')
    check(spec is not None and spec.loader is not None,'reference source loader')
    mod=importlib.util.module_from_spec(spec);sys.modules[spec.name]=mod;spec.loader.exec_module(mod)
    o=mod.GigaAMModel.from_pretrained(str(official.resolve()),local_files_only=True,device='cpu',fp16_encoder=False,torch_dtype=torch.float32).eval()
    model=o.model
    check(set(model.heads.keys())=={'e2e','raw'} and set(model.decodings.keys())=={'e2e','raw'},'exact official dual RNNT heads')
    check(next(model.parameters()).device.type=='cpu','CPU reference')
    head=model.heads['raw']
    check(head.decoder.embed.num_embeddings==1025 and head.decoder.lstm.num_layers==1 and head.decoder.pred_hidden==320 and head.joint.enc_hidden==768,'checkpoint head geometry')
    sp=model.decodings['raw'].tokenizer.model
    check(sp.vocab_size()==1024 and sp.vocab_size()+1==head.decoder.embed.num_embeddings,'RAW vocabulary geometry')
    tok=[sp.id_to_piece(i) for i in range(sp.vocab_size())]+['<blk>']
    check(len(tok)==1025 and len(set(tok))==1025 and all('\n' not in t and '\r' not in t for t in tok),'exact token roster')
    (raw/'tokens.txt').write_text(''.join(f'{v} {i}\n' for i,v in enumerate(tok)),encoding='utf-8')
    existing=[]
    for n in ('decoder.onnx','joiner.onnx'):
        g=onnx.load(current/n)
        existing.append((g,[x.name for x in g.graph.input],[x.name for x in g.graph.output]))
    d,di,do=existing[0];j,ji,jo=existing[1]
    check(di==['x','unused_x_len.1','h.1','c.1'] and do==['dec','unused_x_len','h','c'] and ji==['enc','dec'] and jo==['joint'],'existing mobile tensor contract')
    opset=lambda g:next(x.version for x in g.opset_import if x.domain=='')
    label,h,c=head.decoder.input_example(batch_size=1)
    label=label.to(torch.int32);label_len=torch.zeros(1,dtype=torch.int32)
    start=time.perf_counter()
    torch.onnx.export(DecoderWrapper(head).eval(),(label,label_len,h,c),str(raw/'decoder.onnx'),
        input_names=di,output_names=do,opset_version=opset(d),dynamic_axes={},dynamo=False)
    torch.onnx.export(head.joint.eval(),head.joint.input_example(),str(raw/'joiner.onnx'),
        input_names=ji,output_names=jo,opset_version=opset(j),dynamic_axes=head.joint.dynamic_axes(),dynamo=False)
    opt=ort.SessionOptions();opt.intra_op_num_threads=2;opt.inter_op_num_threads=1
    for name,old,ins,outs in (('decoder.onnx',d,di,do),('joiner.onnx',j,ji,jo)):
        path=raw/name;g=onnx.load(path);onnx.checker.check_model(g)
        check([x.name for x in g.graph.input]==ins and [x.name for x in g.graph.output]==outs and opset(g)==opset(old),'same names and opset')
        a=ort.InferenceSession(str(current/name),opt,providers=['CPUExecutionProvider'])
        b=ort.InferenceSession(str(path),opt,providers=['CPUExecutionProvider'])
        def compatible(x,y):
            return x.name==y.name and x.type==y.type and len(x.shape)==len(y.shape) and all(aa==bb if isinstance(aa,int) and isinstance(bb,int) else not(isinstance(aa,int) ^ isinstance(bb,int)) for aa,bb in zip(x.shape,y.shape))
        for left,right in ((a.get_inputs(),b.get_inputs()),(a.get_outputs(),b.get_outputs())):
            check(len(left)==len(right) and all(compatible(x,y) for x,y in zip(left,right)),'same mobile tensor ranks, dtypes and fixed/dynamic axes')
        del a,b,g
    check(q.digest(current/'encoder.int8.onnx')==q.PINS['current']['encoder.int8.onnx'][1],'one unchanged quantized encoder')
    info={'shared_encoder_sha256':q.digest(current/'encoder.int8.onnx'),'decoder_sha256':q.digest(raw/'decoder.onnx'),'joiner_sha256':q.digest(raw/'joiner.onnx'),'tokens_sha256':q.digest(raw/'tokens.txt'),'head_file_bytes':sum(x.stat().st_size for x in raw.iterdir()),'encoder_copied':False,'export_ms':round(1000*(time.perf_counter()-start)),'mobile_contract_verified':True}
    del model,head,o,d,j,existing,sp,label,h,c
    gc.collect()
    print('RAW_MOBILE_EXPORT_COMPATIBILITY',json.dumps(info,sort_keys=True),flush=True)
    return current,raw

def recognizer(current,head_dir):
    start=time.perf_counter();before=rss_kib()
    a=q.sh.OfflineRecognizer.from_transducer(encoder=str(current/'encoder.int8.onnx'),decoder=str(head_dir/'decoder.onnx'),joiner=str(head_dir/'joiner.onnx'),tokens=str(head_dir/'tokens.txt'),model_type='nemo_transducer',num_threads=2,feature_dim=64,decoding_method='greedy_search',blank_penalty=0.0)
    return a,{'ms':round(1000*(time.perf_counter()-start),2),'rss_before_kib':before,'rss_active_kib':rss_kib()}
_CONF=None
def confidence(text,tokens,lp):
    global _CONF
    if _CONF is None:
        _CONF=subprocess.Popen(['java','-cp',os.environ['STUDY_CONFIDENCE_CP'],'pro.veor.phantom.keyboard.MobileConfidenceProbe'],stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True,bufsize=1)
        def close_conf():
            if _CONF and _CONF.poll() is None:
                _CONF.stdin.close()
                try:_CONF.wait(timeout=3)
                except subprocess.TimeoutExpired:_CONF.kill();_CONF.wait()
        atexit.register(close_conf)
    enc=lambda v:base64.b64encode(v.encode('utf-8')).decode('ascii')
    line='\t'.join([enc(text),str(len(tokens)),*[enc(t) for t in tokens],*[repr(float(v)) for v in lp]])
    _CONF.stdin.write(line+'\n');_CONF.stdin.flush();out=_CONF.stdout.readline().strip()
    check(out in ('0','1'),'unchanged public confidence gate exact transport')
    return out=='1'
def raw_result(a,pcm):
    t=time.perf_counter()
    st=a.create_stream();st.accept_waveform(16000,q.asf(pcm));a.decode_stream(st);r=st.result
    check(isinstance(r.text,str),'actual recognizer output')
    lp=list(r.ys_log_probs);tok=list(r.tokens)
    check(len(lp)==len(tok) and all(math.isfinite(x) and x<=.00001 for x in lp),'same native confidence transport contract')
    ms=(time.perf_counter()-t)*1000
    text='' if confidence(r.text,tok,lp) else r.text
    return text,(time.perf_counter()-t)*1000

NUM={'ноль':'num0','один':'num1','одна':'num1','два':'num2','две':'num2','три':'num3','четыре':'num4','пять':'num5','шесть':'num6','семь':'num7','восемь':'num8','девять':'num9','десять':'num10','одиннадцать':'num11','двенадцать':'num12','тринадцать':'num13','четырнадцать':'num14','пятнадцать':'num15','шестнадцать':'num16','семнадцать':'num17','восемнадцать':'num18','девятнадцать':'num19','двадцать':'num20'}
NUM.update({str(i):'num'+str(i) for i in range(21)})
def semantic_tokens(s,group):
    v=q.semantic(s)
    if group=='public_single_words' or group=='synthetic_short':
        if len(v)==1:return [NUM.get(v[0],v[0])]
    return v
def metric(ref,hyp,group):
    d=q.score(ref,hyp,group.startswith('synthetic_'))
    ref0=semantic_tokens(ref,group);hyp0=semantic_tokens(hyp,group)
    a=q.aligned(ref0,hyp0)
    check(all(op in ('ok','S','D','I') for _,_,op in a),'valid semantic alignment')
    critical=lambda x:x in q.NEG or x in {'github','codex','android','python','version128','version129'} or x.startswith('num') or x.isdigit() or (group=='synthetic_short' and x in {'сброс','заброс','запрос'})
    d['semantic_errors']=sum(op!='ok' for _,_,op in a)
    d['semantic_exact']=ref0==hyp0
    d['semantic_critical_missing']=sum(critical(r) and r!=h for r,h,_ in a)
    d['semantic_critical_extra']=sum(critical(h) and r!=h for r,h,_ in a)
    return d

def synthetic_short():
    texts=('сброс','заброс','запрос','не','нет','да','восемь','девять','кодекс','гитхаб')
    out=[]
    for i,t in enumerate(texts):
        p=Path('short-'+str(i)+'.wav')
        q.subprocess.run([os.environ['STUDY_ESPEAK'],'-v','ru','-s','150','-w',str(p),t],check=True,timeout=min(15,q.remaining()),stdout=q.subprocess.DEVNULL,stderr=q.subprocess.DEVNULL)
        v=q.pcm(p.read_bytes());p.unlink();out.append(('synthetic_short',t,v))
    return out

# No access to reference labels, groups or prior recognition errors in routing.
_CHOICE=None
def choose(base,second):
    global _CHOICE
    if _CHOICE is None:
        _CHOICE=subprocess.Popen(['java','-cp',os.environ['STUDY_CONFIDENCE_CP'],
            'pro.veor.phantom.keyboard.ShortChoiceProbe'],stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True,bufsize=1)
        def done():
            if _CHOICE.poll() is None:
                _CHOICE.stdin.close()
                try:_CHOICE.wait(timeout=3)
                except subprocess.TimeoutExpired:_CHOICE.kill();_CHOICE.wait()
        atexit.register(done)
    enc=lambda s:base64.b64encode(s.encode('utf-8')).decode('ascii')
    _CHOICE.stdin.write(enc(base)+'\t'+enc(second)+'\n');_CHOICE.stdin.flush()
    reply=_CHOICE.stdout.readline()
    check(reply.startswith('=') and reply.endswith('\n'),'exact Java choice transport')
    return base64.b64decode(reply[1:-1],validate=True).decode('utf-8')

def stresses(dev):
    rows=[]
    for group,ref,p in dev:
        if group!='public_phrases':continue
        samples=q.asf(p).copy()
        n=len(samples)
        # Attenuate syllables at edges and introduce a pause at the quietest interior frame.
        w=min(2880,n//4)
        samples[:w]*=.15;samples[-w:]*=.15
        rows.append(('quiet_edges',ref,q.q16(samples)))
        audio=q.asf(p)
        k=min(range(n//3,2*n//3,160),key=lambda j:float(np.mean(np.abs(audio[j:j+160]))))+80
        rows.append(('pause',ref,p[:2*k]+bytes(16000)+p[2*k:]))
    return rows

def evaluate(cases,current,raw,mode):
    roster=[q.sha(p) for _,_,p in cases]
    a,old_load=recognizer(current,current)
    warm=q.q16(np.zeros(16000,dtype='float32'));raw_result(a,warm);old=[]
    for i,(g,r,p) in enumerate(cases,1):
        q.remaining();t,ms=raw_result(a,p);m=metric(r,t,g);m['ms']=ms;old.append((m,t))
    del a;gc.collect();old_load['rss_after_release_kib']=rss_kib()
    # Sequential: no two full recognizers resident. Long inputs retain the exact baseline result.
    a,new_load=recognizer(current,raw);raw_result(a,warm);rows=[]
    for i,((g,r,p),(base,bt),digest) in enumerate(zip(cases,old,roster),1):
        q.remaining();check(q.sha(p)==digest,'identical before/after PCM')
        short=use_raw(p)
        if short:
            # Preserve the identical scoring set and measure the gating cost even when skipped.
            began=time.perf_counter()
            command="?\t"+base64.b64encode(bt.encode('utf-8')).decode('ascii')+"\t"+str(len(p)//2)+"\n"
            _CHOICE.stdin.write(command); _CHOICE.stdin.flush()
            allowed=_CHOICE.stdout.readline().strip()
            check(allowed in ('0','1'),'eligibility protocol')
            if allowed=='1':
                t,_=raw_result(a,p)
                t=choose(bt,t)
            else:
                t=bt
            ms=(time.perf_counter()-began)*1000
            new=metric(r,t,g);new['ms']=ms+base['ms']
        else:new=base.copy()
        rows.append({'group':g,'seconds':len(p)/32000,'eligible':short,'BASE':base,'ROUTE':new})
        if i%48==0:print('RAW_MOBILE_PROGRESS',mode,i,'of',len(cases),flush=True)
    del a;gc.collect();new_load['rss_after_release_kib']=rss_kib()
    # Measure sequential return to current baseline separately, not two resident models.
    a,return_load=recognizer(current,current);del a;gc.collect();return_load['rss_after_release_kib']=rss_kib()
    check(all(r['BASE']==r['ROUTE'] for r in rows if not r['eligible']),'long route exact baseline')
    groups=['public_single_words','public_phrases','synthetic_critical','synthetic_short','synthetic_silence','synthetic_noise','quiet_edges','pause']
    fields=['words','S','D','I','empty','false_clip','false_words','neg_missing','neg_extra','critical_missing','critical_extra','semantic_errors','semantic_exact','semantic_critical_missing','semantic_critical_extra']
    rep={}
    for gr in groups:
        for label,rr in ((gr,[x for x in rows if x['group']==gr]),(gr+'_eligible',[x for x in rows if x['group']==gr and x['eligible']])):
            if not rr:continue
            val={}
            for arm in ('BASE','ROUTE'):
                s={k:sum(x[arm][k] for x in rr) for k in fields}
                s['clips']=len(rr);s['lexical_errors']=s['S']+s['D']+s['I']
                s['WER_pct']=round(100*s['lexical_errors']/s['words'],3) if s['words'] else None
                s['p95_ms']=q.percentile([x[arm]['ms'] for x in rr],95)
                val[arm]=s
            rep[label]=val
    safety=('semantic_critical_missing','semantic_critical_extra','critical_missing','critical_extra','neg_missing','neg_extra')
    reg=sum(any(x['ROUTE'][k]>x['BASE'][k] for k in safety) for x in rows)
    check(all(x['BASE']==x['ROUTE'] for x in rows if not x['eligible']),'unchanged long clips')
    for key in ('quiet_edges','pause'):
        if key in rep:
            print('ACOUSTIC_STRESS',mode,key,json.dumps(rep[key],sort_keys=True),flush=True)
    lost=sum(x['ROUTE']['empty']>x['BASE']['empty'] for x in rows)
    fabricated=sum(x['ROUTE']['false_clip']>x['BASE']['false_clip'] or x['ROUTE']['false_words']>x['BASE']['false_words'] for x in rows)
    short=[x for x in rows if x['eligible']]
    latency=(q.percentile([x['BASE']['ms'] for x in short],95),q.percentile([x['ROUTE']['ms'] for x in short],95))
    w=rep['public_single_words'];b=w['BASE'];r=w['ROUTE']
    lex=b['lexical_errors']-r['lexical_errors'];sem=b['semantic_errors']-r['semantic_errors']
    phrase=rep['public_phrases'];phrase_ok=phrase['ROUTE']['lexical_errors']<=phrase['BASE']['lexical_errors'] and phrase['ROUTE']['semantic_errors']<=phrase['BASE']['semantic_errors']
    print('GUARDED_DEV_METRICS',mode,'words',b['WER_pct'],r['WER_pct'],'gains',lex,sem,'losses',reg,lost,fabricated,'timing',latency,'phrases',phrase_ok,flush=True)
    no_stress_loss=all(sum(x['ROUTE'][k] for x in rows if x['group']==g)<=sum(x['BASE'][k] for x in rows if x['group']==g)
        for k in ('semantic_errors','D') for g in ('quiet_edges','pause','public_phrases','public_single_words'))
    print('FRAGMENT_CHECK',mode,'stress',no_stress_loss,'no_extra_deletions',flush=True)
    pass0=(no_stress_loss and lex>=max(4,math.ceil(.1*b['lexical_errors'])) and sem>=max(2,math.ceil(.1*b['semantic_errors'])) and phrase_ok and reg==0 and lost==0 and fabricated==0 and latency[1]<=max(150,1.25*latency[0]))
    ms={'base_load':old_load,'raw_load':new_load,'return_base_load':return_load}
    print('RAW_MOBILE_ROUTE_RESULT',json.dumps({'phase':mode,'rows':len(rows),'eligible':len(short),'same_exact_long_results':True,'one_recognizer_at_a_time':True,'critical_regressions':reg,'additional_empty':lost,'additional_false_non_speech':fabricated,'short_lexical_gain':lex,'short_semantic_gain':sem,'short_phrase_no_regression':phrase_ok,'short_p95_ms':latency,'cold_sequential_loads':ms,'dev_or_held_gate_pass':pass0,'groups':rep},sort_keys=True),flush=True)
    return pass0
# Public holdout loader appended from the exact previous DEV loader,
# with only explicitly approved held-out public selectors substituted.
from holdout_inputs import public_holdout
def main():
    check(use_raw(b'\0\0'*32000) and not use_raw(b'\0\0'*32001),'frozen short boundary')
    check(metric('восемь','8','public_single_words')['semantic_errors']==0,'number normalization distinct from literal score')
    dev=q.public_dev()+q.generated()
    check(len(dev)==88,'frozen previous DEV roster')
    roster=q.sha(b''.join(bytes.fromhex(q.sha(p)) for _,_,p in dev))
    print('RAW_MOBILE_PREVIOUS_ROSTER_MATCH',roster==BASE_ROSTER,'current',roster,flush=True)
    # Natural inputs use the exact same public pinned release and decoder. If the TTS
    # runner differs, generated PCM may differ; current paired arms still share exact bytes.
    check(roster==BASE_ROSTER,'exact paired development corpus')
    for token in ('не','я','ни','3','1.28','пять','сто','обе','Windows','кодекс','за дом','ГИТ','не знаю',''):
        check(choose('весна',token)=='весна' and choose(token,'весна')==token,'protected')
    dev+=synthetic_short()+stresses(dev)
    current,raw=export_raw()
    if not evaluate(dev,current,raw,'DEV'):
        raise RuntimeError('RAW_MOBILE_HOLDOUT_NOT_OPENED_DEV_REJECT')
    os.environ["RAW_MOBILE_DEV_PASSED"]="1"
    hold=public_holdout()
    check(len(hold)==168,'frozen separate public heldout')
    # Reuse the same generated noise/critical subset to keep guards identical.
    if evaluate(hold+[x for x in dev if x[0].startswith('synthetic_')],current,raw,'HELD'):
        print('RAW_MOBILE_HELD_GATE_PASS_NO_APP_SWITCH_WITHOUT_ANDROID_OWNERSHIP_AND_SIGNED_VERIFICATION',flush=True)
    else:raise RuntimeError('RAW_MOBILE_HELD_GATE_REJECT_NO_APP_SWITCH')
if __name__=='__main__':main()
