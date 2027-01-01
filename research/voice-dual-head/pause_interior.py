"""A single fixed pre-decoding policy. Paired aggregate-only reporting."""
import json,os,struct,subprocess
from pathlib import Path
import numpy as np
from signal_context import (q,check,recognizer,metric,raw_result,synthetic_short,stresses,BASE_ROSTER)

def cohort(cases):
    control=synthetic_short()
    more=stresses(cases)
    rng=np.random.default_rng(11638)
    for group,ref,p in cases:
        if group not in ('public_phrases','synthetic_critical'):continue
        samples=q.asf(p)
        n=len(samples)
        # Reuse the registered pause location. Vary duration and noise,
        # without interpreting silence or the reference as a cut instruction.
        k=min(range(n//3,2*n//3,160),key=lambda j:float(np.mean(np.abs(samples[j:j+160]))))+80
        for dur,level in ((1150,7),(1800,26)):
            gap=np.rint(rng.normal(0,level,16*dur)).astype('<i2').tobytes()
            g=('synthetic_' if group.startswith('synthetic_') else '')+'pause_'+str(dur)
            more.append((g,ref,p[:2*k]+gap+p[2*k:]))
            # Real inserted pauses and generated critical controls at both longer durations.
            more.append((g+'_digital',ref,p[:2*k]+bytes(len(gap))+p[2*k:]))
    return cases+control+more

def adapt(proc,p):
    proc.stdin.write(struct.pack('>I',len(p))+p)
    proc.stdin.flush()
    n,elapsed=struct.unpack('>Iq',proc.stdout.read(12))
    check(0<n<=len(p) and n%2==0 and elapsed>=0,'bounded PCM response')
    b=proc.stdout.read(n)
    check(len(b)==n and (n<len(p) or b==p),'valid audio result')
    return b,elapsed/1e6

def run(stage,cases,engine,proc):
    guard=['neg_missing','neg_extra','critical_missing','critical_extra',
        'semantic_critical_missing','semantic_critical_extra','empty','false_clip','false_words']
    report={}
    lat=[];wall=[[],[]];unsafe=0;unchanged=0
    for g,ref,p in cases:
        q.remaining()
        old=q.sha(p)
        b,cost=adapt(proc,p)
        lat.append(cost)
        if b!=p:
            check((len(p)-len(b))%2560==0,'frame alignment')
            source=np.frombuffer(p,dtype='<i2')
            after=np.frombuffer(b,dtype='<i2')
            check(np.array_equal(source[source!=0],after[after!=0]),'loss of a nonzero sample')
            check(np.array_equal(np.flatnonzero(source)%1280,np.flatnonzero(after)%1280),'phase drift')
        check(old==q.sha(p),'intact original')
        text,t0=raw_result(engine,p)
        if b==p:
            cand,t1=text,t0
            unchanged+=1
        else:
            cand,t1=raw_result(engine,b)
        wall[0].append(t0);wall[1].append(t1+cost)
        m,r=metric(ref,text,g),metric(ref,cand,g)
        # Reject any change in the semantic sequence of protected tokens, even
        # if a substitution would preserve the aggregate critical error count.
        def protected(x):
            return [w for w in q.semantic(x) if w in q.NEG or w.isdigit() or
                    w.startswith(('num','version','нул','одн','оди','первы','втор','трет','дву','две','два','три','трё','четыр','пят','шест','сем','вос','девят','десят','двадц','тридц','сорок','полт','ста','сто','сот','тысяч','милли')) or not all('а'<=ch<='я' or ch=='ё' for ch in w)]
        conflict=(any(r[k]>m[k] for k in guard) or protected(text)!=protected(cand)
                  or (g.startswith('synthetic_') and q.semantic(text)!=q.semantic(cand)))
        unsafe+=int(conflict)
        d=report.setdefault(g,{'n':0,'modified':0,'words':0,'regressions':0,'unsafe':0,
                               'base':[0]*5,'test':[0]*5})
        d['n']+=1;d['words']+=m['words'];d['modified']+=int(b!=p);d['unsafe']+=int(conflict)
        for key,row in [('base',m),('test',r)]:
            v=[row['S']+row['I']+row['D'],row['semantic_errors'],row['D'],row['I'],row['S']]
            for i,num in enumerate(v):d[key][i]+=num
        d['regressions']+=int(r['semantic_errors']>m['semantic_errors'] or
                              r['S']+r['I']+r['D']>m['S']+m['I']+m['D'])
    for group,d in sorted(report.items()):
        print('PAUSE_GROUP',stage,group,json.dumps(d,sort_keys=True),flush=True)
    if stage=='DEV':
        # Developer traces 53186468862 and 53187753923 on two hosted CPUs.
        # Scores for each arm are always paired within this runner and session.
        check(report['public_single_words']['base']==[34,27,2,6,26] and
              report['pause']['base'] in ([7,7,1,3,3],[8,8,1,3,4]) and
              report['public_phrases']['base']==[3,3,0,0,3],
              'development recognizer baseline changed')
    benefit=[sum(d['base'][i]-d['test'][i] for g,d in report.items()
                 if g.startswith('pause')) for i in range(4)]
    stable=all(d['test'][i]<=d['base'][i] for d in report.values() for i in range(4))
    p95=[q.percentile(x,95) for x in (*wall,lat)]
    worse=sum(d['regressions'] for d in report.values())
    passed=(unsafe==0 and stable and worse==0 and min(benefit[:2])>=3 and
            benefit[2]>=1 and p95[1]<=1.2*p95[0] and p95[2]<=10)
    print('PAUSE_DECISION',stage,passed,'changes',len(cases)-unchanged,'lex_sem_del_ins_gain',
          benefit,'regressed',worse,'unsafe',unsafe,'p95_ms',p95,flush=True)
    return passed

def main():
    current=Path('current');current.mkdir()
    for name,meta in q.PINS['current'].items():q.get(q.PINS['current_url']+name,current/name,*meta)
    dev=q.public_dev()+q.generated()
    check(len(dev)==88 and q.sha(b''.join(bytes.fromhex(q.sha(p)) for _,_,p in dev))==BASE_ROSTER,'same roster')
    engine,_=recognizer(current,current)
    raw_result(engine,bytes(32000))
    with subprocess.Popen(['java','-cp',os.environ['STUDY_CONFIDENCE_CP'],
                            'pro.veor.phantom.keyboard.QuietProbe'],
                           stdin=subprocess.PIPE,stdout=subprocess.PIPE) as proc:
        try:
            if not run('DEV',cohort(dev),engine,proc):
                print('REJECT_PAUSE_DEV_NO_HOLDOUT_NO_SWITCH',flush=True)
                return
            os.environ['PAUSE_DEV_PASSED']='1'
            from holdout_inputs import public_holdout
            hold=public_holdout()
            check(len(hold)==168,'complete disjoint cohort')
            if not run('HELD',cohort(hold+q.generated()),engine,proc):
                print('REJECT_PAUSE_HELD_NO_SWITCH',flush=True)
                return
            print('PAUSE_CANDIDATE_ONLY_NO_RELEASE_OR_PRODUCT_SWITCH',flush=True)
        finally:
            proc.stdin.write(struct.pack('>i',-1));proc.stdin.flush()
            check(proc.wait(timeout=4)==0,'clean shutdown')
if __name__=='__main__':main()
