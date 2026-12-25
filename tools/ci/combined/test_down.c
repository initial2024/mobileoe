#define _DEFAULT_SOURCE
#include "mobilemoe-prefetch.c"
#include <fcntl.h>
#include <stdio.h>
#include <inttypes.h>
#include <time.h>
static void *map(size_t len,int *fd){char name[]="/tmp/mm-down-XXXXXX";*fd=mkstemp(name);assert(*fd>=0);unlink(name);assert(!ftruncate(*fd,len));void*p=mmap(NULL,len,PROT_READ,MAP_SHARED,*fd,0);assert(p!=MAP_FAILED);return p;}
int main(void){size_t p=page_size(),gs=1022208,ds=1115136,gb=gs*128,db=ds*128,bytes=gb+db+4*p;int fd;char*m=map(bytes,&fd),*gate=m+p,*down=gate+gb+p;int64_t routes[128]={0};for(int i=0;i<8;i++)routes[2+17*i]=1;
 unsetenv("MOBILEMOE_EXPERT_DOWN_PREFETCH");unsetenv("MOBILEMOE_EXPERT_PREFETCH");unsetenv("MOBILEMOE_EXPERT_HOT_FIRST");assert(!mm_pf_down_enabled()&&!mm_pf_enabled());assert(mm_pf_register(m,bytes));assert(!mm_pf_down_register(gate,gs,down,ds));assert(!mm_pf_down_hint(gate,gs,routes));
 setenv("MOBILEMOE_EXPERT_DOWN_PREFETCH","1",1);assert(mm_pf_down_enabled()&&mm_pf_enabled());setenv("MOBILEMOE_EXPERT_HOT_FIRST","1",1);assert(!mm_pf_down_enabled()&&!mm_pf_hot_enabled()&&!mm_pf_enabled());unsetenv("MOBILEMOE_EXPERT_HOT_FIRST");setenv("MOBILEMOE_EXPERT_PREFETCH","1",1);assert(!mm_pf_down_enabled());unsetenv("MOBILEMOE_EXPERT_PREFETCH");
 assert(!mm_pf_down_register(gate,0,down,ds));assert(!mm_pf_down_register(gate,gs,gate+1,ds));assert(!mm_pf_down_register((void*)(UINTPTR_MAX-100),gs,down,ds));assert(!mm_pf_down_register(gate,gs,m+bytes-p,ds));
 int fd2;char*m2=map(bytes,&fd2);assert(mm_pf_register(m2,bytes));assert(!mm_pf_down_register(gate,gs,m2+p,ds));mm_pf_remove(m2);assert(!munmap(m2,bytes));close(fd2);
 assert(mm_pf_down_register(gate,gs,down,ds));assert(mm_pf_down_register(gate,gs,down,ds));
 unsigned char vec[]={1,0,0,1,0,0,0};size_t st,n;assert(first_run(vec,7,3,&st,&n)&&st==1&&n==2);assert(first_run(vec,7,1,&st,&n)&&st==1&&n==1);unsigned char h[]={1,1};assert(!first_run(h,2,1,&st,&n));
 uint64_t stat[5];mm_pf_stats_reset();assert(!mm_pf_down_hint(gate+1,gs,routes));assert(!mm_pf_down_hint(gate,gs+1,routes));routes[2]=2;assert(!mm_pf_down_hint(gate,gs,routes));routes[2]=1;routes[121]=0;assert(!mm_pf_down_hint(gate,gs,routes));routes[121]=1;mm_pf_down_stats(stat);assert(stat[0]==0);
 // Observe actual mincore on first two already-selected target slabs; synthetic holes are not disk I/O.
 size_t cold=0;for(int e=2;e<=19;e+=17){uintptr_t lo,hi;assert(inward((uintptr_t)down+(size_t)e*ds,ds,p,&lo,&hi));unsigned char v[CAP_PAGES];assert(!mincore((void*)lo,hi-lo,v));for(size_t i=0;i<(hi-lo)/p;i++)cold+=!(v[i]&1);}
 int rc=mm_pf_down_hint(gate,gs,routes);assert(rc>=0);mm_pf_down_stats(stat);assert(stat[0]==1&&stat[1]>=1&&stat[1]<=2&&stat[2]<=1&&stat[3]<=MAX_DOWN_HINT&&stat[4]==0);if(cold){assert(rc==1&&stat[2]==1&&stat[3]>0);printf("PASS actual mapped cold down hint: %" PRIu64 " bytes\n",stat[3]);}else printf("SKIP actual cold hint: all pages resident\n");
 volatile unsigned char sum=0;for(size_t i=0;i<ds;i+=p)sum^=(unsigned char)down[2*ds+i];assert(sum==0);
 // Same owner but conflicting partner must be marked invalid until owner lifecycle changes.
 assert(!mm_pf_down_register(gate,gs,down+p,ds));assert(!mm_pf_down_register(gate,gs,down,ds));assert(!mm_pf_down_hint(gate,gs,routes));
 mm_pf_remove(m);assert(mm_pf_register(m,bytes));assert(mm_pf_down_register(gate,gs,down,ds));
 // A subtraction anywhere loses the peer association before actual unmap.
 mm_pf_subtract(m,m,p);assert(!munmap(m,p));assert(!mm_pf_down_hint(gate,gs,routes));assert(mm_pf_down_register(gate,gs,down,ds));
 // Turn cap strictly enforced even if valid cold range exists.
 atomic_store(&down_counts[3],MAX_DOWN_TURN);mm_pf_down_stats(stat);uint64_t prev=stat[0];assert(!mm_pf_down_hint(gate,gs,routes));mm_pf_down_stats(stat);assert(stat[0]==prev&&stat[3]==MAX_DOWN_TURN);
 mm_pf_remove(m);assert(!mm_pf_down_hint(gate,gs,routes));assert(!mm_pf_down_register(gate,gs,down,ds));assert(!munmap(m+p,bytes-p));close(fd);
 printf("PASS default-off/exclusive flags, wrong owner, overlap, invalid route, stride/overflow, idempotent+conflict tombstone, unmap/subtraction lifetime, real mincore and total cap\n");return 0;}
