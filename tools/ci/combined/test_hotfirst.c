#define _DEFAULT_SOURCE
#include "mobilemoe-prefetch.c"
#include <stdio.h>
#include <fcntl.h>
#include <time.h>
#include <inttypes.h>
static const int ex[8]={4,19,34,49,64,79,94,109};
static uint64_t ns(void){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return (uint64_t)t.tv_sec*1000000000+t.tv_nsec;}
static uint64_t sum(const unsigned char *p,size_t n){uint64_t s=0;for(size_t i=0;i<n;i++)s+=p[i];return s;}
static size_t resident(const unsigned char *p,size_t n){uintptr_t lo,hi;size_t pg=page_size();assert(inward((uintptr_t)p,n,pg,&lo,&hi));unsigned char v[CAP_PAGES];size_t k=(hi-lo)/pg,r=0;assert(k<=CAP_PAGES&&mincore((void*)lo,hi-lo,v)==0);for(size_t i=0;i<k;i++)r+=(v[i]&1)!=0;return r;}
static void output(const unsigned char *m,size_t stride,const struct mm_pf_pair *p,uint64_t out[128]){
 for(int i=0;i<8;i++){
  int k=mm_pf_ordered_expert(ex[i],p);
  out[k]=sum(m+k*stride,stride);
 }
}
int main(void){
 assert(swap_for_residency(0,100,100,100));assert(swap_for_residency(50,100,75,100));assert(!swap_for_residency(51,100,75,100));assert(!swap_for_residency(0,100,74,100));assert(!swap_for_residency(0,0,100,100));assert(!swap_for_residency(0,100,1000,100));assert(!swap_for_residency(90,100,100,100));
 int64_t rc[128]={0};for(int i=0;i<8;i++)rc[ex[i]]=1;
 size_t pg=page_size(),stride=1022208,bytes=128*stride;
 assert(pg && stride/pg<CAP_PAGES);
 unsigned char *buf=malloc(stride);assert(buf);char f[]="/tmp/mm-hotpair-XXXXXX";int fd=mkstemp(f);assert(fd>=0);unlink(f);assert(!ftruncate(fd,bytes));
 for(int j=0;j<8;j++){for(size_t i=0;i<stride;i++)buf[i]=(unsigned char)((i+j*53)%251);assert(pwrite(fd,buf,stride,(off_t)ex[j]*stride)==(ssize_t)stride);}assert(!fsync(fd));free(buf);
 unsigned char *m=mmap(NULL,bytes,PROT_READ,MAP_SHARED,fd,0);assert(m!=MAP_FAILED);
 struct mm_pf_pair pair={-1,-1,0};unsetenv("MOBILEMOE_EXPERT_HOT_FIRST");unsetenv("MOBILEMOE_EXPERT_PREFETCH");assert(!mm_pf_pair_prepare(rc,m,stride,&pair)&&pair.first==-1);
 setenv("MOBILEMOE_EXPERT_HOT_FIRST","1",1);setenv("MOBILEMOE_EXPERT_PREFETCH","1",1);assert(!mm_pf_hot_enabled());unsetenv("MOBILEMOE_EXPERT_PREFETCH");assert(mm_pf_hot_enabled());assert(!mm_pf_pair_prepare(rc,m,stride,&pair));assert(mm_pf_register(m,bytes));
 rc[ex[0]]=2;assert(!mm_pf_pair_prepare(rc,m,stride,&pair));rc[ex[0]]=1;rc[ex[7]]=0;assert(!mm_pf_pair_prepare(rc,m,stride,&pair));rc[ex[7]]=1;
 assert(!mm_pf_pair_prepare(rc,(void*)(UINTPTR_MAX-8),stride,&pair));assert(!mm_pf_pair_prepare(rc,m,MAX_RANGE+1,&pair));
 uint64_t base[128]={0},next[128]={0};output(m,stride,&pair,base);assert(mm_pf_pair_prepare(rc,m,stride,&pair));assert(pair.first==ex[0]&&pair.second==ex[1]);output(m,stride,&pair,next);assert(!memcmp(base,next,sizeof(base)));pair.swapped=1;output(m,stride,&pair,next);assert(!memcmp(base,next,sizeof(base)));
 // Exact actual mapped ranges: always validate data; count real cold/warm cases rather than inventing residency.
 unsigned valid=0,swaps=0;uint64_t elapsed[2]={0,0};unsigned samples[2]={0,0};
 for(int i=0;i<16;i++){
  // Drop this *synthetic file's* virtual translations, then best-effort file cache; no global cache clear.
  assert(!madvise(m,bytes,MADV_DONTNEED));(void)posix_fadvise(fd,0,bytes,POSIX_FADV_DONTNEED);
  volatile uint64_t warm=sum(m+ex[1]*stride,stride);assert(warm==base[ex[1]]);
  size_t n1=resident(m+ex[0]*stride,stride),n2=resident(m+ex[1]*stride,stride);
  uintptr_t lo,hi;assert(inward((uintptr_t)m+ex[0]*stride,stride,pg,&lo,&hi));size_t p1=(hi-lo)/pg;assert(inward((uintptr_t)m+ex[1]*stride,stride,pg,&lo,&hi));size_t p2=(hi-lo)/pg;
  if(!swap_for_residency(n1,p1,n2,p2))continue;
  int mode=i%2;uint64_t t0=ns();if(mode){assert(mm_pf_pair_prepare(rc,m,stride,&pair));assert(pair.swapped);swaps++;}else pair=(struct mm_pf_pair){ex[0],ex[1],0};
  int later=pair.swapped?pair.first:pair.second;(void)mm_pf_hint(m+later*stride,stride);output(m,stride,&pair,next);elapsed[mode]+=ns()-t0;samples[mode]++;valid++;assert(!memcmp(base,next,sizeof(base)));
 }
 // A sparse file can supply genuinely cold untouched pages even if the host
 // filesystem keeps written-file cache resident after fadvise. Not disk throughput.
 unsigned sparse_pass=0;uint64_t sparse_ns[2]={0,0};unsigned sparse_count[2]={0,0};
 for(int i=0;i<8;i++){
  char name[]="/tmp/mm-hotpair-sparse-XXXXXX";int f=mkstemp(name);assert(f>=0);unlink(name);assert(!ftruncate(f,bytes));
  unsigned char *s=mmap(NULL,bytes,PROT_READ,MAP_SHARED,f,0);assert(s!=MAP_FAILED);assert(mm_pf_register(s,bytes));
  volatile uint64_t warm=sum(s+ex[1]*stride,stride);assert(warm==0);
  size_t h1=resident(s+ex[0]*stride,stride),h2=resident(s+ex[1]*stride,stride);uintptr_t lo,hi;assert(inward((uintptr_t)s+ex[0]*stride,stride,pg,&lo,&hi));size_t p1=(hi-lo)/pg;assert(inward((uintptr_t)s+ex[1]*stride,stride,pg,&lo,&hi));size_t p2=(hi-lo)/pg;
  if(swap_for_residency(h1,p1,h2,p2)){
   int mode=i%2;uint64_t t=ns();if(mode){assert(mm_pf_pair_prepare(rc,s,stride,&pair)&&pair.swapped);sparse_pass++;}else pair=(struct mm_pf_pair){ex[0],ex[1],0};
   int later=pair.swapped?pair.first:pair.second;(void)mm_pf_hint(s+later*stride,stride);memset(next,0xff,sizeof(next));output(s,stride,&pair,next);sparse_ns[mode]+=ns()-t;sparse_count[mode]++;
   for(int j=0;j<8;j++)assert(!next[ex[j]]);
  }
  mm_pf_remove(s);assert(!munmap(s,bytes));close(f);
 }
 printf("SPARSE actual mincore cold/warm swap validations=%u (holes; cannot measure physical storage throughput)\n",sparse_pass);
 for(int i=0;i<2;i++)if(sparse_count[i])printf("sparse mode=%d n=%u avg_ms=%.3f\n",i,sparse_count[i],(double)sparse_ns[i]/sparse_count[i]/1000000);
 uint64_t t0=ns();for(int i=0;i<10000;i++){assert(mm_pf_pair_prepare(rc,m,stride,&pair));}uint64_t e=ns()-t0;
 uint64_t stats[2];mm_pf_pair_stats(stats);assert(stats[0]>=10001&&stats[1]>=swaps);mm_pf_subtract(m,m+((ex[1]*stride+pg-1)/pg)*pg,pg);assert(!mm_pf_pair_prepare(rc,m,stride,&pair)&&pair.first==-1); // if first fragment excluded, owner unregistered check
 mm_pf_remove(m);assert(!mm_pf_pair_prepare(rc,m,stride,&pair));assert(!munmap(m,bytes));close(fd);
 printf("PASS pure residency thresholds, disabled/mixed flags, unknown mapping, exact-route, oversized, overflow, original vs swapped outputs, removal; real scans=%" PRIu64 " swaps=%" PRIu64 "\n",stats[0],stats[1]);
 printf("ACTUAL synthetic mmap scan10000 %.3fus/plan; cold/warm both observed trials=%u reordered=%u\n",(double)e/10000/1000,valid,swaps);
 for(int i=0;i<2;i++){if(samples[i])printf("mode=%d n=%u avg_ms=%.3f\n",i,samples[i],(double)elapsed[i]/samples[i]/1000000);else printf("mode=%d no qualified cold/warm sample\n",i);}
 return 0;
}
