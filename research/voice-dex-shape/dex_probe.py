import hashlib,io,os,re,struct,subprocess,zipfile
from pathlib import Path
assert os.environ["GITHUB_REPOSITORY"]=="georg1995105-hash/PhantomKeyboard" and os.environ["RUNNER_ENVIRONMENT"]=="github-hosted"
assert os.environ["GITHUB_RUN_ATTEMPT"]=="1"
work=Path(os.environ["RUNNER_TEMP"])/"owned-qa31-dex";work.mkdir()
P="repos/georg1995105-hash/PhantomKeyboard"
def digest(x):return hashlib.sha256(x).hexdigest()
roots=set();public=set();jars=[]
for aid,name,archive_hash,jar_hash in [(18426158051,"voice-delivery.jar","90adac2da9206ee31e340f8c7cd65ba6ee1041d0f6f0c1494966e43e93f1fe47","72f40ef83880efea97ed0353a873c6645bc7b9de55c6f8bfcec1dfcc7c18684f"),(18427889011,"contextual-corrections.jar","b4bdb8940611a7dc96b849b0ec12e0e9e83a77b9fe29d86d2f78e6b3dcb247e8","c0ba3feebd6421b0fcd7e177c015a5fd4de1f8d333e0a15d725c705ee69f66b7")]:
 raw=subprocess.check_output(["gh","api","--method","GET",P+"/actions/artifacts/"+str(aid)+"/zip"],timeout=30)
 assert digest(raw)==archive_hash
 with zipfile.ZipFile(io.BytesIO(raw)) as z:
  b=z.read(name);assert digest(b)==jar_hash
 p=work/name;p.write_bytes(b);jars.append(p)
 with zipfile.ZipFile(io.BytesIO(b)) as z:
  for n in z.namelist():
   if n.endswith(".class"):
    assert n.startswith("pro/veor/phantom/keyboard/")
    public.add("L"+n.removesuffix(".class")+";");roots.add("L"+n.split("$")[0].removesuffix(".class"))
r8=work/"r8.jar"
subprocess.run(["curl","-fsSL","--retry","1","--max-time","45","https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.10.21/r8-8.10.21.jar","-o",str(r8)],check=True,timeout=60)
assert digest(r8.read_bytes())=="bbdf3f6431af895d72a5f4bed6fbdde2b43241ec98b36992c554ce4a6dd7892b"
android=Path(os.environ["ANDROID_HOME"])/"platforms/android-35/android.jar";assert android.is_file()
out=work/"out";out.mkdir()
subprocess.run(["java","-Xmx768m","-cp",str(r8),"com.android.tools.r8.D8","--release","--min-api","32","--lib",str(android),"--output",str(out),*[str(p) for p in jars]],check=True,timeout=90)
d=(out/"classes.dex").read_bytes()
U=lambda q:struct.unpack_from("<I",d,q)[0]
_,to=struct.unpack_from("<II",d,64);nc,co=struct.unpack_from("<II",d,96);_,so=struct.unpack_from("<II",d,56)
classes={}
for j in range(nc):
 q0=co+j*32;x=U(q0);i=U(to+4*x);q=U(so+i*4)
 while d[q]&128:q+=1
 q+=1;name=d[q:d.index(0,q)].decode("utf-8","replace");classes[name]=U(q0+4)
assert public<=classes.keys()
synthetic=lambda n:any(re.fullmatch(re.escape(root)+r"(?:\$[A-Za-z0-9_]+)*\$\$ExternalSyntheticLambda[0-9]+;",n) for root in roots)
extra={n:hex(v) for n,v in classes.items() if n.startswith("Lpro/veor/phantom/keyboard/") and n not in public and not synthetic(n)}
print("PUBLIC_D8_CLASSES",len(public),len(classes),"SYNTHETIC_LAMBDA_COUNT",sum(synthetic(n) for n in classes))
print("EXACT_NON_LAMBDA_GENERATED",extra)
assert all(int(v,16)&0x1000 for v in extra.values()),"unexpected non-synthetic class"
print("OWNED_D8_DESCRIPTOR_EVIDENCE_PASS")
