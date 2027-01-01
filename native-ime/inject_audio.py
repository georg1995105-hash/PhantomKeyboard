#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Documented local EmulatorController.injectAudio transport, never ASR injection.
Protocol: installed Android emulator lib/emulator_controller.proto (AOSP).
Only the isolated hosted runner's own loopback emulator and ephemeral token."""
import grpc,os,pathlib,re,struct,subprocess,sys,time,wave
P=pathlib.Path
port=8554
proto=P(os.environ['ANDROID_HOME'])/'emulator/lib/emulator_controller.proto'
src=proto.read_text()
assert re.search(r'package\s+android\.emulation\.control\s*;',src)
assert re.search(r'rpc\s+injectAudio\s*\(stream\s+AudioPacket\)',src)
assert re.search(r'uint64\s+samplingRate\s*=\s*1\s*;',src)
assert re.search(r'SampleFormat\s+format\s*=\s*3\s*;',src)
assert re.search(r'AUD_FMT_S16\s*=\s*1\s*;',src)
assert re.search(r'bytes\s+audio\s*=\s*3\s*;',src)
# Never expose a gRPC service on non-loopback interfaces.
listeners=subprocess.check_output(['ss','-H','-ltn'],text=True).splitlines()
local=[l.split()[3] for l in listeners if len(l.split())>3 and l.split()[3].endswith(':'+str(port))]
assert local and all(a in (f'127.0.0.1:{port}',f'[::1]:{port}',f'[::ffff:127.0.0.1]:{port}') for a in local),'gRPC must be loopback-only'
roots=[P(os.environ['XDG_RUNTIME_DIR'])/'avd/running',P(os.environ['ANDROID_USER_HOME'])/'avd/running',P(os.environ['ANDROID_AVD_HOME'])/'running',P.home()/'.android/avd/running']
valid={}
for root in roots:
 if not root.is_dir():continue
 for f in root.glob('pid_*.ini'):
  props=dict((k.strip(),v.strip()) for k,sep,v in (line.partition('=') for line in f.read_text().splitlines()) if sep)
  if props.get('grpc.port')==str(port) and props.get('grpc.token'):
   valid[f.resolve()]=props['grpc.token']
assert len(valid)==1,'missing or ambiguous ephemeral emulator control identity'
token=next(iter(valid.values()))
def varint(n):
 assert n>=0
 v=bytearray()
 while n>127:v.append((n&127)|128);n>>=7
 v.append(n);return bytes(v)
def blob(tag,b):return bytes([tag])+varint(len(b))+b
def uint(tag,n):return bytes([tag])+varint(n)
# Official protobuf AudioFormat: rate=1, channels=2 (Mono=0),
# format=3 (AUD_FMT_S16=1), mode=4 (default queue-preserving delivery).
fmt=uint(0x08,16000)+uint(0x18,1)
if len(sys.argv)!=2:raise SystemExit('usage: inject_audio.py PUBLIC_PCM.wav')
with wave.open(sys.argv[1],'rb') as w:
 assert w.getframerate()==16000 and w.getnchannels()==1 and w.getsampwidth()==2 and w.getnframes()<=160000
 pcm=w.readframes(w.getnframes())
pcm=b'\0'*6400+pcm+b'\0'*16000 # 0.2s lead and 0.5s trailing silence
count=(len(pcm)+639)//640
def packets():
 start=time.monotonic()
 for i in range(count):
  part=pcm[i*640:(i+1)*640].ljust(640,b'\0')
  # Official AudioPacket: format=1, timestamp=2, audio=3.
  yield (blob(0x0a,fmt) if i==0 else b'')+uint(0x10,time.time_ns()//1000)+blob(0x1a,part)
  time.sleep(max(0,start+(i+1)*.02-time.monotonic()))
channel=grpc.insecure_channel('127.0.0.1:'+str(port))
try:
 grpc.channel_ready_future(channel).result(timeout=8)
 inject=channel.stream_unary('/android.emulation.control.EmulatorController/injectAudio',request_serializer=lambda b:b,response_deserializer=lambda b:b)
 result=inject(packets(),timeout=20,metadata=(('authorization','Bearer '+token),))
 assert result==b'', 'unexpected nonempty response'
 print('OFFICIAL_EMULATOR_MIC_TRANSPORT',count,'packets',len(pcm)//2,'samples',flush=True)
except grpc.RpcError as e:
 print('EMULATOR_MIC_RPC_ERROR',e.code().name,flush=True)
 raise SystemExit(1)
finally:channel.close()
