"""Private-data-free, previously selected public held-out loader."""
from compare import HERE, os, json, urllib, DataSlice, h, csv, io, zipfile, tarfile, Path, sha, need, tokens, pcm, get
def public_holdout():
    need(os.environ.get("RAW_MOBILE_DEV_PASSED")=="1","only after actual positive DEV gate")
    raw=(HERE/"holdout-corpus.json").read_bytes()
    need(sha(raw)=="47b8545d65f5fd933960e7a6d24144e93885bdd972c26f3eb35f6f365d7473fc","frozen selector drift")
    MAN=json.loads(raw)
    need(set(MAN)=={'speechbrain','mswc'},'only two previously registered public HELD sources')
    # Previously registered disjoint public held-out data, gated by DEV.
    sb=MAN['speechbrain'];cfg=sb['test'];rev=sb['revision']
    need(sb['license']=='CC BY 4.0','public license required')
    official=sb['source'].replace('/datasets/','/api/datasets/')+'/tree/'+rev+'/data?limit=100'
    td=json.load(urllib.request.urlopen(official,timeout=22))
    need(any(x.get('path')=='data/CommonLanguage.zip' and x['lfs']['oid']==sb['archive_sha256'] and x['size']==sb['archive_bytes'] for x in td),'immutable SpeechBrain release drift')
    url=sb['source']+'/resolve/'+rev+'/data/CommonLanguage.zip'
    stream=DataSlice(url,sb['archive_bytes'],56*1024*1024)
    by={x['member_sha256']:x for x in cfg['rows']};seen=set();speakers=set();pre='common_voice_kpd/Russian/'
    need(len(by)==48,'held phrase roster')
    phrases=[]
    with zipfile.ZipFile(stream) as z:
        md=z.read(pre+'test.csv')
        need(sha(md)==cfg['metadata_csv_sha'],'metadata changed')
        rd=csv.reader(io.StringIO(md.decode('utf-16')),delimiter='\t');next(rd)
        for _,sp,name,ref,_,_ in rd:
            path=pre+'test/'+sp+'/'+name;key=h(path)
            if key not in by:continue
            item=by[key];info=z.getinfo(path)
            need(key not in seen and info.header_offset==item['header_offset'] and info.CRC==int(item['zip_crc32'],16) and info.compress_size==item['compressed_bytes'] and info.file_size==item['file_bytes'] and h(' '.join(tokens(ref)))==item['ref_sha256'],'selected evidence mismatch')
            need(bool(sp),'HELD phrase speaker metadata')
            seen.add(key);speakers.add(sp);phrases.append(('public_phrases',ref,pcm(z.read(info))))
    need(seen==set(by) and len(speakers)==cfg['distinct_speakers'],'missing known HELD phrase or roster speakers')
    print('PUBLIC_HELD_PHRASES',len(phrases),'distinct speakers',len(speakers),flush=True)
    dat=MAN['mswc'];cfg=dat['test'];base=dat['source']+'/resolve/'+dat['revision']+'/'
    need(dat['license']=='CC BY 4.0','public license required')
    meta=Path('mswc-split-meta.tar.gz')
    get(base+'data/splits/ru/splits.tar.gz',meta,12162098,'9bde855b5915d288020f55a6895d627d2447ee0f42d2f62f661d58caccf7534c')
    with tarfile.open(meta,'r:gz') as t:
        row=t.extractfile('test.csv')
        need(row is not None,'HELD labels exist');v=row.read()
    need(sha(v)==cfg['metadata_csv_sha'],'split changed')
    rd=csv.reader(io.StringIO(v.decode()));next(rd)
    by={x['member_sha256']:x for x in cfg['rows']};labels={};speakers=set()
    need(len(by)==120,'held single word roster')
    for path,word,valid,speaker,_ in rd:
        key=h(os.path.splitext('_'.join(path.split('/')))[0]+'.opus')
        if key in by:
            need(key not in labels and valid=='True' and h(word)==by[key]['ref_sha256'] and bool(speaker),'label or speaker changed')
            labels[key]=word;speakers.add(speaker)
    need(set(by)==set(labels) and len(speakers)==cfg['distinct_speakers'],'lost HELD labels or roster speakers');meta.unlink()
    local=Path('mswc-held.tgz')
    get(base+cfg['archive'],local,cfg['archive_bytes'],cfg['archive_sha256']);seen=set();words=[]
    with tarfile.open(local,'r|gz') as t:
        for i in t:
            name=h(i.name.removeprefix('./'))
            if name not in by:continue
            need(i.isfile() and name not in seen and 0<i.size<=300000,'unsafe member')
            seen.add(name);f=t.extractfile(i);need(f is not None,'HELD member readable')
            b=pcm(f.read());need(0<len(b)<=2*2*16000,'not a short labelled example')
            words.append(('public_single_words',labels[name],b))
    need(seen==set(by),'missing selected HELD member');local.unlink()
    print('PUBLIC_HELD_SINGLE_WORDS',len(words),'distinct speakers',len(speakers),flush=True)
    return phrases+words
