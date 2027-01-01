"""One predeclared paired test of the documented GigaAM-v4 CTC INT8 against the installed RNNT baseline. Public data only, no APK changes."""
import gc, json, math, os, subprocess, time
from pathlib import Path
import numpy as np
import compare as q
import mobile_raw as m
from holdout_inputs import public_holdout

CTC_URL="https://huggingface.co/ai-babai/gigaam-v4-onnx/resolve/d39e2a200f596315acef7003d246b65a73e9a327/ctc-e2e/"
CTC_PINS={"model.int8.onnx":("0f61ec8ca69517cb68e24531c5000053b80ab84cf7071cc294571edfae493462",300000000),
          "tokens.txt":("c6a37fab667d53c37e66835c90083808daa116c3993c5e93ce518b5a3896de6e",200000)}
NATURAL=("public_single_words","public_phrases")
SAFETY=("empty","false_clip","false_words","neg_missing","neg_extra","critical_missing","critical_extra","semantic_critical_missing","semantic_critical_extra")
FIELDS=("words","S","D","I","semantic_errors","semantic_exact")+SAFETY

def models():
    baseline=Path("current");baseline.mkdir()
    for name,args in q.PINS["current"].items():q.get(q.PINS["current_url"]+name,baseline/name,*args)
    ctc=Path("ctc");ctc.mkdir()
    for name,(expected,limit) in CTC_PINS.items():
        dest=ctc/name
        subprocess.run(["curl","-fsSL","--retry","1","--max-time",str(min(190,q.remaining())),"--max-filesize",str(limit),CTC_URL+name,"-o",str(dest)],check=True,timeout=q.remaining())
        q.need(0<dest.stat().st_size<=limit and q.digest(dest)==expected,"published CTC artifact pin")
    print("CTC_MODEL_INPUTS_PINNED",sum((ctc/n).stat().st_size for n in CTC_PINS),flush=True)
    return baseline,ctc

def recog_ctc(ctc):
    before=m.rss_kib();t=time.perf_counter()
    a=q.sh.OfflineRecognizer.from_nemo_ctc(model=str(ctc/"model.int8.onnx"),tokens=str(ctc/"tokens.txt"),num_threads=2,feature_dim=64,decoding_method="greedy_search")
    return a,{"ms":round(1000*(time.perf_counter()-t),2),"rss_before_kib":before,"rss_active_kib":m.rss_kib()}

def decode(a,p):
    t=time.perf_counter()
    st=a.create_stream();st.accept_waveform(16000,q.asf(p));a.decode_stream(st);r=st.result
    q.need(isinstance(r.text,str),"actual CTC model output")
    return r.text,(time.perf_counter()-t)*1000

def summary(rr,key):
    d={k:sum(r[key][k] for r in rr) for k in FIELDS}
    d["lexical_errors"]=sum(d[k] for k in ("S","D","I"))
    d["WER_pct"]=round(100*d["lexical_errors"]/d["words"],3) if d["words"] else None
    d["p95_ms"]=q.percentile([r[key]["ms"] for r in rr],95)
    return d

def evaluate(cases,baseline,ctc,phase):
    hashes=[q.sha(p) for _,_,p in cases]
    q.need(len(cases)>0 and all(isinstance(p,bytes) for _,_,p in cases),"frozen exact PCM")
    warm=q.q16(np.zeros(16000,dtype="float32"))
    a,b_load=m.recognizer(baseline,baseline)
    m.raw_result(a,warm);b_metrics=[]
    for group,ref,p in cases:
        q.remaining();t,ms=m.raw_result(a,p);d=m.metric(ref,t,group);d["ms"]=ms;b_metrics.append(d)
    del a;gc.collect();b_load["rss_after_release_kib"]=m.rss_kib()
    a,c_load=recog_ctc(ctc)
    decode(a,warm);rows=[]
    for idx,((group,ref,p),base,sha) in enumerate(zip(cases,b_metrics,hashes),1):
        q.remaining();q.need(q.sha(p)==sha,"identical PCM before both arms")
        t,ms=decode(a,p);d=m.metric(ref,t,group);d["ms"]=ms
        rows.append({"group":group,"BASE":base,"CTC":d})
        if idx%48==0:print("CTC_PAIR_PROGRESS",phase,idx,len(cases),flush=True)
    del a;gc.collect();c_load["rss_after_release_kib"]=m.rss_kib()
    rep={}
    for group in sorted({r["group"] for r in rows}):
        rr=[r for r in rows if r["group"]==group]
        rep[group]={k:summary(rr,k) for k in ("BASE","CTC")}
    natural=[r for r in rows if r["group"] in NATURAL]
    q.need(len(natural)>0,"natural speech present")
    b,c=summary(natural,"BASE"),summary(natural,"CTC")
    regress={k:sum(r["CTC"][k]>r["BASE"][k] for r in rows) for k in SAFETY}
    no_group_regression=all(rep[g]["CTC"]["semantic_errors"]<=rep[g]["BASE"]["semantic_errors"] and rep[g]["CTC"]["lexical_errors"]<=rep[g]["BASE"]["lexical_errors"] for g in NATURAL if g in rep)
    no_synthetic_regression=all(rep[g]["CTC"]["semantic_errors"]<=rep[g]["BASE"]["semantic_errors"] for g in rep if g.startswith("synthetic_"))
    gain=b["semantic_errors"]-c["semantic_errors"]
    min_gain=max(3,math.ceil(b["semantic_errors"]*0.10))
    latency=c["p95_ms"]<=max(350,1.30*b["p95_ms"])
    gate=gain>=min_gain and c["lexical_errors"]<b["lexical_errors"] and no_group_regression and no_synthetic_regression and not any(regress.values()) and latency
    report={"phase":phase,"rows":len(rows),"natural":{"BASE":b,"CTC":c},"group":rep,"semantic_gain":gain,"required_gain":min_gain,"paired_safety_regressions":regress,"no_group_regression":no_group_regression,"no_synthetic_regression":no_synthetic_regression,"latency_gate":latency,"base_load":b_load,"ctc_load":c_load,"gate":gate,"one_recognizer_at_a_time":True,"CTC_native_confidence_not_matching_RNNT":True}
    print("CTC_PAIR_RESULT",json.dumps(report,ensure_ascii=False,sort_keys=True),flush=True)
    return gate

def main():
    q.need(m.metric("восемь","8","public_single_words")["semantic_errors"]==0,"separate semantic number comparison")
    dev=q.public_dev()+q.generated()
    q.need(len(dev)==88,"previous frozen development corpus")
    dev+=m.synthetic_short()
    baseline,ctc=models()
    if not evaluate(dev,baseline,ctc,"DEV"):
        print("CTC_PAIR_DEV_REJECT_NO_APP_SWITCH",flush=True);return
    os.environ["RAW_MOBILE_DEV_PASSED"]="1"
    held=public_holdout()
    q.need(len(held)==168,"frozen distinct heldout")
    held += [v for v in dev if v[0].startswith("synthetic_")]
    if evaluate(held,baseline,ctc,"HELD"):
        print("CTC_PAIR_HELD_PASS_REQUIRES_ANDROID_INTEGRATION_AND_MIC_PROOF",flush=True)
    else:
        print("CTC_PAIR_HELD_REJECT_NO_APP_SWITCH",flush=True)
if __name__=="__main__":main()
