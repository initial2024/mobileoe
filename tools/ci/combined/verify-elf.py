import pathlib,sys,struct,subprocess,re
markers=[(b'MOBILEMOE_MACHINE',b'hot_scans',b'down_hints',b'iq2_mr4_groups',b'mixed_experiments',b'model_residency_unverified',b'model_experiment_not_selected'),(b'PASS_ALL_3_HOT_QUANT',b'MOBILEMOE_EXPERT_HOT_FIRST'),(b'PASS_ALL_2_DOWN_GGML',b'MOBILEMOE_EXPERT_DOWN_PREFETCH'),(b'PASS_ALL_7_MR4_GGML',b'MOBILEMOE_IQ2_MR4')]
assert len(sys.argv)==5
for name,ms in zip(sys.argv[1:],markers):
 p=pathlib.Path(name);b=p.read_bytes();assert b[:6]==b'\x7fELF\x02\x01' and struct.unpack_from('<HH',b,16)==(3,183)
 off=struct.unpack_from('<Q',b,32)[0];entsize,count=struct.unpack_from('<HH',b,54);loads=[struct.unpack_from('<IIQQQQQQ',b,off+i*entsize) for i in range(count)];loads=[x for x in loads if x[0]==1];assert loads and all(x[7]>=16384 and x[2]%16384==x[3]%16384 for x in loads)
 assert 'Requesting program interpreter: /system/bin/linker64' in subprocess.check_output(['readelf','-lW',name],text=True)
 d=subprocess.check_output(['readelf','-dW',name],text=True);deps=re.findall(r'NEEDED.*\[(.*?)\]',d);assert deps and set(deps)<={'libc.so','libm.so','libdl.so','liblog.so','libandroid.so'} and not re.search(r'\((?:RPATH|RUNPATH)\)',d)
 assert all(m in b for m in ms);print('PASS ARM64 16KiB Bionic ELF and actual protocol/test markers:',p.name)
