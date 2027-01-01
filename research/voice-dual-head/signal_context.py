#!/usr/bin/env python3
"""One-pass acoustic context on the installed recognizer, with a frozen development selection rule.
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


# Compare a fixed set of one-pass policies. No word lists or reference information in audio().
# Silence and low-energy edges are never trimmed. Onset context is part of the measured latency.
def audio(p,mode):
    if not use_raw(p):return p
    lead,tail=mode
    return bytes(2*lead)+p+bytes(2*tail)
def measure(cases,engine,mode):
    results=[]
    for group,reference,p in cases:
        q.remaining()
        t=time.perf_counter()
        x=audio(p,mode)
        text,ms=raw_result(engine,x)
        took=(time.perf_counter()-t)*1000
        m=metric(reference,text,group)
        results.append((group,m,took,q.sha(p),q.h(text),use_raw(p)))
    return results
def verdict(stage,mode,baseline,new):
    guard=['neg_missing','neg_extra','critical_missing','critical_extra','semantic_critical_missing','semantic_critical_extra','empty','false_clip','false_words']
    regress={k:0 for k in guard}
    report={}
    for (g,b,t,h,orig,short),(g2,r,v,h2,hyp,_) in zip(baseline,new,strict=True):
        check((h,g)==(h2,g2),'same clip')
        if not short:check(orig==hyp,'unchanged long inputs')
        for k in guard:regress[k]+=int(r[k]>b[k])
        totals=report.setdefault(g,{'n':0,'before':[0]*4,'new':[0]*4})
        totals['n']+=1
        for side,data in [('before',b),('new',r)]:
            for i,num in enumerate([data['S']+data['D']+data['I'],data['semantic_errors'],data['D'],data['I']]):
                totals[side][i]+=num
    latency=[q.percentile([r[2] for r in results if r[5]],95) for results in (baseline,new)]
    w=report['public_single_words']
    b,r=w['before'],w['new']
    stable=all(all(v['new'][i]<=v['before'][i] for i in range(4)) for g,v in report.items() if g not in ('public_single_words',))
    gain=[b[i]-r[i] for i in range(2)]
    passed=(gain[0]>=max(4,math.ceil(b[0]*.1)) and gain[1]>=max(2,math.ceil(b[1]*.1))
        and r[2]<=b[2] and stable and not any(regress.values()) and latency[1]<=max(150,1.25*latency[0]))
    print('SIGNAL_RESULT',stage,mode,passed,'gains',gain,'p95',latency,'unsafe',sum(regress.values()),
          'short',b,r,'speech',report['public_phrases'],'stable',stable,flush=True)
    print('PAIRED_BREAKDOWN',json.dumps([report,regress],sort_keys=True),flush=True)
    return passed
def main():
    current=Path('current');current.mkdir()
    for name,meta in q.PINS['current'].items():q.get(q.PINS['current_url']+name,current/name,*meta)
    dev=q.public_dev()+q.generated()
    check(len(dev)==88 and q.sha(b''.join(bytes.fromhex(q.sha(p)) for _,_,p in dev))==BASE_ROSTER,'same development audio')
    dev+=synthetic_short()+stresses(dev)
    engine,_=recognizer(current,current)
    raw_result(engine,bytes(32000))
    base=measure(dev,engine,(0,0))
    check(sum(v[1]['D']+v[1]['I']+v[1]['S'] for v in base if v[0]=='public_single_words')==34,'baseline')
    chosen=None
    for mode in [(0,2560),(1280,2560),(3200,4800),(6400,6400)]:
        ok=verdict('DEV',mode,base,measure(dev,engine,mode))
        if chosen is None and ok:chosen=mode
    check(chosen is not None,'NO_SIGNAL_POLICY_PASSED_DEV_NO_HOLDOUT')
    os.environ['RAW_MOBILE_DEV_PASSED']='1'
    from holdout_inputs import public_holdout
    hold=public_holdout()
    check(len(hold)==168,'frozen held cohort')
    held=hold+stresses(hold)+[x for x in dev if x[0].startswith('synthetic_')]
    check(verdict('HELD',chosen,measure(held,engine,(0,0)),measure(held,engine,chosen)),'HELD_SIGNAL_POLICY_REJECTED')
if __name__=='__main__':main()
