// Actual GGML gate/up -> activation -> down synthetic same-route test; no model.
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
extern "C" int mm_pf_down_enabled(void);
extern "C" int mm_pf_down_register(const void*,size_t,const void*,size_t);
extern "C" void mm_pf_stats_reset(void);
extern "C" void mm_pf_down_stats(uint64_t[5]);
extern "C" void mm_pf_pair_stats(uint64_t[2]);
extern "C" void mm_pf_stats(uint64_t[5]);
struct Temp {int fd=-1;void*mapped=MAP_FAILED;size_t bytes=0;bool reg=false;ggml_context*ctx=nullptr;~Temp(){if(ctx)ggml_free(ctx);if(reg)mm_pf_remove(mapped);if(mapped!=MAP_FAILED)munmap(mapped,bytes);if(fd>=0)close(fd);}};
static bool write_all(int fd,const uint8_t *p,size_t n,off_t off){while(n){ssize_t r=pwrite(fd,p,n,off);if(r<0&&errno==EINTR)continue;if(r<=0)return false;p+=r;n-=size_t(r);off+=r;}return true;}
static bool fill(int fd,size_t offset,ggml_type type,int k,int m,const std::array<int32_t,8>&route,bool cold_first){size_t rb=ggml_row_size(type,k),stride=rb*m;std::vector<float>row(k),imatrix(k,1.f);std::vector<uint8_t>enc(16*rb),slab(stride);for(size_t j=cold_first?1:0;j<route.size();j++){int ex=route[j];for(int rr=0;rr<16;rr++){for(int i=0;i<k;i++)row[i]=float((i*31+ex*13+rr*7)%251-125)/125.f;if(ggml_quantize_chunk(type,row.data(),enc.data()+rr*rb,0,1,k,imatrix.data())!=rb)return false;}for(int r=0;r<m;r++)std::memcpy(slab.data()+r*rb,enc.data()+(r%16)*rb,rb);if(!write_all(fd,slab.data(),stride,off_t(offset)+off_t(ex)*off_t(stride)))return false;}return true;}
static int test(ggml_type dt){constexpr int E=128,used=8,K=2816,H=704;constexpr size_t MiB=1024*1024;const std::array<int32_t,8>route={2,17,33,49,65,81,97,113};
 const size_t gs=ggml_row_size(GGML_TYPE_IQ2_XXS,K)*2*H,ds=ggml_row_size(dt,H)*K,gb=E*gs,db=E*ds;long pg=sysconf(_SC_PAGESIZE);if(pg<=0)return 1;
 const size_t goff=size_t(pg),doff=goff+gb+size_t(pg),bytes=doff+db+size_t(pg);if(bytes>320*MiB)return 2;
 Temp r;r.bytes=bytes;r.ctx=ggml_init({32*MiB,nullptr,false});if(!r.ctx)return 3;
 ggml_set_no_alloc(r.ctx,true);auto *gate=ggml_new_tensor_3d(r.ctx,GGML_TYPE_IQ2_XXS,K,2*H,E);auto *down=ggml_new_tensor_3d(r.ctx,dt,H,K,E);ggml_set_no_alloc(r.ctx,false);
 auto *input=ggml_new_tensor_3d(r.ctx,GGML_TYPE_F32,K,1,1);auto *ids=ggml_new_tensor_2d(r.ctx,GGML_TYPE_I32,used,1);auto *gu=ggml_mul_mat_id(r.ctx,gate,input,ids);
 auto *g=ggml_view_3d(r.ctx,gu,H,used,1,gu->nb[1],gu->nb[2],0);auto *u=ggml_view_3d(r.ctx,gu,H,used,1,gu->nb[1],gu->nb[2],H*gu->nb[0]);auto *act=ggml_mul(r.ctx,ggml_gelu(r.ctx,g),u);auto *out=ggml_mul_mat_id(r.ctx,down,act,ids);auto *graph=ggml_new_graph(r.ctx);ggml_build_forward_expand(graph,out);
 if(gate->nb[2]!=gs||down->nb[2]!=ds||ggml_nbytes(gate)!=gb||ggml_nbytes(down)!=db)return 4;
 char name[]="./mobilemoe-same-layer-XXXXXX";r.fd=mkstemp(name);if(r.fd<0)return 5;if(unlink(name)||ftruncate(r.fd,bytes))return 6;
 if(!fill(r.fd,goff,GGML_TYPE_IQ2_XXS,K,2*H,route,false)||!fill(r.fd,doff,dt,H,K,route,true)||fsync(r.fd))return 7;
 r.mapped=mmap(nullptr,bytes,PROT_READ,MAP_SHARED,r.fd,0);if(r.mapped==MAP_FAILED)return 8;gate->data=(char*)r.mapped+goff;down->data=(char*)r.mapped+doff;
 if(setenv("MOBILEMOE_EXPERT_DOWN_PREFETCH","1",1)||!mm_pf_down_enabled()||!mm_pf_register(r.mapped,bytes))return 9;
 r.reg=true;if(!mm_pf_down_register(gate->data,gs,down->data,ds))return 10;
 std::memcpy(ids->data,route.data(),sizeof(route));for(int i=0;i<K;i++)((float*)input->data)[i]=float((i*19+7)%127-63)/63.f;
 auto plan=ggml_graph_plan(graph,6,nullptr);std::vector<uint8_t>work(plan.work_size);plan.work_data=work.data();std::vector<uint8_t>base(ggml_nbytes(out)),gate_base(ggml_nbytes(gu));
 for(int pass=0;pass<2;pass++){
  const bool en=pass==0;if(setenv("MOBILEMOE_EXPERT_DOWN_PREFETCH",en?"1":"0",1)||bool(mm_pf_down_enabled())!=en)return 11;
  mm_pf_stats_reset();std::memset(out->data,0xff,ggml_nbytes(out));if(ggml_graph_compute(graph,&plan)!=GGML_STATUS_SUCCESS)return 12;
  uint64_t d[5]{},pf[5]{},h[2]{};mm_pf_down_stats(d);mm_pf_stats(pf);mm_pf_pair_stats(h);for(uint64_t v:pf)if(v)return 13;for(uint64_t v:h)if(v)return 14;
  if(en){if(d[0]!=1||d[1]<1||d[1]>2||d[2]!=1||!d[3]||d[3]>256*1024||d[4]){std::fprintf(stderr,"NOT_OBSERVED_DOWN checks=%llu scans=%llu hints=%llu bytes=%llu errors=%llu\n",(unsigned long long)d[0],(unsigned long long)d[1],(unsigned long long)d[2],(unsigned long long)d[3],(unsigned long long)d[4]);return 15;}std::memcpy(base.data(),out->data,base.size());std::memcpy(gate_base.data(),gu->data,gate_base.size());}
  else {for(auto v:d)if(v)return 16;if(std::memcmp(base.data(),out->data,base.size())||std::memcmp(gate_base.data(),gu->data,gate_base.size()))return 17;}
  const float *v=(const float*)out->data;bool nz=false;for(int i=0;i<K*used;i++){if(!std::isfinite(v[i]))return 18;if(i<K&&v[i]!=0.f)return 19;if(i>=K&&v[i]!=0.f)nz=true;}if(!nz)return 20;
 }
 printf("PASS same-layer GGML IQ2 gate + %s down exact gate and down outputs; actual down_hint=1 baseline=0\n",ggml_type_name(dt));ggml_quantize_free();return 0;}
int main(){unsetenv("MOBILEMOE_FLAT_EXPERTS");unsetenv("MOBILEMOE_IQ2_FUSED");unsetenv("MOBILEMOE_IQ2_MR4");unsetenv("MOBILEMOE_EXPERT_PREFETCH");unsetenv("MOBILEMOE_EXPERT_HOT_FIRST");for(auto t:{GGML_TYPE_IQ4_NL,GGML_TYPE_Q4_0}){int rc=test(t);if(rc){fprintf(stderr,"FAIL same-layer %s stage=%d\n",ggml_type_name(t),rc);return rc;}}puts("PASS_ALL_2_DOWN_GGML actual known route and quantized outputs; not model speed");return 0;}
