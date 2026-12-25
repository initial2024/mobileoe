#define _DEFAULT_SOURCE
#include "mobilemoe-prefetch.h"
#include "mobilemoe-experiment.h"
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
#define CAP_DOWN_PAIRS 64
#define MAX_DOWN_HINT (256u*1024u)
#define MAX_DOWN_TURN (128ull*1024ull*1024ull)
struct range { uintptr_t owner, lo, hi; };
static struct range regions[CAP_REGIONS];
struct down_pair { uintptr_t owner,gate,down; size_t gate_stride,down_stride; };
static struct down_pair down_pairs[CAP_DOWN_PAIRS];
static pthread_mutex_t lock=PTHREAD_MUTEX_INITIALIZER;
static atomic_uint_fast64_t counts[5], pair_counts[2], down_counts[5];
int mm_pf_down_enabled(void){return mm_experiment_mode_get()==MM_EXP_DOWN;}
int mm_pf_hot_enabled(void){return mm_experiment_mode_get()==MM_EXP_HOT;}
int mm_pf_enabled(void){enum mm_experiment_mode mode=mm_experiment_mode_get();return mode==MM_EXP_LEGACY||mode==MM_EXP_HOT||mode==MM_EXP_DOWN;}
void mm_pf_stats_reset(void){for(int i=0;i<5;i++)atomic_store(&counts[i],0);for(int i=0;i<2;i++)atomic_store(&pair_counts[i],0);for(int i=0;i<5;i++)atomic_store(&down_counts[i],0);}
void mm_pf_down_stats(uint64_t out[5]){for(int i=0;i<5;i++)out[i]=atomic_load(&down_counts[i]);}
void mm_pf_pair_stats(uint64_t out[2]){for(int i=0;i<2;i++)out[i]=atomic_load(&pair_counts[i]);}
void mm_pf_stats(uint64_t out[5]){for(int i=0;i<5;i++)out[i]=atomic_load(&counts[i]);}
static size_t page_size(void){long p=sysconf(_SC_PAGESIZE);return p>0&&(p&(p-1))==0?(size_t)p:0;}
static int inward(uintptr_t a,size_t size,size_t p,uintptr_t*lo,uintptr_t*hi){
 if(!p||!size||a>UINTPTR_MAX-size||a>UINTPTR_MAX-(p-1))return 0;
 *lo=(a+p-1)&~(uintptr_t)(p-1);*hi=(a+size)&~(uintptr_t)(p-1);return *hi>*lo;
}
static void remove_down_locked(uintptr_t owner){for(int i=0;i<CAP_DOWN_PAIRS;i++)if(down_pairs[i].owner==owner)down_pairs[i]=(struct down_pair){0};}
static void remove_locked(uintptr_t owner){for(int i=0;i<CAP_REGIONS;i++)if(regions[i].owner==owner)regions[i]=(struct range){0};remove_down_locked(owner);}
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
 // Invalidate all peer bindings for this owner before any mapping subtraction.
 remove_down_locked(o);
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
// Caller performs the advisory hint AFTER publishing the common schedule at
// the existing compute barrier. Workers already execute the resident expert.
static int registered(uintptr_t lo,uintptr_t hi){
 for(int i=0;i<CAP_REGIONS;i++)if(regions[i].owner&&lo>=regions[i].lo&&hi<=regions[i].hi)return 1;
 return 0;
}
static int swap_for_residency(size_t hot1,size_t n1,size_t hot2,size_t n2){
 if(!n1||!n2||hot1>n1||hot2>n2||n1>CAP_PAGES||n2>CAP_PAGES)return 0;
 // Second >=75% resident and at least 25 percentage points hotter, conservatively.
 return 4*hot2>=3*n2 && 4*(hot2*n1)>=4*(hot1*n2)+n1*n2;
}
int mm_pf_pair_prepare(const int64_t routes[128],const void*base,size_t stride,struct mm_pf_pair*out){
 if(!out)return 0;
 *out=(struct mm_pf_pair){-1,-1,0};
 if(!routes||!base||!mm_pf_hot_enabled()||!stride||stride>MAX_RANGE)return 0;
 int first=-1,second=-1,n=0;
 for(int i=0;i<128;i++){
  if(!routes[i])continue;
  if(routes[i]!=1||n>=8)return 0;
  if(n==0)first=i;else if(n==1)second=i;n++;
 }
 if(n!=8)return 0;
 uintptr_t a=(uintptr_t)base,lo1,hi1,lo2,hi2;size_t p=page_size();
 if((size_t)second>(UINTPTR_MAX-a)/stride || !inward(a+(size_t)first*stride,stride,p,&lo1,&hi1) || !inward(a+(size_t)second*stride,stride,p,&lo2,&hi2))return 0;
 size_t n1=(hi1-lo1)/p,n2=(hi2-lo2)/p;
 if(!n1||!n2||n1>CAP_PAGES||n2>CAP_PAGES||hi1>lo2)return 0;
 pthread_mutex_lock(&lock);
 if(!registered(lo1,hi1)||!registered(lo2,hi2)){pthread_mutex_unlock(&lock);return 0;}
 unsigned char v1[CAP_PAGES],v2[CAP_PAGES];
 if(mincore((void*)lo1,hi1-lo1,v1)||mincore((void*)lo2,hi2-lo2,v2)){pthread_mutex_unlock(&lock);return 0;}
 size_t hot1=0,hot2=0;for(size_t i=0;i<n1;i++)hot1+=(v1[i]&1)!=0;for(size_t i=0;i<n2;i++)hot2+=(v2[i]&1)!=0;
 int sw=swap_for_residency(hot1,n1,hot2,n2);
 *out=(struct mm_pf_pair){first,second,sw};atomic_fetch_add(&pair_counts[0],1);if(sw)atomic_fetch_add(&pair_counts[1],1);
 pthread_mutex_unlock(&lock);return 1;
}
// Full tensors are only recorded if known original regions share one owner.
// No name-based matching, graph dependency, weight copying or expert prediction.
static uintptr_t owner_for(uintptr_t lo,uintptr_t hi){
 for(int i=0;i<CAP_REGIONS;i++)if(regions[i].owner&&lo>=regions[i].lo&&hi<=regions[i].hi)return regions[i].owner;
 return 0;
}
static int tensor_bounds(uintptr_t a,size_t stride,size_t pg,uintptr_t *lo,uintptr_t *hi){
 if(!a||!stride||stride>MAX_RANGE||stride>SIZE_MAX/128)return 0;
 return inward(a,128*stride,pg,lo,hi);
}
int mm_pf_down_register(const void *gate,size_t gs,const void *down,size_t ds){
 if(!mm_pf_down_enabled())return 0;
 uintptr_t g=(uintptr_t)gate,d=(uintptr_t)down,glo,ghi,dlo,dhi;size_t pg=page_size();
 if(!tensor_bounds(g,gs,pg,&glo,&ghi)||!tensor_bounds(d,ds,pg,&dlo,&dhi)||g==d)return 0;
 // Raw spans must be disjoint, including partial edge pages; overflow checked by bounds above.
 if(g<d+128*ds&&d<g+128*gs)return 0;
 pthread_mutex_lock(&lock);
 uintptr_t owner=owner_for(glo,ghi);if(!owner||owner_for(dlo,dhi)!=owner){pthread_mutex_unlock(&lock);return 0;}
 int slot=-1;
 for(int i=0;i<CAP_DOWN_PAIRS;i++){
  if(!down_pairs[i].owner){if(slot<0)slot=i;continue;}
  if(down_pairs[i].gate==g){
   struct down_pair q=down_pairs[i];int same=q.owner==owner&&q.down==d&&q.gate_stride==gs&&q.down_stride==ds;
   // Conflict fails closed; no silently replacing an existing trusted association.
   if(!same)down_pairs[i].down=0;
   pthread_mutex_unlock(&lock);return same;
  }
 }
 if(slot>=0)down_pairs[slot]=(struct down_pair){owner,g,d,gs,ds};
 pthread_mutex_unlock(&lock);return slot>=0;
}
// Prefer the earliest nonresident run (CPU down starts at low row chunks), not a long later run.
static int first_run(const unsigned char *resident,size_t n,size_t cap,size_t *start,size_t *number){
 *start=*number=0;size_t i=0;while(i<n&&(resident[i]&1))i++;if(i==n)return 0;*start=i;while(i<n&&!(resident[i]&1)&&i-*start<cap)i++;*number=i-*start;return *number>0;
}
int mm_pf_down_hint(const void *gate,size_t gs,const int64_t routes[128]){
 if(!mm_pf_down_enabled()||!gate||!routes)return 0;
 int selected[2]={-1,-1},n=0;for(int i=0;i<128;i++){if(!routes[i])continue;if(routes[i]!=1||n>=8)return 0;if(n<2)selected[n]=i;n++;}if(n!=8)return 0;
 pthread_mutex_lock(&lock);struct down_pair pair={0};for(int i=0;i<CAP_DOWN_PAIRS;i++)if(down_pairs[i].owner&&down_pairs[i].gate==(uintptr_t)gate&&down_pairs[i].gate_stride==gs){pair=down_pairs[i];break;}
 uintptr_t glo,ghi,dlo,dhi;size_t pg=page_size(),cap=MAX_DOWN_HINT/(pg?pg:1);int result=0;
 if(!pair.owner||!cap||!tensor_bounds(pair.gate,pair.gate_stride,pg,&glo,&ghi)||!tensor_bounds(pair.down,pair.down_stride,pg,&dlo,&dhi)||owner_for(glo,ghi)!=pair.owner||owner_for(dlo,dhi)!=pair.owner)goto done;
 uint64_t used=atomic_load(&down_counts[3]);if(used>=MAX_DOWN_TURN||MAX_DOWN_TURN-used<pg)goto done;
 size_t remain=(size_t)((MAX_DOWN_TURN-used)/pg);if(cap>remain)cap=remain;
 atomic_fetch_add(&down_counts[0],1);
 for(int i=0;i<2;i++){
  uintptr_t lo,hi; if(!inward(pair.down+(size_t)selected[i]*pair.down_stride,pair.down_stride,pg,&lo,&hi)||owner_for(lo,hi)!=pair.owner)goto done;
  size_t pages=(hi-lo)/pg;if(!pages||pages>CAP_PAGES)goto done;
  unsigned char resident[CAP_PAGES];atomic_fetch_add(&down_counts[1],1);
  if(mincore((void*)lo,hi-lo,resident)){atomic_fetch_add(&down_counts[4],1);result=-1;goto done;}
  size_t start,number;if(!first_run(resident,pages,cap,&start,&number))continue;
  if(madvise((void*)(lo+start*pg),number*pg,MADV_WILLNEED)){atomic_fetch_add(&down_counts[4],1);result=-1;goto done;}
  atomic_fetch_add(&down_counts[2],1);atomic_fetch_add(&down_counts[3],number*pg);result=1;break;
 }
 done:pthread_mutex_unlock(&lock);return result;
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
