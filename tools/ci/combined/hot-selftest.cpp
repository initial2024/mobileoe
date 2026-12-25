// Real GGML quantized MoE selftest using only a private sparse ephemeral file.
#include "ggml.h"
#include "ggml-cpu.h"
#include <array>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>
#include <cstdint>
#include <unistd.h>
#include <sys/mman.h>
#include <fcntl.h>
#include <cerrno>
extern "C" int mm_pf_register(void *,size_t);
extern "C" void mm_pf_remove(void *);
extern "C" int mm_pf_hot_enabled(void);
extern "C" void mm_pf_stats_reset(void);
extern "C" void mm_pf_pair_stats(uint64_t[2]);
extern "C" void mm_pf_stats(uint64_t[5]);
struct Temp {int fd=-1;void *mapped=MAP_FAILED;size_t bytes=0;bool reg=false;ggml_context *ctx=nullptr;
 ~Temp(){if(ctx)ggml_free(ctx);if(reg)mm_pf_remove(mapped);if(mapped!=MAP_FAILED)munmap(mapped,bytes);if(fd>=0)close(fd);}};
static bool write_all(int fd,const uint8_t *p,size_t n,off_t off){while(n){ssize_t r=pwrite(fd,p,n,off);if(r<0&&errno==EINTR)continue;if(r<=0)return false;p+=r;n-=size_t(r);off+=r;}return true;}
static int test(ggml_type type,int64_t k,int64_t m){
 constexpr size_t mib=1024*1024;constexpr int e=128,used=8;
 const std::array<int32_t,used> route={2,17,33,49,65,81,97,113};
 const size_t rb=ggml_row_size(type,k),stride=rb*m,bytes=stride*e;
 if(bytes>192*mib)return 1;
 Temp r;r.bytes=bytes;r.ctx=ggml_init({16*mib,nullptr,false});if(!r.ctx)return 2;
 ggml_set_no_alloc(r.ctx,true);auto *a=ggml_new_tensor_3d(r.ctx,type,k,m,e);ggml_set_no_alloc(r.ctx,false);
 auto *b=ggml_new_tensor_3d(r.ctx,GGML_TYPE_F32,k,used,1);auto *ids=ggml_new_tensor_2d(r.ctx,GGML_TYPE_I32,used,1);auto *out=ggml_mul_mat_id(r.ctx,a,b,ids);
 auto *graph=ggml_new_graph(r.ctx);ggml_build_forward_expand(graph,out);
 if(ggml_nbytes(a)!=bytes||a->nb[2]!=stride||a->nb[1]!=rb)return 3;
 char name[]="./mobilemoe-hotfirst-XXXXXX";r.fd=mkstemp(name);if(r.fd<0)return 4;if(unlink(name)||ftruncate(r.fd,bytes))return 5;
 // First expert is an untouched sparse hole: zero integral scale => exact zero in these three formats.
 // Other experts have distinct nonzero legal quantized matrices.
 std::vector<float> row(k),imatrix(k,1.f);std::vector<uint8_t> enc(16*rb),slab(stride);
 for(size_t j=1;j<route.size();j++){
  int ex=route[j];for(int rr=0;rr<16;rr++){for(int i=0;i<k;i++)row[i]=float((i*31+ex*13+rr*7)%251-125)/125.f;
   if(ggml_quantize_chunk(type,row.data(),enc.data()+rr*rb,0,1,k,imatrix.data())!=rb)return 6;}
  for(int rr=0;rr<m;rr++)std::memcpy(slab.data()+rr*rb,enc.data()+(rr%16)*rb,rb);
  if(!write_all(r.fd,slab.data(),stride,off_t(ex)*off_t(stride)))return 7;
 }
 if(fsync(r.fd))return 8;
 r.mapped=mmap(nullptr,bytes,PROT_READ,MAP_SHARED,r.fd,0);if(r.mapped==MAP_FAILED)return 9;a->data=r.mapped;
 if(setenv("MOBILEMOE_EXPERT_HOT_FIRST","1",1)||!mm_pf_hot_enabled()||!mm_pf_register(r.mapped,bytes))return 10;
 r.reg=true;
 // Ensure second expert resident without touching first; actual mincore must observe difference.
 const long pg=sysconf(_SC_PAGESIZE);if(pg<=0)return 11;
 volatile uint8_t sink=0;const volatile uint8_t *hot=(const volatile uint8_t *)r.mapped+route[1]*stride;
 for(size_t off=0;off<stride;off+=size_t(pg))sink^=hot[off];
 sink^=hot[stride-1];(void)sink;
 std::memcpy(ids->data,route.data(),sizeof(route));float *bv=(float*)b->data;
 for(int i=0;i<k*used;i++)bv[i]=float((i*19+7)%127-63)/63.f;
 auto plan=ggml_graph_plan(graph,6,nullptr);std::vector<uint8_t> work(plan.work_size);plan.work_data=work.data();
 const size_t n=ggml_nelements(out);if(n!=size_t(m)*used)return 12;
 std::vector<float> result(n),base(n);uint64_t stats[2]{},pf[5]{};
 for(int pass=0;pass<3;pass++){
  const bool en=pass!=1;if(setenv("MOBILEMOE_EXPERT_HOT_FIRST",en?"1":"0",1)||bool(mm_pf_hot_enabled())!=en)return 13;
  std::memset(out->data,0xff,ggml_nbytes(out));mm_pf_stats_reset();
  if(ggml_graph_compute(graph,&plan)!=GGML_STATUS_SUCCESS)return 14;
  mm_pf_pair_stats(stats);mm_pf_stats(pf);
  if(stats[0]!=uint64_t(en)||stats[1]>stats[0])return 15;
  if(pass==0&&stats[1]!=1){std::fprintf(stderr,"NOT_OBSERVED_COLD_HOT shape=%s scans=%llu swaps=%llu\n",ggml_type_name(type),(unsigned long long)stats[0],(unsigned long long)stats[1]);return 16;}
  if(pass==2&&stats[1])return 17;
  auto *v=(float*)out->data;for(size_t i=0;i<n;i++)if(!std::isfinite(v[i]))return 18;
  for(int i=0;i<m;i++)if(v[i]!=0.f)return 19; // original first route slot stayed zero
  bool nz=false;for(size_t i=m;i<n;i++)if(v[i]!=0.f){nz=true;break;}if(!nz)return 20;
  if(pass==0)std::memcpy(result.data(),v,n*sizeof(float));else if(std::memcmp(result.data(),v,n*sizeof(float)))return 21;
 }
 printf("PASS actual GGML %s K=%lld M=%lld E128 N1 CPU6 exact outputs=%zu cold_swap=1 warm_swap=0\n",ggml_type_name(type),(long long)k,(long long)m,n);ggml_quantize_free();return 0;
}
int main(){unsetenv("MOBILEMOE_EXPERT_PREFETCH");unsetenv("MOBILEMOE_FLAT_EXPERTS");unsetenv("MOBILEMOE_IQ2_FUSED");unsetenv("MOBILEMOE_PROFILE");
 const ggml_type q[]={GGML_TYPE_IQ2_XXS,GGML_TYPE_IQ4_NL,GGML_TYPE_Q4_0};for(int i=0;i<3;i++){int rc=test(q[i],i==0?2816:704,i==0?1408:2816);if(rc){fprintf(stderr,"FAIL GGML %s stage=%d\n",ggml_type_name(q[i]),rc);return rc;}}
 puts("PASS_ALL_3_HOT_QUANT actual GGML quantized outputs; not real model speed");return 0;}
