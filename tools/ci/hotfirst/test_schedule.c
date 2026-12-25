#define _POSIX_C_SOURCE 200809L
#include "mobilemoe-prefetch.h"
#include <assert.h>
#include <stdint.h>
#include <stdatomic.h>
#include <stdio.h>
#include <pthread.h>
#include <string.h>
#include <sched.h>
#define MIN(a,b) ((a)<(b)?(a):(b))
static atomic_uint seen[128][2816];static int32_t vals[128][2816];
struct shared {int nthreads,rows,counts[128];struct mm_pf_pair order;atomic_int next[128];};
struct worker {struct shared *s;int ith;};
static int32_t exact(int e,int r){return e*113+r*17;}
static void *work(void *v){struct worker*w=v;struct shared*s=w->s;int nth=s->nthreads;
 for(int cur_pos=0;cur_pos<128;cur_pos++){
  int e=mm_pf_ordered_expert(cur_pos,&s->order);if(!s->counts[e])continue;
  int nchunk=(s->rows+63)/64;if(nchunk<nth*4)nchunk=nth;int dr=(s->rows+nchunk-1)/nchunk;
  for(int c=w->ith;c<nchunk;){for(int r=dr*c;r<MIN(dr*(c+1),s->rows);r++){
    assert(atomic_fetch_add(&seen[e][r],1)==0);vals[e][r]=exact(e,r);
   }
   if(nth>=nchunk)break;
   if((e+c)%3==0)sched_yield();
   c=atomic_fetch_add(&s->next[e],1);
  }
 }return NULL;
}
int main(void){unsigned cases=0;
 for(int shape=0;shape<3;shape++)for(int nth=2;nth<=8;nth+=2)for(int trial=0;trial<6;trial++)for(int swap=0;swap<2;swap++){
  struct shared s={.nthreads=nth,.rows=shape?2816:1408,.order={-1,-1,0}};memset(seen,0,sizeof(seen));memset(vals,0,sizeof(vals));
  for(int i=0;i<8;i++)s.counts[(trial*19+i*17)%128]=1;
  for(int i=0;i<128;i++){atomic_init(&s.next[i],nth);if(s.counts[i]){if(s.order.first<0)s.order.first=i;else if(s.order.second<0)s.order.second=i;}}
  s.order.swapped=swap;pthread_t t[8];struct worker w[8];for(int i=0;i<nth;i++){w[i]=(struct worker){&s,i};assert(!pthread_create(&t[i],NULL,work,&w[i]));}for(int i=0;i<nth;i++)assert(!pthread_join(t[i],NULL));
  for(int e=0;e<128;e++)for(int r=0;r<s.rows;r++){assert(atomic_load(&seen[e][r])==(unsigned)s.counts[e]);assert(vals[e][r]==(s.counts[e]?exact(e,r):0));}
  cases++;
 }
 printf("PASS %u pthread real-shape row-coverage and bit-identical synthetic outputs using exact shared permutation function; not quantized GGML kernel build\n",cases);return 0;
}
