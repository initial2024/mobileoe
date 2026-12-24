import json, sys, time
mode=sys.argv[1]
def emit(**v): print('MMOE_JSON '+json.dumps(v,separators=(',',':')),flush=True)
print('non-protocol startup diagnostic',flush=True)
emit(kind='ready',context=512,iq2_fused=1 if mode=='fused' else 0)
for line in sys.stdin:
 r=json.loads(line); i=r['id']
 assert r['messages'][-1]['role']=='user'
 assert r['messages'][-1]['content']=='中文 "quoted" \\'
 assert all(m['role']==('user' if j%2==0 else 'assistant') for j,m in enumerate(r['messages']))
 if i==2: assert r['messages'][1]['content']=='你好'
 emit(kind='plan',id=i,context=512,prompt_tokens=22,dropped_pairs=0,prior_prompt_common=0 if i==1 else 18,prior_prompt_tokens=0 if i==1 else 22)
 if mode=='sleep':time.sleep(30)
 if mode=='wrong':i+=1
 emit(kind='delta',id=i,channel='thinking',hex='e6809d')
 emit(kind='delta',id=i,channel='answer',hex='e4bd')
 emit(kind='delta',id=i,channel='answer',hex='a0e5a5bd' if mode!='invalid' else '99ff')
 emit(kind='done',id=i,truncated=False,prompt_n=22 if i==1 else 4,cache_n=0 if i==1 else 18,generated_n=2,prefill_tps=3.2,decode_tps=7.1,draft_n=0 if i==1 else 3,draft_accepted=0 if i==1 else 2)
