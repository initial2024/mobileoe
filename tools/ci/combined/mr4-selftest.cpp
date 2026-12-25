// Future isolated ARM64 device test. Not executed by this source-only preflight.
#include "ggml.h"
#include "ggml-cpu.h"
#include <array>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cstdint>
#include <vector>
extern "C" int mobilemoe_iq2_mr4_active(void);
extern "C" int mobilemoe_iq2_fused_active(void);
extern "C" void mobilemoe_iq2_mr4_reset(void);
extern "C" uint64_t mobilemoe_iq2_mr4_count(void);
struct Q8 {float d;int8_t qs[256];int16_t bsums[16];};static_assert(sizeof(Q8)==292,"Q8_K layout");
static void q8fill(void *pv,int64_t k,int seed){Q8*p=(Q8*)pv;for(int i=0;i<k/256;i++){p[i].d=float((i+seed)%31+1)/256.f;for(int j=0;j<256;j++)p[i].qs[j]=int8_t(((i*19+j*23+seed*7)%255)-127);for(int q=0;q<16;q++){int v=0;for(int j=0;j<16;j++)v+=p[i].qs[q*16+j];p[i].bsums[q]=int16_t(v);}}}
static bool equal(float a,float b){return std::isfinite(a)&&std::isfinite(b)&&!std::memcmp(&a,&b,sizeof(a));}
static int test(bool moe,int64_t k,int64_t m,int64_t e,int64_t used,int64_t n,bool padded,bool duplicate,bool use_ref,bool expect){
 constexpr size_t mib=1024*1024;const int64_t kp=k+(padded?256:0);const size_t rb=ggml_row_size(GGML_TYPE_IQ2_XXS,k),xb=ggml_row_size(GGML_TYPE_IQ2_XXS,kp);
 const size_t bytes=xb*m*e;if(bytes>192*mib)return 1;
 auto *ctx=ggml_init({bytes+24*mib,nullptr,false});if(!ctx)return 2;
 auto *abase=ggml_new_tensor_3d(ctx,GGML_TYPE_IQ2_XXS,kp,m,e);
 auto *a=padded?ggml_view_3d(ctx,abase,k,m,e,abase->nb[1],abase->nb[2],0):abase;
 auto *bbase=ggml_new_tensor_3d(ctx,GGML_TYPE_Q8_K,kp,used,n);
 auto *b=padded?ggml_view_3d(ctx,bbase,k,used,n,bbase->nb[1],bbase->nb[2],0):bbase;
 auto *ids=moe?ggml_new_tensor_2d(ctx,GGML_TYPE_I32,used,n):nullptr;
 auto *out=moe?ggml_mul_mat_id(ctx,a,b,ids):ggml_mul_mat(ctx,a,b);
 auto *g=ggml_new_graph(ctx);ggml_build_forward_expand(g,out);
 std::vector<int> experts;std::vector<char> active(e,0);
 for(int t=0;t<n;t++)for(int u=0;u<used;u++){int id=moe?(duplicate&&u==1?0:(u*17+t*3)%e):0;experts.push_back(id);active[id]=1;if(moe)((int32_t*)ids->data)[t*used+u]=id;q8fill((char*)b->data+u*b->nb[1]+t*b->nb[2],k,u+t*13);}
 std::vector<float> row(k),imatrix(k,1.f);std::vector<uint8_t> q(16*rb);for(int ex=0;ex<e;ex++)if(active[ex]){for(int r=0;r<16;r++){for(int i=0;i<k;i++)row[i]=float((i*31+ex*13+r*7)%251-125)/125.f;if(ggml_quantize_chunk(GGML_TYPE_IQ2_XXS,row.data(),q.data()+r*rb,0,1,k,imatrix.data())!=rb){ggml_free(ctx);return 3;}}
  for(int r=0;r<m;r++)std::memcpy((char*)a->data+ex*a->nb[2]+r*a->nb[1],q.data()+(r%16)*rb,rb);
 }
 const auto*traits=ggml_get_type_traits_cpu(GGML_TYPE_IQ2_XXS);if(!traits||traits->nrows!=1||traits->vec_dot_type!=GGML_TYPE_Q8_K){ggml_free(ctx);return 4;}
 auto plan=ggml_graph_plan(g,6,nullptr);std::vector<uint8_t> work(plan.work_size);plan.work_data=work.data();plan.use_ref=use_ref;std::memset(out->data,0xff,ggml_nbytes(out));mobilemoe_iq2_mr4_reset();
 if(ggml_graph_compute(g,&plan)!=GGML_STATUS_SUCCESS){ggml_free(ctx);return 5;}
 const uint64_t groups=mobilemoe_iq2_mr4_count();if((expect&&!use_ref&&groups==0)||((!expect||use_ref)&&groups!=0)){fprintf(stderr,"FAIL dispatch groups=%llu ref=%d expect=%d\n",(unsigned long long)groups,use_ref,expect);ggml_free(ctx);return 6;}
 for(int t=0;t<n;t++)for(int u=0;u<used;u++){const int ex=experts[t*used+u];for(int r=0;r<m;r++){float ref=0;traits->vec_dot(k,&ref,0,(char*)a->data+ex*a->nb[2]+r*a->nb[1],0,(char*)b->data+u*b->nb[1]+t*b->nb[2],0,1);float actual;std::memcpy(&actual,(char*)out->data+r*out->nb[0]+u*out->nb[1]+t*out->nb[2],sizeof(float));if(!equal(ref,actual)){fprintf(stderr,"FAIL exact row M=%lld n=%lld mode=%d r=%d u=%d t=%d original=%a actual=%a\n",(long long)m,(long long)n,moe,r,u,t,ref,actual);ggml_free(ctx);return 7;}}}
 printf("PASS actual GGML %s K%lld M%lld E%lld used%lld N%lld padded%d duplicate%d ref%d groups%llu exact\n",moe?"MUL_MAT_ID":"MUL_MAT",(long long)k,(long long)m,(long long)e,(long long)used,(long long)n,padded,duplicate,use_ref,(unsigned long long)groups);ggml_free(ctx);ggml_quantize_free();return 0;
}
int main(int argc,char**argv){if(argc!=2|| (std::strcmp(argv[1],"--expect-on")&&std::strcmp(argv[1],"--expect-off")))return 64;bool expect=!strcmp(argv[1],"--expect-on");if(bool(mobilemoe_iq2_mr4_active())!=expect||mobilemoe_iq2_fused_active())return 65;
 // Dense: K2816, padded/nonpadded output tails; normal matrix with two columns, then reference fallback.
 for(bool padded:{false,true}){int rc=test(false,2816,1409,1,2,1,padded,false,false,expect);if(rc)return rc;}
 // Actual MoE geometry, including prefill E128/top8, N1,4,8. One arena at a time.
 for(int n:{1,4,8}){int rc=test(true,2816,1408,128,8,n,false,false,false,expect);if(rc)return rc;}
 // Small noncontig views and duplicate slots: output slot remains distinct. No weight copy for view.
 int rc=test(true,512,79,8,4,2,true,true,false,expect);if(rc)return rc;
 rc=test(true,512,79,8,4,2,true,true,true,expect);if(rc)return rc;
 puts("PASS_ALL_7_MR4_GGML actual operator numeric and real activation gates; no phone model speed");return 0;}
