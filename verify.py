import pathlib,re,struct,subprocess,sys,zipfile
def check_elf(b):
 assert b[:6]==b'\x7fELF\x02\x01'
 assert struct.unpack_from('<HH',b,16)==(3,183)
 off=struct.unpack_from('<Q',b,32)[0]
 ents,n=struct.unpack_from('<HH',b,54)
 loads=[struct.unpack_from('<IIQQQQQQ',b,off+i*ents) for i in range(n)]
 loads=[p for p in loads if p[0]==1]
 assert loads and all(p[7]>=16384 and p[2]%16384==p[3]%16384 for p in loads)
def command(*cmd): return subprocess.check_output(cmd,text=True)
if sys.argv[1]=='elf':
 p=sys.argv[2];b=pathlib.Path(p).read_bytes();check_elf(b)
 d=command('readelf','-dW',p);deps=re.findall(r'NEEDED.*\[(.*?)\]',d)
 assert 'libvulkan.so' in deps and set(deps)<={'libvulkan.so','libc.so','libm.so','libdl.so','liblog.so','libandroid.so'},deps
 assert not re.search(r'\((?:RPATH|RUNPATH)\)',d)
 assert 'Java_app_mobilemoe_vulkan_SmokeActivity_runNative' in command('readelf','--dyn-syms','-W',p)
 assert 'GLIBC_' not in command('readelf','--version-info',p)
 print('ELF_CHECK_OK',deps)
elif sys.argv[1]=='apk':
 p,aapt,lib,shader=sys.argv[2:];bad=command(aapt,'dump','badging',p)
 assert "package: name='app.mobilemoe.vulkan' versionCode='1' versionName='1.0'" in bad
 assert "sdkVersion:'29'" in bad and "targetSdkVersion:'35'" in bad
 assert "native-code: 'arm64-v8a'" in bad
 perms=command(aapt,'dump','permissions',p)
 assert 'uses-permission' not in perms and 'permission:' not in perms,perms
 with zipfile.ZipFile(p) as z:
  assert z.testzip() is None
  names=z.namelist();assert len(names)==len(set(names))
  assert [n for n in names if n.startswith('lib/')]==['lib/arm64-v8a/libvulkan_smoke.so']
  assert z.read('lib/arm64-v8a/libvulkan_smoke.so')==pathlib.Path(lib).read_bytes()
  assert z.read('assets/smoke.spv')==pathlib.Path(shader).read_bytes()
  assert z.read('assets/LICENSE.md')==pathlib.Path('LICENSE.md').read_bytes()
  assert z.read('assets/NOTICE.md')==pathlib.Path('NOTICE.md').read_bytes()
  assert z.read('classes.dex').startswith(b'dex\n')
  check_elf(z.read('lib/arm64-v8a/libvulkan_smoke.so'))
 print(bad);print('APK_CHECK_OK no permissions; exact arm64 library and shader')
else: raise SystemExit('unknown mode')
