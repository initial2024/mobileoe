#!/usr/bin/env python3
"""Verify exact V2.6 CI archive; reuse only immutable native bytes, no model or key."""
import hashlib,io,pathlib,runpy,sys,zipfile
ROOT=pathlib.Path.cwd();HASH=lambda b:hashlib.sha256(b).hexdigest()
EXPECTED_ZIP='f4bbe4c02959b3659545344f9f6c1be87cc3904b49024738f88cfd2b8c194e73'
APK='MobileMoEChat-V2.6-research-unsigned-arm64.apk'; MACHINE='2e3510759d23300dfeabefdd80eaeef28313ec9c749de24ae960ba8a35d5a941'
PTE='983f885a7f24441b7c1641fe9b0f08c10125b81a608e95847e39cf52b92c19d3'; GGUF='632a549d9d644616214aeb47d15b07608ebcbb4d55bc4768e69ea105ef4289ff'
SELF='f9c5abcd41e9c5b213685fd391f79a78e357bfc483abe84cbcd5730a8299316a'
def inspect(blob,elf):
    assert len(blob)==26311547 and HASH(blob)==EXPECTED_ZIP,'V2.6 archive mismatch'
    with zipfile.ZipFile(io.BytesIO(blob)) as z:
        assert set(z.namelist())=={APK,'VERIFY.txt','SHA256SUMS','mobilemoe-flat-selftest-arm64'} and len(z.namelist())==4 and z.testzip() is None
        apk=z.read(APK);selftest=z.read('mobilemoe-flat-selftest-arm64');verify=z.read('VERIFY.txt')
        assert len(apk)==25145538 and HASH(apk)=='00eb7aa7e617d7454c7e4007985d667f65721f970c3e0230bd04b372d3076204'
        assert HASH(selftest)==SELF and HASH(verify)=='82b8570cea0e159e36e7f8cff5bc5c44a22a4eeaa2deedacf0a0ae96c9a3bf85'
        assert b'source_commit=9789347cbc27e56ac487273e1d4511d5caaa47ff' in verify and b'no_ci_signing_key=true' in verify
    elf(selftest)
    files={}
    with zipfile.ZipFile(io.BytesIO(apk)) as z:
        assert len(z.namelist())==len(set(z.namelist())) and z.testzip() is None
        for name,h in [('libllama_main.so',PTE),('libllama_gguf.so',GGUF),('libllama_machine.so',MACHINE)]:
            raw=z.read('lib/arm64-v8a/'+name);assert HASH(raw)==h;elf(raw)
            if name!='libllama_main.so':files['app/src/main/jniLibs/arm64-v8a/'+name]=raw
        for name in ['MACHINE_SHA256','MACHINE_SOURCE.txt','vendor/cpp-httplib/LICENSE']:
            path='assets/gguf/'+name;files['app/src/main/'+path]=z.read(path)
        assert files['app/src/main/assets/gguf/MACHINE_SHA256'].decode().strip()==MACHINE
        assert b'build_repository_commit=9789347cbc27e56ac487273e1d4511d5caaa47ff' in files['app/src/main/assets/gguf/MACHINE_SOURCE.txt']
    return files,selftest
if __name__=='__main__':
    mode=sys.argv[1];assert mode in ['verify','materialize'];elf=runpy.run_path('tools/ci/session/verify-apk.py')['elf'];blob=pathlib.Path(sys.argv[2]).read_bytes()
    files,selftest=inspect(blob,elf)
    # Mutating a single byte must fail the archive digest gate before any output.
    try:inspect(blob[:-1]+bytes([blob[-1]^1]),elf)
    except AssertionError:pass
    else:raise AssertionError('corrupt archive accepted')
    if mode=='materialize':
        p=ROOT/'app/src/main/jniLibs/arm64-v8a/libllama_main.so';assert HASH(p.read_bytes())==PTE
        target=pathlib.Path(sys.argv[3]);assert not target.exists()
        for n,d in files.items():
            p=ROOT/n;assert not p.exists(),n
        for n,d in files.items():
            p=ROOT/n;p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(d)
            if n.endswith('.so'):p.chmod(0o755)
        target.mkdir();(target/'mobilemoe-flat-selftest').write_bytes(selftest);(target/'mobilemoe-flat-selftest').chmod(0o755)
    print('PASS exact V2.6 native binaries retained; no native rebuild')
    print('PASS archive digest, 3 APK runner hashes/ARM64 ELF16KiB/Bionic, selftest and immutable receipt; corrupted archive rejected')
