// MobileMoE isolated real quantized operator self-test. No model/input files.
#include "ggml.h"
#include "ggml-cpu.h"
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>
#include <cstdint>
extern "C" int mobilemoe_flat_enabled(void);
extern "C" void mobilemoe_flat_reset(void);
extern "C" unsigned mobilemoe_flat_count(void);
static int test(ggml_type type,int64_t k,int64_t m) {
    constexpr size_t mib=1024*1024; constexpr int e=128,used=8;
    const std::array<int32_t,used> route={2,17,33,49,65,81,97,113};
    size_t bytes=ggml_row_size(type,k)*m*e;
    if(bytes>192*mib)return 1;
    auto *ctx=ggml_init({bytes+32*mib,nullptr,false});
    if(!ctx)return 2;
    auto *a=ggml_new_tensor_3d(ctx,type,k,m,e);
    auto *b=ggml_new_tensor_3d(ctx,GGML_TYPE_F32,k,used,1);
    auto *ids=ggml_new_tensor_2d(ctx,GGML_TYPE_I32,used,1);
    auto *out=ggml_mul_mat_id(ctx,a,b,ids);
    auto *graph=ggml_new_graph(ctx);ggml_build_forward_expand(graph,out);
    std::memcpy(ids->data,route.data(),sizeof(route));
    auto *bv=(float*)b->data;
    for(int i=0;i<k*used;i++)bv[i]=(float)((i*19+7)%127-63)/63.0f;
    std::memset(a->data,0,ggml_nbytes(a));
    // Only eight active experts need populated rows. Use deterministic 16 distinct legal rows per expert.
    std::vector<float> row(k),imatrix(k,1.f);
    const size_t rb=ggml_row_size(type,k);
    std::vector<uint8_t> encoded(16*rb);
    for(int ex:route){
      for(int rr=0;rr<16;rr++){
        for(int i=0;i<k;i++)row[i]=(float)((i*31+ex*13+rr*7)%251-125)/125.0f;
        if(ggml_quantize_chunk(type,row.data(),encoded.data()+rr*rb,0,1,k,imatrix.data())!=rb){ggml_free(ctx);return 3;}
      }
      for(int r=0;r<m;r++)std::memcpy((char*)a->data+ex*a->nb[2]+r*a->nb[1],encoded.data()+(r%16)*rb,rb);
    }
    auto plan=ggml_graph_plan(graph,6,nullptr);
    std::vector<uint8_t> work(plan.work_size);plan.work_data=work.data();
    const size_t n=(size_t)ggml_nelements(out);
    if(n!=(size_t)m*used){ggml_free(ctx);return 4;}
    std::vector<float> baseline(n),flat(n);
    std::array<double,3> old_ms{},new_ms{};
    for(int rep=0;rep<4;rep++){
      // Alternate order to reduce cache order confounding; first pair excluded.
      for(int z=0;z<2;z++){
        bool enabled=((rep+z)%2)!=0;
        if(setenv("MOBILEMOE_FLAT_EXPERTS",enabled?"1":"0",1)!=0){ggml_free(ctx);return 5;}
        if((mobilemoe_flat_enabled()!=0)!=enabled){ggml_free(ctx);return 6;}
        std::memset(out->data,0,ggml_nbytes(out));mobilemoe_flat_reset();
        auto start=std::chrono::steady_clock::now();
        if(ggml_graph_compute(graph,&plan)!=GGML_STATUS_SUCCESS){ggml_free(ctx);return 7;}
        auto stop=std::chrono::steady_clock::now();
        if(mobilemoe_flat_count()!=(enabled?1u:0u)){ggml_free(ctx);return 8;}
        auto &dst=enabled?flat:baseline;std::memcpy(dst.data(),out->data,n*sizeof(float));
        for(float v:dst) if(!std::isfinite(v)){ggml_free(ctx);return 9;}
        if(rep>0)(enabled?new_ms:old_ms)[rep-1]=std::chrono::duration<double,std::milli>(stop-start).count();
      }
      if(std::memcmp(baseline.data(),flat.data(),n*sizeof(float))!=0){ggml_free(ctx);return 10;}
    }
    std::sort(old_ms.begin(),old_ms.end());std::sort(new_ms.begin(),new_ms.end());
    std::printf("PASS type=%s K=%lld M=%lld E=128 used=8 N=1 CPU6 outputs=%zu exact old_p50_ms=%.3f flat_p50_ms=%.3f\n",ggml_type_name(type),(long long)k,(long long)m,n,old_ms[1],new_ms[1]);
    ggml_free(ctx);ggml_quantize_free();return 0;
}
int main(){
    const char *types[]={"IQ2_XXS","IQ4_NL","Q4_0"};const ggml_type q[]={GGML_TYPE_IQ2_XXS,GGML_TYPE_IQ4_NL,GGML_TYPE_Q4_0};
    for(int i=0;i<3;i++){
        int rc=test(q[i],i==0?2816:704,i==0?1408:2816);
        if(rc){std::fprintf(stderr,"FAIL %s stage=%d\n",types[i],rc);return rc;}
    }
    unsetenv("MOBILEMOE_FLAT_EXPERTS");std::puts("PASS_ALL_3 exact synthetic quantized operations; not full model");return 0;
}
