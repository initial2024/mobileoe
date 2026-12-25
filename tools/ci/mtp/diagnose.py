#!/usr/bin/env python3
"""One local bounded smoke on already-present exact model and optional pinned draft.
No downloads, models in APK/private storage are not accessed or copied. No server/network.
"""
import argparse,hashlib,json,os,pathlib,queue,re,signal,subprocess,sys,threading,time
TARGET=(9299295808,'7fe9129eebedf4b3af8312c13f85b6734938915f60dfd633b1ff52355cf9f613')
DRAFT=(461766784,'ea4f772ffb70e02127c5f142f9ed9af97add7ca0f2bcc7b277244a9771b436bd')
HEADER=(15767552,'23b6e86fbfa8a1e29e7d58977a4f857b6acc2a06634b547775164d9e489fae1c')
GIB_K=1048576
PROMPT='用一句话说明弹性变形，并举一个例子。'
def check_file(path,pin,header=None):
 p=pathlib.Path(path).resolve(strict=True)
 if not p.is_file() or p.stat().st_size!=pin[0]:raise ValueError('file size mismatch or unavailable')
 h=hashlib.sha256();head=hashlib.sha256();n=0;start=time.monotonic()
 with p.open('rb') as f:
  while True:
   if time.monotonic()-start>180:raise TimeoutError('hash time limit')
   b=f.read(1024*1024)
   if not b:break
   if header and n<header[0]:head.update(b[:header[0]-n])
   h.update(b);n+=len(b)
 if n!=pin[0] or h.hexdigest()!=pin[1] or (header and head.hexdigest()!=header[1]):raise ValueError('file digest mismatch')
 return p
def fields(path):
 d={}
 for line in pathlib.Path(path).read_text().splitlines():
  m=re.match(r'([A-Za-z_]+):\s*(\d+)\s+kB',line)
  if m:d[m[1]]=int(m[2])
 return d
def mem():return fields('/proc/meminfo')['MemAvailable']
def ready(d,mtp):
 keys={'kind','context','iq2_fused','profile_active','flat_configured','prefetch_configured'}|({'mtp_active'} if mtp else set())
 if set(d)!=keys or d['kind']!='ready' or d['context']!=512 or d['iq2_fused']!=0 or any(d[k] is not False for k in ['profile_active','flat_configured','prefetch_configured']) or (mtp and d['mtp_active'] is not True):raise ValueError('unexpected native ready')
def counts(d,mtp):
 if d.get('kind')!='done' or d.get('id')!=1:raise ValueError('invalid completion')
 a,b,g=(d[k] for k in ['draft_accepted','draft_n','generated_n'])
 if any(type(x) is not int or x<0 for x in (a,b,g)) or not 0<g<=64 or a>b or a>g or (not mtp and b!=0):raise ValueError('invalid native counters')
 return a,b,g
def failure_receipt(d):
 code=d.get('code')
 # Bounded fixed labels only; do not expose stdout paths/content. Legacy v1 has no receipt.
 if code!='mtp_not_ready':return 'native failure '+(code if code in ('invalid_frame','context_full','incomplete','unsupported_configuration','invalid_or_failed_request') else 'unknown')
 keys=['mtp_mode_count','mtp_active_count','mtp_none_count'];flags=['mtp_target_context','mtp_draft_context','mtp_spec','mtp_linked'];reason=d.get('mtp_reason')
 allowed={'mtp_type_missing','mtp_type_duplicate','mtp_other_active_type','mtp_target_context_missing','mtp_draft_context_missing','mtp_spec_missing','mtp_context_link_mismatch'}
 if reason not in allowed or any(type(d.get(k)) is not int or not 0<=d[k]<=64 for k in keys) or any(type(d.get(k)) is not bool for k in flags):return 'native failure mtp_not_ready (legacy or malformed receipt)'
 return 'native failure mtp_not_ready '+json.dumps({k:d[k] for k in ['mtp_reason',*keys,*flags]},separators=(',',':'))
def selftest():
 base={'kind':'ready','context':512,'iq2_fused':0,'profile_active':False,'flat_configured':False,'prefetch_configured':False};ready(base,False);ready(dict(base,mtp_active=True),True)
 count=2
 for x,y in [(base,True),(dict(base,mtp_active=False),True),(dict(base,mtp_active=True),False),(dict(base,flat_configured=True),False)]:
  try:ready(x,y)
  except ValueError:count+=1
  else:raise AssertionError('accepted incompatible readiness')
 d={'kind':'done','id':1,'draft_accepted':2,'draft_n':4,'generated_n':5};assert counts(d,True)==(2,4,5);count+=1
 for x,y in [(dict(d,draft_accepted=5),True),(dict(d,generated_n=0),True),(d,False)]:
  try:counts(x,y)
  except ValueError:count+=1
  else:raise AssertionError('accepted incompatible result')
 fatal={'kind':'fatal','code':'mtp_not_ready','mtp_reason':'mtp_spec_missing','mtp_mode_count':1,'mtp_active_count':1,'mtp_none_count':1,'mtp_target_context':True,'mtp_draft_context':True,'mtp_spec':False,'mtp_linked':True}
 assert 'mtp_spec_missing' in failure_receipt(fatal);count+=1
 assert 'malformed' in failure_receipt(dict(fatal,mtp_reason='/private/path'));count+=1
 assert 'malformed' in failure_receipt(dict(fatal,mtp_mode_count=-1));count+=1
 assert 'legacy' in failure_receipt({'code':'mtp_not_ready'});count+=1
 print(f'PASS {count} synthetic readiness/count protocol tests; no device execution')
def run(a):
 if not a.cool_confirmed:raise ValueError('confirm phone cool and close other apps; no automatic thermal API in Termux')
 if os.uname().machine!='aarch64':raise ValueError('Android ARM64 only')
 if mem()<4*GIB_K:raise ValueError('at least 4GiB MemAvailable before launch')
 target=check_file(a.target,TARGET);draft=check_file(a.draft,DRAFT,HEADER) if a.draft else None
 binary=pathlib.Path(__file__).resolve().with_name('mobilemoe-mtp-arm64');assert binary.is_file()
 if mem()<4*GIB_K:raise ValueError('memory fell below start gate')
 cap=min(6*GIB_K,mem()-int(1.5*GIB_K));peak=0;minimum=mem();start=time.monotonic()
 cmd=[str(binary),'-m',str(target),'--mmap','--no-direct-io','--no-repack','--device','none','-ngl','0','--fit','off','-np','1','--no-warmup','--simple-io','--color','off','--temp','0','--no-context-shift','-c','512','-b','16','-ub','8','-t','6','-tb','4','--reasoning','off','-n','64','--swa-full']
 if draft:cmd+=['--spec-type','draft-mtp','--spec-draft-model',str(draft),'--spec-draft-device','none','--spec-draft-ngl','0','--spec-draft-n-max','2','--spec-draft-n-min','1','--no-spec-draft-backend-sampling']
 env={k:v for k,v in os.environ.items() if not k.startswith(('LLAMA_ARG_','MOBILEMOE_'))};env.update(MOBILEMOE_DEFER_MMAP='1',MOBILEMOE_MACHINE='1')
 p=subprocess.Popen(cmd,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,env=env,bufsize=0);q=queue.Queue(512);out=bytearray();seen=False;result=None
 def reader():
  try:
   while True:
    l=p.stdout.readline(65537)
    if not l:break
    if len(l)>65536:raise ValueError('oversized response')
    if l.startswith(b'MMOE_JSON '):q.put(json.loads(l[10:]),timeout=1)
  except Exception as e:q.put(e)
  finally:q.put(None)
 threading.Thread(target=reader,daemon=True).start()
 try:
  while True:
   if time.monotonic()-start>90:raise TimeoutError('90s diagnostic limit')
   available=mem();minimum=min(minimum,available)
   if available<int(1.5*GIB_K):raise MemoryError('system reserve')
   if p.poll() is not None:raise RuntimeError('native process exited '+str(p.returncode))
   ps=fields(f'/proc/{p.pid}/status');own=fields('/proc/self/status');rss=max(ps['VmRSS'],ps['VmHWM'])+own['VmRSS'];peak=max(peak,rss)
   if rss>6*GIB_K or ps['RssAnon']+ps['RssShmem']>cap:raise MemoryError('RSS/anonymous gate')
   try:d=q.get(timeout=.2)
   except queue.Empty:continue
   if d is None or isinstance(d,Exception):raise RuntimeError('native output failed')
   if d.get('kind') in ('fatal','error'):raise RuntimeError(failure_receipt(d))
   if not seen:
    ready(d,bool(draft));seen=True;req={'id':1,'max_tokens':64,'messages':[{'role':'user','content':PROMPT}]};p.stdin.write(json.dumps(req,ensure_ascii=False).encode()+b'\n');p.stdin.flush();continue
   if d.get('kind')=='delta' and d.get('channel')=='answer':out.extend(bytes.fromhex(d['hex']));assert len(out)<65536
   if d.get('kind')=='done':counts(d,bool(draft));result=d;break
  p.stdin.close();p.wait(timeout=5);assert p.returncode==0
 finally:
  if p.poll() is None:p.terminate()
  try:p.wait(timeout=3)
  except subprocess.TimeoutExpired:p.kill();p.wait(timeout=5)
 if result is None or not out:raise RuntimeError('no complete answer')
 print(json.dumps({'mode':'mtp' if draft else 'baseline','ready':seen,'peak_rss_KiB':peak,'min_available_KiB':minimum,'answer':out.decode('utf-8','strict'),'native':result},ensure_ascii=False));print('MTP_DRAFT_ACTIVITY='+('OBSERVED' if draft and result['draft_n']>0 and result['draft_accepted']>0 else 'NOT_OBSERVED'))
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--selftest',action='store_true');p.add_argument('--target');p.add_argument('--draft');p.add_argument('--cool-confirmed',action='store_true');a=p.parse_args()
 if a.selftest:selftest()
 elif a.target:run(a)
 else:p.error('target required; no model copied')
