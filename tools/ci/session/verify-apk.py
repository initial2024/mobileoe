import hashlib,io,os,pathlib,re,struct,subprocess,sys,tarfile,zipfile
PTE='983f885a7f24441b7c1641fe9b0f08c10125b81a608e95847e39cf52b92c19d3'
GGUF='632a549d9d644616214aeb47d15b07608ebcbb4d55bc4768e69ea105ef4289ff'
def sha(b):return hashlib.sha256(b).hexdigest()
def elf(b):
    assert b[:6]==b'\x7fELF\x02\x01' and struct.unpack_from('<HH',b,16)==(3,183),'AArch64 PIE'
    off=struct.unpack_from('<Q',b,32)[0];ent,num=struct.unpack_from('<HH',b,54)
    loads=0;interp=False
    for i in range(num):
        x=struct.unpack_from('<IIQQQQQQ',b,off+i*ent)
        if x[0]==1:
            loads+=1; assert x[7]>=16384 and x[2]%16384==x[3]%16384,'ELF 16KiB'
        if x[0]==3:
            assert b[x[2]:x[2]+x[5]].rstrip(b'\0')==b'/system/bin/linker64','Bionic'
            interp=True
    assert loads and interp
def materialize(zpath,dst):
    zbytes=pathlib.Path(zpath).read_bytes()
    assert len(zbytes)==3351351 and sha(zbytes)=='6c5a1306d4050f4bd69875aba4b3c1cec20244cd401f102d82d2a7abc0376bbf'
    with zipfile.ZipFile(io.BytesIO(zbytes)) as z:
        assert z.testzip() is None
        data=z.read('mobilemoe-defer-mmap-b9590-android-arm64.tar.gz')
    assert len(data)==3345521 and sha(data)=='9ef2d456b25432392697a98907dca7abe96dde1137d12adcea5eb5ad9aec1085'
    with tarfile.open(fileobj=io.BytesIO(data),mode='r:gz') as t:
        m=t.getmember('runner/llama-cli')
        assert m.isfile() and m.size==8163600
        b=t.extractfile(m).read()
    assert sha(b)==GGUF;elf(b)
    p=pathlib.Path(dst);assert not p.exists()
    p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(b);p.chmod(0o755)
    print('PASS prior runner ZIP/TAR/binary digest, ELF align, materialized exact bytes')
def apk(path,aapt):
    path=str(path); p=pathlib.Path(path)
    assert p.stat().st_size<100_000_000,'artifact size gate'
    with zipfile.ZipFile(path) as z:
        assert z.testzip() is None
        names=z.namelist()
        assert any(n.startswith('classes') and n.endswith('.dex') for n in names)
        dex=b''.join(z.read(n) for n in names if re.fullmatch(r'classes(?:[0-9]+)?\.dex',n))
        assert all(mark in dex for mark in [b'--swa-full',b'prior_prompt_common',b'prior_prompt_tokens',b'UserBubble',b'AssistantBubble',b'MOBILEMOE_IQ2_FUSED',b'iq2_fused',b'ngram-simple',b'setText',b'gguf-catalog-v1',b'gguf_profile_v1_',b'gguf-conversation-v1-',b'local-home',b'Reply with exactly the digit 1'])
        assert all(mark.encode('utf-8') in dex for mark in ['ResearchPanel','完成 · 自动保存','短推理验证','查看详情 / 性能数据'])
        print('PASS compiled DEX full-SWA guard, raw prefix, bubble and responsive panel markers')
        assert all(n.startswith('lib/arm64-v8a/') for n in names if n.startswith('lib/') and n.endswith('.so'))
        assert not any(n.lower().endswith(('.gguf','.pte','.ptd','.safetensors')) for n in names)
        for name,digest,size in [('libllama_main.so',PTE,8835232),('libllama_gguf.so',GGUF,8163600)]:
            b=z.read('lib/arm64-v8a/'+name);assert len(b)==size and sha(b)==digest;elf(b)
            print('PASS',name,size,digest,'AArch64 PIE 16KiB Bionic')
        receipt=z.read('assets/gguf/MACHINE_SHA256').decode('ascii').strip()
        assert receipt=='2e3510759d23300dfeabefdd80eaeef28313ec9c749de24ae960ba8a35d5a941'
        machine=z.read('lib/arm64-v8a/libllama_machine.so')
        assert 1_000_000<len(machine)<25_000_000 and sha(machine)==receipt
        assert receipt==pathlib.Path('app/src/main/assets/gguf/MACHINE_SHA256').read_text().strip()
        assert all(x in machine for x in [b'MOBILEMOE_MACHINE',b'MMOE_JSON',b'MOBILEMOE_DEFER_MMAP',b'dropped_pairs',b'prior_prompt_common',b'prior_prompt_tokens',b'MOBILEMOE_IQ2_FUSED',b'iq2_fused'])
        elf(machine)
        assert z.read('assets/gguf/machine-cli.patch')==pathlib.Path('tools/ci/session/machine-cli.patch').read_bytes()
        assert z.read('assets/gguf/prefetch-after-v24.patch')==pathlib.Path('tools/ci/session/prefetch-after-v24.patch').read_bytes()
        assert z.read('assets/gguf/profile-split-after-prefetch.patch')==pathlib.Path('tools/ci/session/profile-split-after-prefetch.patch').read_bytes()
        assert z.read('assets/gguf/flat-expert-queue.patch')==pathlib.Path('tools/ci/session/flat-expert-queue.patch').read_bytes()
        assert z.read('assets/gguf/profile-snapshot.patch')==pathlib.Path('tools/ci/session/profile-snapshot.patch').read_bytes()
        assert z.read('assets/gguf/iq2-fused.patch')==pathlib.Path('tools/ci/session/iq2-fused.patch').read_bytes()
        assert b'd2462f8f7ac6d80070a587ffebf6cd73730f4280' in z.read('assets/gguf/MACHINE_SOURCE.txt')
        print('PASS persistent machine runner',len(machine),receipt,'AArch64 PIE 16KiB Bionic')
        for n in ['LICENSE-upstream','vendor-cpp-httplib-LICENSE','SOURCE.txt','NOTICE.txt','LICENSE-experimental.md','defer-mmap.patch']:
            assert 'assets/gguf/'+n in names,n
    badging=subprocess.check_output([aapt,'dump','badging',path],text=True)
    assert "package: name='app.mobilemoe.chat.v2research'" in badging,badging[:2000]
    assert "versionCode='7'" in badging and "versionName='2.7.0-research.1'" in badging
    assert "native-code: 'arm64-v8a'" in badging
    perms=subprocess.check_output([aapt,'dump','permissions',path],text=True)
    assert 'android.permission.INTERNET' not in perms and 'android.permission.RECORD_AUDIO' not in perms,perms
    tree=subprocess.check_output([aapt,'dump','xmltree',path,'AndroidManifest.xml'],text=True)
    lines=tree.splitlines();found=False
    for i,line in enumerate(lines):
        if 'android:name' in line and 'OrbitAssistActivity' in line:
            block=lines[i+1:i+15]
            exp=[v for v in block if 'android:exported' in v]
            assert exp and any(re.search(r'\(type 0x12\)0x0(?:\s|$)',v) for v in exp),exp
            found=True
    assert found,'Orbit manifest entry missing'
    print('PASS isolated package/version, ABI, no model or network/microphone permissions, Orbit nonexported, licenses',p.stat().st_size)
if __name__=='__main__':
    mode=sys.argv[1]
    if mode=='materialize':materialize(*sys.argv[2:])
    elif mode=='apk':apk(*sys.argv[2:])
    else:raise ValueError(mode)
