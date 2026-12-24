from pathlib import Path
import subprocess
orig=Path('original/src/llama-mmap.cpp').read_text()
mod=Path('patched/src/llama-mmap.cpp').read_text()
assert mod.count('MOBILEMOE_DEFER_MMAP')==1
assert mod.count('if (!defer && posix_fadvise')==1
assert mod.count('if (prefetch) { flags |= MAP_POPULATE; }')==1
assert mod.count('if (prefetch > 0)')==orig.count('if (prefetch > 0)')
start=mod.index('    impl(struct llama_file * file, size_t prefetch, bool numa) {')
end=mod.index('\n    static void align_range', start)
constructor=mod[start:end]
prefix=r'''
#include <sys/mman.h>
#include <fcntl.h>
#include <unistd.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cerrno>
#include <stdexcept>
#include <string>
#include <algorithm>
#include <vector>
#include <cassert>
#include <utility>
static int observed_flags=0, fadvise_calls=0, willneed_calls=0;
static void * trace_map(void * a,size_t n,int p,int flags,int fd,off_t offset) {
    observed_flags=flags;
    return ::mmap(a,n,p,flags,fd,offset);
}
static int trace_fadvise(int fd,off_t a,off_t b,int advice) {
    if(advice==POSIX_FADV_SEQUENTIAL) ++fadvise_calls;
    return ::posix_fadvise(fd,a,b,advice);
}
static int trace_madvise(void * p,size_t n,int advice) {
    if(advice==POSIX_MADV_WILLNEED) ++willneed_calls;
    return ::posix_madvise(p,n,advice);
}
struct llama_file { int fd; size_t size(){return 1048576;} int file_id(){return fd;} };
static std::string format(const char*,const char* e){return e;}
#define mmap trace_map
#define posix_fadvise trace_fadvise
#define posix_madvise trace_madvise
#define LLAMA_LOG_WARN(...) do {} while(0)
struct impl {
  size_t size; void * addr; std::vector<std::pair<size_t,size_t>> mapped_fragments;
'''
suffix=r'''
  ~impl(){munmap(addr,size);}
};
#undef mmap
#undef posix_fadvise
#undef posix_madvise
int main() {
  char path[]="fixture-XXXXXX"; int fd=mkstemp(path); assert(fd>=0); unlink(path);
  std::vector<unsigned char> bytes(1048576); for(size_t i=0;i<bytes.size();i++) bytes[i]=(unsigned char)(i*13+7);
  assert(write(fd,bytes.data(),bytes.size())==(ssize_t)bytes.size());
  llama_file f{fd};
  auto run=[&](const char * setting, bool numa, size_t prefetch,bool expect) {
    if(setting) setenv("MOBILEMOE_DEFER_MMAP",setting,1); else unsetenv("MOBILEMOE_DEFER_MMAP");
    observed_flags=fadvise_calls=willneed_calls=0;
    impl m(&f,prefetch,numa);
    assert((observed_flags&MAP_SHARED)!=0);
    assert(((observed_flags&MAP_POPULATE)!=0)==expect);
    assert(willneed_calls==(expect?1:0));
    assert(fadvise_calls==((setting&&strcmp(setting,"1")==0)?0:1));
    assert(memcmp(m.addr,bytes.data(),bytes.size())==0);
    std::printf("PASS setting=%s numa=%d prefetch=%zu MAP_POPULATE=%d WILLNEED=%d byte_parity=yes\n",setting?setting:"unset",numa,prefetch,!!(observed_flags&MAP_POPULATE),willneed_calls);
  };
  run(nullptr,false,(size_t)-1,true);
  run("0",false,(size_t)-1,true);
  run("junk",false,(size_t)-1,true);
  run("1",false,(size_t)-1,false);
  run(nullptr,true,(size_t)-1,false);
  run("1",true,(size_t)-1,false);
  run(nullptr,false,0,false);
  close(fd);
}
'''
Path('constructor_test.cpp').write_text(prefix+constructor+suffix)
subprocess.run(['g++','-std=c++17','-Wall','-Wextra','-Werror','constructor_test.cpp','-o','constructor-test'],check=True)
subprocess.run(['./constructor-test'],check=True)
