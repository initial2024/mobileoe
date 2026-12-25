#!/usr/bin/env python3
"""Model-free quant selftest + one controlled original-Gemma ABBA. Offline; no data upload."""
import argparse,hashlib,json,os,pathlib,queue,re,statistics,subprocess,threading,time,math
TARGET=(9299295808,'7fe9129eebedf4b3af8312c13f85b6734938915f60dfd633b1ff52355cf9f613')
GIB_K=1048576
PROMPT='用约100字说明弹性变形和塑性变形的区别，并分别举例。'
HERE=pathlib.Path(__file__).resolve().parent

def identity(p):
 s=p.stat();return s.st_dev,s.st_ino,s.st_size,s.st_mtime_ns

def check_file(path):
 p=pathlib.Path(path).resolve(strict=True);snap=identity(p)
 if not p.is_file() or snap[2]!=TARGET[0]:raise ValueError('model size mismatch or unavailable')
 h=hashlib.sha256();start=time.monotonic()
 with p.open('rb') as f:
  while True:
   if time.monotonic()-start>180:raise TimeoutError('hash time limit')
   b=f.read(1024*1024)
   if not b:break
   h.update(b)
 if h.hexdigest()!=TARGET[1] or identity(p)!=snap:raise ValueError('model exact digest/identity mismatch')
 return p,snap

def fields(path):
 d={}
 for line in pathlib.Path(path).read_text().splitlines():
  m=re.match(r'([A-Za-z_]+):\s*(\d+)\s+kB',line)
  if m:d[m[1]]=int(m[2])
 return d

def mem():return fields('/proc/meminfo')['MemAvailable']

def ready(d,hot):
 keys={'kind','context','iq2_fused','profile_active','flat_configured','prefetch_configured','hot_configured'}
 if set(d)!=keys or d['kind']!='ready' or d['context']!=512 or d['iq2_fused']!=0 or any(d[k] is not False for k in ['profile_active','flat_configured']) or d['hot_configured'] is not hot or d['prefetch_configured'] is not hot:raise ValueError('unexpected native ready')

def counts(d,hot):
 if d.get('kind')!='done' or d.get('id')!=1:raise ValueError('invalid completion')
 keys=['prompt_n','cache_n','generated_n','draft_n','draft_accepted','flat_ops','pf_attempts','pf_hints','pf_bytes','pf_resident','pf_errors','hot_scans','hot_swaps']
 if any(type(d.get(k)) is not int or d[k]<0 for k in keys):raise ValueError('invalid counters')
 if d['prompt_n']!=33 or d['generated_n']!=125 or d['cache_n']!=0 or d['draft_n'] or d['draft_accepted'] or d['flat_ops'] or d.get('truncated') is not False:raise ValueError('different test/token count; do not compare')
 if d['hot_swaps']>d['hot_scans'] or d['pf_hints']>d['pf_attempts'] or d['pf_bytes']>512*GIB_K:raise ValueError('counter bounds')
 if not hot and any(d[k] for k in keys[3:]):raise ValueError('unexpected experiment in baseline')
 if hot and (not d['hot_scans'] or not d['hot_swaps'] or d['pf_errors']):raise ValueError('hot candidate not actually observed or syscall failed')
 for k in ('prefill_tps','decode_tps'):
  if type(d.get(k)) not in (float,int) or not math.isfinite(d[k]) or d[k]<=0:raise ValueError('invalid timing')
 return d

def selftest():
 base={'kind':'ready','context':512,'iq2_fused':0,'profile_active':False,'flat_configured':False,'prefetch_configured':False,'hot_configured':False}
 ready(base,False);ready(dict(base,prefetch_configured=True,hot_configured=True),True)
 done={'kind':'done','id':1,'prompt_n':33,'cache_n':0,'generated_n':125,'truncated':False,'prefill_tps':3.0,'decode_tps':8.0,'draft_n':0,'draft_accepted':0,'flat_ops':0,'pf_attempts':0,'pf_hints':0,'pf_bytes':0,'pf_resident':0,'pf_errors':0,'hot_scans':0,'hot_swaps':0}
 counts(done,False);counts(dict(done,hot_scans=4,hot_swaps=2,pf_attempts=4,pf_hints=2,pf_bytes=4096),True);n=4
 cases=[(ready,base,True),(ready,dict(base,hot_configured=True),True),(ready,dict(base,iq2_fused=1),False),(counts,dict(done,generated_n=124),False),(counts,dict(done,truncated=True),False),(counts,dict(done,hot_scans=1),False),(counts,dict(done,hot_scans=1),True),(counts,dict(done,hot_scans=1,hot_swaps=2),True),(counts,dict(done,pf_bytes=512*GIB_K+1),False),(counts,dict(done,prefill_tps=float('nan')),False)]
 for fn,d,mode in cases:
  try:fn(d,mode)
  except ValueError:n+=1
  else:raise AssertionError('invalid receipt accepted')
 print(f'PASS {n} synthetic hot readiness, counters and comparability gates; no device execution')

class Guard:
 def __init__(self):
  available=mem()
  if available<4*GIB_K:raise ValueError('at least 4 GiB available before launch')
  self.cap=min(6*GIB_K,available-int(1.5*GIB_K));self.minimum=available;self.peak=0;self.start=time.monotonic()
 def watch(self,p,limit):
  if time.monotonic()-self.start>limit:raise TimeoutError('diagnostic hard time limit')
  available=mem();self.minimum=min(self.minimum,available)
  if available<int(1.5*GIB_K):raise MemoryError('system memory reserve')
  if p.poll() is not None:return False
  try:ps=fields(f'/proc/{p.pid}/status');own=fields('/proc/self/status');rss=max(ps['VmRSS'],ps['VmHWM'])+own['VmRSS'];anonymous=ps['RssAnon']+ps['RssShmem']
  except (FileNotFoundError,KeyError):
   if p.poll() is not None:return False
   raise RuntimeError('RSS counters unavailable')
  self.peak=max(self.peak,rss)
  if rss>6*GIB_K or anonymous>self.cap:raise MemoryError('RSS/anonymous gate')
  return True

def cleanup(p):
 if p.poll() is None:p.terminate()
 try:p.wait(timeout=3)
 except subprocess.TimeoutExpired:p.kill();p.wait(timeout=5)

def safe_env(hot):
 e={k:v for k,v in os.environ.items() if not k.startswith(('LLAMA_ARG_','MOBILEMOE_'))};e.update(MOBILEMOE_DEFER_MMAP='1',MOBILEMOE_MACHINE='1')
 if hot:e['MOBILEMOE_EXPERT_HOT_FIRST']='1'
 return e

def quant_test():
 if os.uname().machine!='aarch64':raise ValueError('Android ARM64 only')
 g=Guard();p=subprocess.Popen([str(HERE/'mobilemoe-hot-selftest')],cwd=HERE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,env=safe_env(False));box=[]
 def reader():box.append(p.stdout.read(32769))
 t=threading.Thread(target=reader,daemon=True);t.start()
 try:
  while g.watch(p,90):time.sleep(.1)
  t.join(timeout=3)
  if not box or len(box[0])>32768:raise RuntimeError('invalid quant test output')
  s=box[0].decode('utf-8','strict');print(s,end='')
  if p.returncode or 'PASS_ALL_3_HOT_QUANT' not in s or s.count('cold_swap=1 warm_swap=0')!=3:raise RuntimeError('real quantized MoE selftest did not pass')
  print(json.dumps({'quant_selftest':'PASS','peak_rss_KiB':g.peak,'min_available_KiB':g.minimum}))
 finally:cleanup(p)

def proc_io(pid):
 try:
  raw=pathlib.Path(f'/proc/{pid}/stat').read_text();parts=raw[raw.rfind(')')+2:].split()
  # parts[0] is stat field3 (state). The following indices are fields10,12,14,15.
  d={'minflt':int(parts[7]),'majflt':int(parts[9]),'cpu_ticks':int(parts[11])+int(parts[12])}
  for line in pathlib.Path(f'/proc/{pid}/io').read_text().splitlines():
   if line.startswith('read_bytes:'):d['read_bytes']=int(line.split(':',1)[1]);break
  return d
 except (OSError,ValueError,IndexError):return None

def io_delta(a,b):
 if not a or not b:return None
 return {k:b[k]-a[k] for k in a.keys()&b.keys() if b[k]>=a[k]}

def run_one(target,snap,hot):
 if identity(target)!=snap:raise ValueError('model changed after exact SHA verification')
 g=Guard();cmd=[str(HERE/'mobilemoe-hot-arm64'),'-m',str(target),'--mmap','--no-direct-io','--no-repack','--device','none','-ngl','0','--fit','off','-np','1','--no-warmup','--simple-io','--color','off','--temp','0','--no-context-shift','-c','512','-b','16','-ub','8','-t','6','-tb','4','--reasoning','off','-n','128','--swa-full']
 p=subprocess.Popen(cmd,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,env=safe_env(hot),bufsize=0);q=queue.Queue(512);out=bytearray();seen=False;result=None;io_start=None;io_end=None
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
   if not g.watch(p,120):raise RuntimeError('native exited before completion')
   try:d=q.get(timeout=.2)
   except queue.Empty:continue
   if d is None or isinstance(d,Exception):raise RuntimeError('native output failed')
   if d.get('kind') in ('fatal','error'):raise RuntimeError('native request failed')
   if not seen:
    ready(d,hot);seen=True;io_start=proc_io(p.pid);p.stdin.write(json.dumps({'id':1,'max_tokens':128,'messages':[{'role':'user','content':PROMPT}]},ensure_ascii=False).encode()+b'\n');p.stdin.flush();continue
   if d.get('kind')=='delta' and d.get('channel')=='answer':out.extend(bytes.fromhex(d['hex']));assert len(out)<65536
   if d.get('kind')=='done':result=counts(d,hot);io_end=proc_io(p.pid);break
  p.stdin.close();p.wait(timeout=5);assert p.returncode==0
 finally:cleanup(p)
 if result is None or not out or identity(target)!=snap:raise RuntimeError('incomplete or changed model')
 out.decode('utf-8','strict');return {'mode':'B' if hot else 'A','ready':seen,'peak_rss_KiB':g.peak,'min_available_KiB':g.minimum,'answer_sha256':hashlib.sha256(out).hexdigest(),'request_proc_delta':io_delta(io_start,io_end),'native':result}

def cool(label):
 if input(f'{label}: 手机冷却且已关闭其它应用？确认后输入 y（其他输入结束）：').strip().lower()!='y':raise KeyboardInterrupt('stopped by owner')

def main(a):
 if os.uname().machine!='aarch64':raise ValueError('Android ARM64 only')
 if not a.cool_confirmed:raise ValueError('confirm phone cool; Termux has no automatic Android thermal status in this tool')
 quant_test()
 if a.quant_only:return
 if not a.target:raise ValueError('original exact file required')
 p,snap=check_file(a.target);runs=[]
 for i,mode in enumerate((False,True,True,False)):
  cool(f'第{i+1}/4轮 {"B 热优先" if mode else "A 原顺序"}')
  r=run_one(p,snap,mode);print(json.dumps(r,ensure_ascii=False),flush=True)
  if runs and r['answer_sha256']!=runs[0]['answer_sha256']:raise ValueError('output differs; comparison rejected')
  runs.append(r)
 a,b=(statistics.mean(r['native']['decode_tps'] for r in runs if r['mode']==k) for k in 'AB')
 paired=[runs[1]['native']['decode_tps']/runs[0]['native']['decode_tps']-1,runs[2]['native']['decode_tps']/runs[3]['native']['decode_tps']-1]
 print(json.dumps({'paired_relative_changes':paired,'repeatable_over_5percent':all(x>.05 for x in paired),'ABBA':'COMPLETE','exact125':True,'same_answer':True,'A_mean_decode_tps':a,'B_mean_decode_tps':b,'relative_change':b/a-1,'note':'one ABBA sequence, not general speed claim'}))

if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--selftest',action='store_true');p.add_argument('--quant-only',action='store_true');p.add_argument('--target');p.add_argument('--cool-confirmed',action='store_true');a=p.parse_args()
 if a.selftest:selftest()
 else:main(a)
