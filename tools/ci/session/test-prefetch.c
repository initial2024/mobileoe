#define _DEFAULT_SOURCE
#include "mobilemoe-prefetch.c"
#include <stdio.h>
#include <fcntl.h>
#include <errno.h>
static void expect_run(const unsigned char *v,size_t n,size_t cap,size_t a,size_t len){
 size_t start,k;assert(choose_run(v,n,cap,&start,&k)==(len>0));assert(start==a&&k==len);
}
int main(void){
 size_t p=page_size();assert(p>=4096&&p<=65536);
 int64_t routes[128]={0};for(int i=0;i<8;i++)routes[2+i*17]=1;
 assert(mm_pf_next_selected(routes,2)==19);
 assert(mm_pf_next_selected(routes,19)==-1);
 assert(mm_pf_next_selected(routes,0)==-1);
 routes[2]=2;assert(mm_pf_next_selected(routes,2)==-1);routes[2]=1;
 routes[121]=0;assert(mm_pf_next_selected(routes,2)==-1);
 routes[121]=1;routes[127]=1;assert(mm_pf_next_selected(routes,2)==-1);
 puts("PASS 6 exact post-routing selection cases");
 unsigned char a[]={1,1,1},b[]={0,0,1,0,0,0,1},c[]={1,0,1,0},d[]={0,0,0,0,0};
 expect_run(a,3,4,0,0);expect_run(b,7,4,3,3);expect_run(b,7,2,0,2);expect_run(c,4,4,1,1);expect_run(d,5,2,0,2);
 char tmp[]="/tmp/mm-prefetch-XXXXXX";int fd=mkstemp(tmp);assert(fd>=0);unlink(tmp);
 size_t bytes=64*p;assert(ftruncate(fd,bytes)==0);unsigned char *buf=malloc(bytes);assert(buf);
 for(size_t i=0;i<bytes;i++)buf[i]=(unsigned char)((i*17u+19u)%251u);
 assert(pwrite(fd,buf,bytes,0)==(ssize_t)bytes);assert(fsync(fd)==0);
 // Synthetic file only: advise cold page cache, not an inference model or system-wide cache.
 (void)posix_fadvise(fd,0,bytes,POSIX_FADV_DONTNEED);
 void*m=mmap(NULL,bytes,PROT_READ,MAP_SHARED,fd,0);assert(m!=MAP_FAILED);
 uint64_t s[5];mm_pf_stats_reset();unsetenv("MOBILEMOE_EXPERT_PREFETCH");
 assert(mm_pf_register(m,bytes));assert(mm_pf_hint(m,8*p)==0);mm_pf_stats(s);assert(s[0]==0);
 setenv("MOBILEMOE_EXPERT_PREFETCH","1",1);
 assert(mm_pf_hint((void*)1,8*p)==0);assert(mm_pf_hint((void*)(UINTPTR_MAX-4),8*p)==0);
 assert(mm_pf_hint((char*)m+bytes-p,2*p)==0);mm_pf_stats(s);assert(s[0]==0);
 int r=mm_pf_hint((char*)m+123,16*p);assert(r>=0);mm_pf_stats(s);
 assert(s[0]==1&&s[1]<=1&&s[2]<=MAX_HINT&&s[4]==0&&s[1]+s[3]==1);
 assert(memcmp(m,buf,bytes)==0);
 // Cached range must be recognized, no additional hints/reads requested.
 uint64_t before=s[1];assert(mm_pf_hint(m,8*p)==0);mm_pf_stats(s);assert(s[1]==before&&s[3]>=1);
 // Register subtraction BEFORE unmap; no hint may cross the hole.
 mm_pf_subtract(m,(char*)m+20*p,4*p);assert(munmap((char*)m+20*p,4*p)==0);
 mm_pf_stats(s);uint64_t attempts=s[0];assert(mm_pf_hint((char*)m+19*p,6*p)==0);mm_pf_stats(s);assert(s[0]==attempts);
 assert(mm_pf_hint(m,8*p)>=0);assert(mm_pf_hint((char*)m+24*p,8*p)>=0);
 assert(memcmp(m,buf,20*p)==0&&memcmp((char*)m+24*p,buf+24*p,bytes-24*p)==0);
 mm_pf_remove(m);mm_pf_stats(s);attempts=s[0];assert(mm_pf_hint(m,8*p)==0);mm_pf_stats(s);assert(s[0]==attempts);
 assert(munmap(m,20*p)==0);assert(munmap((char*)m+24*p,bytes-24*p)==0);
 close(fd);free(buf);
 // Fresh sparse test file: no writes/touches before mincore, actual nonresident hints if kernel reports them.
 char sparse[]="/tmp/mm-prefetch-sparse-XXXXXX";int f2=mkstemp(sparse);assert(f2>=0);unlink(sparse);assert(ftruncate(f2,64*p)==0);
 void *cold=mmap(NULL,64*p,PROT_READ,MAP_SHARED,f2,0);assert(cold!=MAP_FAILED);assert(mm_pf_register(cold,64*p));
 unsigned char cv[64];assert(mincore(cold,64*p,cv)==0);size_t cold_pages=0;for(int i=0;i<64;i++)if(!(cv[i]&1))cold_pages++;
 mm_pf_stats_reset();int cr=mm_pf_hint(cold,64*p);assert(cr>=0);uint64_t cs[5];mm_pf_stats(cs);
 assert(cs[0]==1&&cs[1]<=1&&cs[2]<=MAX_HINT&&cs[4]==0);
 if(cold_pages==0){assert(cr==0);printf("SKIP actual WILLNEED: kernel reported all sparse pages resident\n");}
 else {assert(cr==1&&cs[1]==1&&cs[2]>0);printf("PASS actual WILLNEED syscall on sparse mmap: observed cold pages=%zu requested=%llu bytes\n",cold_pages,(unsigned long long)cs[2]);}
 for(size_t i=0;i<64*p;i++)assert(((unsigned char*)cold)[i]==0);
 mm_pf_remove(cold);assert(munmap(cold,64*p)==0);close(f2);
 char sparse2[]="/tmp/mm-prefetch-budget-XXXXXX";int f3=mkstemp(sparse2);assert(f3>=0);unlink(sparse2);assert(ftruncate(f3,64*p)==0);
 void*bc=mmap(NULL,64*p,PROT_READ,MAP_SHARED,f3,0);assert(bc!=MAP_FAILED);assert(mm_pf_register(bc,64*p));
 mm_pf_stats_reset();atomic_store(&counts[2],MAX_TURN_HINT-p);
 assert(mincore(bc,64*p,cv)==0);cold_pages=0;for(int i=0;i<64;i++)if(!(cv[i]&1))cold_pages++;
 int br=mm_pf_hint(bc,64*p);assert(br>=0);mm_pf_stats(cs);
 if(cold_pages){assert(br==1&&cs[2]==MAX_TURN_HINT);uint64_t prev=cs[0];assert(mm_pf_hint(bc,64*p)==0);mm_pf_stats(cs);assert(cs[0]==prev);puts("PASS per-turn budget clamps actual hint to final page then skips call");}
 else puts("SKIP actual budget clamp: sparse pages already resident");
 mm_pf_remove(bc);assert(munmap(bc,64*p)==0);close(f3);
 printf("PASS 5 exact run-selection cases; actual read-only MAP_SHARED file/mincore, bytes exact, disabled/unregistered/overflow/edge/hole/remove gates; attempts=%llu hinted=%llu bytes=%llu resident=%llu errors=%llu\n",(unsigned long long)s[0],(unsigned long long)s[1],(unsigned long long)s[2],(unsigned long long)s[3],(unsigned long long)s[4]);
}
