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

MODE_FLAGS={'hot':'MOBILEMOE_EXPERT_HOT_FIRST','down':'MOBILEMOE_EXPERT_DOWN_PREFETCH','mr4':'MOBILEMOE_IQ2_MR4'}
PF=['pf_attempts','pf_hints','pf_bytes','pf_resident','pf_errors']
HOT=['hot_scans','hot_swaps']
DOWN=['down_checks','down_scans','down_hints','down_bytes','down_errors']
MR4=['iq2_mr4_groups']
def ready(d,mode):
 expected={'kind':'ready','context':512,'experiment_mode':mode,'iq2_fused':0,'iq2_mr4':int(mode=='mr4'),'profile_active':False,'flat_configured':False,'prefetch_configured':mode in ('hot','down'),'hot_configured':mode=='hot','down_configured':mode=='down'}
 if set(d)!=set(expected) or any(type(d[k]) is not type(v) or d[k]!=v for k,v in expected.items()):raise ValueError('unexpected native ready/actual experiment config')

def counts(d,mode):
 if d.get('kind')!='done' or d.get('id')!=1:raise ValueError('invalid completion')
 keys=['prompt_n','cache_n','generated_n','draft_n','draft_accepted','flat_ops']+PF+HOT+DOWN+MR4
 if any(type(d.get(k)) is not int or d[k]<0 for k in keys):raise ValueError('invalid counters')
 if d['prompt_n']!=33 or d['generated_n']!=125 or d['cache_n']!=0 or any(d[k] for k in ('draft_n','draft_accepted','flat_ops')) or d.get('truncated') is not False:raise ValueError('different test/token count; do not compare')
 if d['hot_swaps']>d['hot_scans'] or d['pf_hints']>d['pf_attempts'] or d['pf_bytes']>512*GIB_K or d['down_checks']>d['down_scans'] or d['down_scans']>2*d['down_checks'] or d['down_hints']>d['down_checks'] or d['down_bytes']>128*GIB_K or d['down_bytes']>262144*d['down_hints']:raise ValueError('counter bounds')
 permitted={'off':[],'hot':PF+HOT,'down':DOWN,'mr4':MR4}[mode]
 if any(d[k] for k in PF+HOT+DOWN+MR4 if k not in permitted):raise ValueError('actual mixed experiment')
 if mode=='hot' and (not d['hot_scans'] or not d['hot_swaps'] or d['pf_errors']):raise ValueError('hot not actually observed or error')
 if mode=='down' and (not d['down_checks'] or not d['down_hints'] or not d['down_bytes'] or d['down_errors']):raise ValueError('down lookahead not actually observed or error')
 if mode=='mr4' and not d['iq2_mr4_groups']:raise ValueError('MR4 groups not actually observed')
 for k in ('prefill_tps','decode_tps'):
  if type(d.get(k)) not in (float,int) or not math.isfinite(d[k]) or d[k]<=0:raise ValueError('invalid timing')
 return d

def selftest():
 def r(m):return {'kind':'ready','context':512,'experiment_mode':m,'iq2_fused':0,'iq2_mr4':int(m=='mr4'),'profile_active':False,'flat_configured':False,'prefetch_configured':m in ('hot','down'),'hot_configured':m=='hot','down_configured':m=='down'}
 base={'kind':'done','id':1,'prompt_n':33,'cache_n':0,'generated_n':125,'truncated':False,'prefill_tps':3.0,'decode_tps':8.0,'draft_n':0,'draft_accepted':0,'flat_ops':0,**dict.fromkeys(PF+HOT+DOWN+MR4,0)}
 valid={'off':base,'hot':dict(base,hot_scans=4,hot_swaps=2,pf_attempts=4,pf_hints=2,pf_bytes=4096),'down':dict(base,down_checks=2,down_scans=3,down_hints=1,down_bytes=262144),'mr4':dict(base,iq2_mr4_groups=99)}
 n=0
 for m,d in valid.items():ready(r(m),m);counts(d,m);n+=2
 for m in valid:
  for other in valid:
   if m!=other:
    for fn,receipt in [(ready,r(m)),(counts,valid[m])]:
     try:fn(receipt,other)
     except ValueError:n+=1
     else:raise AssertionError('cross-mode receipt accepted')
 negatives=[(ready,dict(r('mr4'),iq2_mr4=0),'mr4'),(ready,dict(r('off'),iq2_fused=True),'off'),(counts,dict(base,generated_n=124),'off'),(counts,dict(base,truncated=True),'off'),(counts,dict(valid['hot'],hot_swaps=5),'hot'),(counts,dict(valid['down'],down_scans=5),'down'),(counts,dict(valid['down'],down_bytes=262145),'down'),(counts,dict(valid['down'],down_errors=1),'down'),(counts,dict(valid['mr4'],iq2_mr4_groups=0),'mr4'),(counts,dict(base,prefill_tps=float('nan')),'off')]
 for fn,d,m in negatives:
  try:fn(d,m)
  except ValueError:n+=1
  else:raise AssertionError('invalid receipt accepted')
 for m in ('hot','down','all','mr4'):
  model_mode_gate(m,True);n+=1
  if m=='mr4':model_mode_gate(m,False);n+=1
  else:
   try:model_mode_gate(m,False)
   except ValueError:n+=1
   else:raise AssertionError('unverified model mode accepted')
 print(f'PASS {n} synthetic unified protocol checks; no device execution')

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

def safe_env(mode):
 e={k:v for k,v in os.environ.items() if not k.startswith(('LLAMA_ARG_','MOBILEMOE_'))};e.update(MOBILEMOE_DEFER_MMAP='1',MOBILEMOE_MACHINE='1')
 if mode in MODE_FLAGS:e[MODE_FLAGS[mode]]='1'
 return e

def quant_one(binary,argv,mode,marker):
 g=Guard();p=subprocess.Popen([str(HERE/binary),*argv],cwd=HERE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,env=safe_env(mode));box=[]
 def reader():box.append(p.stdout.read(32769))
 t=threading.Thread(target=reader,daemon=True);t.start()
 try:
  while g.watch(p,90):time.sleep(.1)
  t.join(timeout=3)
  if not box or len(box[0])>32768:raise RuntimeError('invalid quant test output')
  st=box[0].decode('utf-8','strict');print(st,end='')
  if p.returncode or marker not in st:raise RuntimeError('real operator selftest did not pass')
  if binary=='mobilemoe-hot-selftest' and st.count('cold_swap=1 warm_swap=0')!=3:raise RuntimeError('hot actual swap not observed')
  if binary=='mobilemoe-down-selftest' and st.count('actual down_hint=1 baseline=0')!=2:raise RuntimeError('down actual hint not observed')
  print(json.dumps({'operator_selftest':'PASS','mode':mode,'binary':binary,'peak_rss_KiB':g.peak,'min_available_KiB':g.minimum}))
 finally:cleanup(p)

def quant_test(mode):
 if mode=='hot':quant_one('mobilemoe-hot-selftest',[],'off','PASS_ALL_3_HOT_QUANT')
 elif mode=='down':quant_one('mobilemoe-down-selftest',[],'off','PASS_ALL_2_DOWN_GGML')
 elif mode=='mr4':
  quant_one('mobilemoe-mr4-selftest',['--expect-off'],'off','PASS_ALL_7_MR4_GGML')
  print('算子测试前固定冷却90秒；过热请 Ctrl-C 停止。',flush=True);time.sleep(90)
  quant_one('mobilemoe-mr4-selftest',['--expect-on'],'mr4','PASS_ALL_7_MR4_GGML')
 else:raise ValueError('unknown operator mode')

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

def run_one(target,snap,mode):
 if identity(target)!=snap:raise ValueError('model changed after exact SHA verification')
 g=Guard();cmd=[str(HERE/'mobilemoe-combined-arm64'),'-m',str(target),'--mmap','--no-direct-io','--no-repack','--device','none','-ngl','0','--fit','off','-np','1','--no-warmup','--simple-io','--color','off','--temp','0','--no-context-shift','-c','512','-b','16','-ub','8','-t','6','-tb','4','--reasoning','off','-n','128','--swa-full']
 p=subprocess.Popen(cmd,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,env=safe_env(mode),bufsize=0);q=queue.Queue(512);out=bytearray();seen=False;result=None;io_start=None;io_end=None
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
    ready(d,mode);seen=True;io_start=proc_io(p.pid);p.stdin.write(json.dumps({'id':1,'max_tokens':128,'messages':[{'role':'user','content':PROMPT}]},ensure_ascii=False).encode()+b'\n');p.stdin.flush();continue
   if d.get('kind')=='delta' and d.get('channel')=='answer':out.extend(bytes.fromhex(d['hex']));assert len(out)<65536
   if d.get('kind')=='done':
    io_end=proc_io(p.pid)
    numeric=['id','prompt_n','cache_n','generated_n','draft_n','draft_accepted','flat_ops']+PF+HOT+DOWN+MR4
    bounded={k:d[k] if type(d.get(k)) is int and 0<=d[k]<(1<<63) else None for k in numeric}
    bounded.update({k:d[k] if type(d.get(k)) in (float,int) and math.isfinite(d[k]) and 0<=d[k]<1000000 else None for k in ('prefill_tps','decode_tps')})
    bounded['truncated']=d.get('truncated') if type(d.get('truncated')) is bool else None
    print(json.dumps({'RAW_DONE':bounded,'mode':mode,'peak_rss_KiB':g.peak,'min_available_KiB':g.minimum,'answer_sha256':hashlib.sha256(out).hexdigest(),'request_proc_delta':io_delta(io_start,io_end)}),flush=True)
    result=counts(d,mode);break
  p.stdin.close();p.wait(timeout=5);assert p.returncode==0
 finally:cleanup(p)
 if result is None or not out or identity(target)!=snap:raise RuntimeError('incomplete or changed model')
 out.decode('utf-8','strict');return {'mode':'B' if mode!='off' else 'A','experiment':mode,'ready':seen,'peak_rss_KiB':g.peak,'min_available_KiB':g.minimum,'answer_sha256':hashlib.sha256(out).hexdigest(),'request_proc_delta':io_delta(io_start,io_end),'native':result}

def cool(label):
 if input(f'{label}: 手机冷却且已关闭其它应用？确认后输入 y（其他输入结束）：').strip().lower()!='y':raise KeyboardInterrupt('stopped by owner')

def model_mode_gate(mode,operator_only):
 if not operator_only and mode!='mr4':raise ValueError('model mode blocked: shared GGUF mincore residency unverified; only MR4 selected for real-model diagnostics')
def main(a):
 model_mode_gate(a.mode,a.operator_only)
 if os.uname().machine!='aarch64':raise ValueError('Android ARM64 only')
 if not a.cool_confirmed:raise ValueError('confirm phone cool; no reliable automatic thermal status in Termux')
 if a.mode=='all':
  if not a.operator_only:raise ValueError('all only allowed with --operator-only; benchmark one mode at a time')
  for i,m in enumerate(MODE_FLAGS):
   if i:print('算子间固定冷却90秒；过热请 Ctrl-C。',flush=True);time.sleep(90)
   quant_test(m)
  return
 quant_test(a.mode)
 if a.operator_only:return
 if not a.target:raise ValueError('original exact file required')
 p,snap=check_file(a.target);runs=[]
 order=('off',a.mode) if a.single_pair else ('off',a.mode,a.mode,'off')
 for i,mode in enumerate(order):
  if a.single_pair:
   print(f'第{i+1}/2轮前固定冷却90秒；无可靠SoC温度读数，仅单对照，过热请 Ctrl-C 停止。',flush=True);time.sleep(90)
  else:cool(f'第{i+1}/4轮 {mode}')
  r=run_one(p,snap,mode);print(json.dumps(r,ensure_ascii=False),flush=True)
  if runs and r['answer_sha256']!=runs[0]['answer_sha256']:raise ValueError('output differs; comparison rejected')
  runs.append(r)
 av,bv=(statistics.mean(r['native']['decode_tps'] for r in runs if r['mode']==k) for k in 'AB')
 paired=[runs[1]['native']['decode_tps']/runs[0]['native']['decode_tps']-1] if len(runs)==2 else [runs[1]['native']['decode_tps']/runs[0]['native']['decode_tps']-1,runs[2]['native']['decode_tps']/runs[3]['native']['decode_tps']-1]
 print(json.dumps({'experiment':a.mode,'ABBA':'COMPLETE' if len(runs)==4 else 'SINGLE_PAIR_ONLY','paired_relative_changes':paired,'repeatable_over_5percent':all(x>.05 for x in paired) if len(runs)==4 else None,'exact125':True,'same_answer':True,'A_mean_decode_tps':av,'B_mean_decode_tps':bv,'relative_change':bv/av-1,'note':'same new binary; single A/B order-confounded; not general speed claim'}))

if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--selftest',action='store_true');p.add_argument('--mode',choices=['hot','down','mr4','all']);p.add_argument('--operator-only',action='store_true');p.add_argument('--single-pair',action='store_true');p.add_argument('--target');p.add_argument('--cool-confirmed',action='store_true');a=p.parse_args()
 if a.selftest:selftest()
 elif a.mode:main(a)
 else:p.error('--mode required')
