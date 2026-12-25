#define _DEFAULT_SOURCE
#include "mobilemoe-prefetch.h"
#include <assert.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

#define CAP_REGIONS 128
#define CAP_PAGES 512
#define MAX_HINT (512u*1024u)
#define MAX_RANGE (2u*1024u*1024u)
#define MAX_TURN_HINT (512ull*1024ull*1024ull)
struct range { uintptr_t owner, lo, hi; };
static struct range regions[CAP_REGIONS];
static pthread_mutex_t lock=PTHREAD_MUTEX_INITIALIZER;
static atomic_uint_fast64_t counts[5];
int mm_pf_enabled(void){const char*p=getenv("MOBILEMOE_EXPERT_PREFETCH");return p&&strcmp(p,"1")==0;}
void mm_pf_stats_reset(void){for(int i=0;i<5;i++)atomic_store(&counts[i],0);}
void mm_pf_stats(uint64_t out[5]){for(int i=0;i<5;i++)out[i]=atomic_load(&counts[i]);}
static size_t page_size(void){long p=sysconf(_SC_PAGESIZE);return p>0&&(p&(p-1))==0?(size_t)p:0;}
static int inward(uintptr_t a,size_t size,size_t p,uintptr_t*lo,uintptr_t*hi){
 if(!p||!size||a>UINTPTR_MAX-size||a>UINTPTR_MAX-(p-1))return 0;
 *lo=(a+p-1)&~(uintptr_t)(p-1);*hi=(a+size)&~(uintptr_t)(p-1);return *hi>*lo;
}
static void remove_locked(uintptr_t owner){for(int i=0;i<CAP_REGIONS;i++)if(regions[i].owner==owner)regions[i]=(struct range){0};}
int mm_pf_register(void *owner,size_t size){
 uintptr_t lo,hi,a=(uintptr_t)owner;size_t p=page_size();
 if(!a||!inward(a,size,p,&lo,&hi))return 0;
 pthread_mutex_lock(&lock);
 remove_locked(a);int slot=-1;
 for(int i=0;i<CAP_REGIONS;i++){
  if(!regions[i].owner){if(slot<0)slot=i;continue;}
  if(regions[i].lo<hi&&lo<regions[i].hi){pthread_mutex_unlock(&lock);return 0;}
 }
 if(slot>=0)regions[slot]=(struct range){a,lo,hi};
 pthread_mutex_unlock(&lock);return slot>=0;
}
void mm_pf_remove(void *owner){pthread_mutex_lock(&lock);remove_locked((uintptr_t)owner);pthread_mutex_unlock(&lock);}
void mm_pf_subtract(void*owner,void*addr,size_t size){
 uintptr_t o=(uintptr_t)owner,lo=(uintptr_t)addr,hi;
 if(!o)return;
 pthread_mutex_lock(&lock);
 size_t p=page_size();
 // Original llama unmap ranges are page-aligned. Any mismatch disables owner.
 if(!p||!size||lo>UINTPTR_MAX-size||lo%p||size%p){remove_locked(o);goto done;}
 hi=lo+size;
 for(int i=0;i<CAP_REGIONS;i++){
  struct range r=regions[i];if(r.owner!=o||r.lo>=hi||r.hi<=lo)continue;
  if(r.lo<lo&&r.hi>hi){
   int slot=-1;for(int j=0;j<CAP_REGIONS;j++)if(!regions[j].owner){slot=j;break;}
   if(slot<0){remove_locked(o);goto done;}
   regions[i].hi=lo;regions[slot]=(struct range){o,hi,r.hi};
  }else if(r.lo<lo)regions[i].hi=lo;
  else if(r.hi>hi)regions[i].lo=hi;
  else regions[i]=(struct range){0};
 }
done:pthread_mutex_unlock(&lock);
}
static int choose_run(const unsigned char *resident,size_t n,size_t cap,size_t *start,size_t *count){
 *start=0;*count=0;
 for(size_t i=0;i<n;){
  if(resident[i]&1){i++;continue;}
  size_t a=i;while(i<n&&!(resident[i]&1))i++;
  size_t k=i-a;if(k>cap)k=cap;
  if(k>*count){*start=a;*count=k;}
 }
 return *count>0;
}
int mm_pf_next_selected(const int64_t counts[128],int current){
 int n=0,first=-1,next=-1;
 for(int i=0;i<128;i++){
  if(counts[i]==0)continue;
  if(counts[i]!=1)return -1;
  if(n==0)first=i;
  else if(n==1)next=i;
  n++;
 }
 return n==8&&first==current?next:-1;
}
int mm_pf_hint(const void*addr,size_t size){
 if(!mm_pf_enabled())return 0;
 uintptr_t lo,hi;size_t p=page_size();
 if(size>MAX_RANGE||!inward((uintptr_t)addr,size,p,&lo,&hi))return 0;
 size_t n=(hi-lo)/p,cap=MAX_HINT/p;
 if(!n||n>CAP_PAGES||!cap)return 0;
 pthread_mutex_lock(&lock);
 int valid=0;for(int i=0;i<CAP_REGIONS;i++)if(regions[i].owner&&lo>=regions[i].lo&&hi<=regions[i].hi){valid=1;break;}
 if(!valid){pthread_mutex_unlock(&lock);return 0;}
 uint64_t used=atomic_load(&counts[2]);if(used>=MAX_TURN_HINT||MAX_TURN_HINT-used<p){pthread_mutex_unlock(&lock);return 0;}
 size_t remain=(size_t)((MAX_TURN_HINT-used)/p);if(cap>remain)cap=remain;
 atomic_fetch_add(&counts[0],1);
 unsigned char vec[CAP_PAGES];int ret=0;
 if(mincore((void*)lo,hi-lo,vec)){atomic_fetch_add(&counts[4],1);ret=-1;goto done;}
 size_t start,k;
 if(!choose_run(vec,n,cap,&start,&k)){atomic_fetch_add(&counts[3],1);goto done;}
 // One advisory call at most, longest genuinely nonresident run, <=512KiB.
 if(madvise((void*)(lo+start*p),k*p,MADV_WILLNEED)){atomic_fetch_add(&counts[4],1);ret=-1;goto done;}
 atomic_fetch_add(&counts[1],1);atomic_fetch_add(&counts[2],k*p);ret=1;
done:pthread_mutex_unlock(&lock);return ret;
}
