#include "ggml.h"
#include "ggml-backend.h"
#include "ggml-alloc.h"
#include "ggml-cpu.h"
#include "quant_blocks.hpp"
#include <algorithm>
#include <chrono>
#include <cctype>
#include <string>
#include <cmath>
#include <cstdio>
#include <sstream>
#include <functional>
#include <iomanip>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <vector>
std::string query_mali_capabilities();
struct CD{void operator()(ggml_context*p)const{if(p)ggml_free(p);}};
struct BD{void operator()(ggml_backend_buffer_t p)const{if(p)ggml_backend_buffer_free(p);}};
struct ED{void operator()(ggml_backend_t p)const{if(p)ggml_backend_free(p);}};
using Ctx=std::unique_ptr<ggml_context,CD>;
using Buf=std::unique_ptr<ggml_backend_buffer,BD>;
using Backend=std::unique_ptr<ggml_backend,ED>;
struct Run{std::vector<float> output;double alloc_upload_ms, first_ms, warm_p50_ms, warm_max_ms, download_ms;size_t backend_bytes;};
using Clock=std::chrono::steady_clock;
static double ms(Clock::time_point a, Clock::time_point b) { return std::chrono::duration<double,std::milli>(b-a).count(); }
static Run compute(ggml_backend_t backend,ggml_type type,int64_t k,int64_t m,int64_t e,int64_t used,int64_t n,
 const std::vector<unsigned char>& w,const std::vector<float>& input,const std::vector<int32_t>& ids){
 Ctx ctx(ggml_init({1024*1024,nullptr,true}));if(!ctx)throw std::runtime_error("ctx");
 auto*a=ggml_new_tensor_3d(ctx.get(),type,k,m,e);
 auto*x=ggml_new_tensor_3d(ctx.get(),GGML_TYPE_F32,k,used,n);
 auto*route=ggml_new_tensor_2d(ctx.get(),GGML_TYPE_I32,used,n);
 auto*out=ggml_mul_mat_id(ctx.get(),a,x,route);
 if(!ggml_backend_supports_op(backend,out))throw std::runtime_error("backend lacks MUL_MAT_ID for type/shape");
 if(w.size()!=ggml_nbytes(a)||input.size()*sizeof(float)!=ggml_nbytes(x)||ids.size()*sizeof(int32_t)!=ggml_nbytes(route))throw std::runtime_error("shape");
 if(ggml_nbytes(a)+ggml_nbytes(x)+ggml_nbytes(route)+ggml_nbytes(out)>16*1024*1024) throw std::runtime_error("tensor byte cap");
 auto t0=Clock::now();
 Buf buf(ggml_backend_alloc_ctx_tensors(ctx.get(),backend));if(!buf)throw std::runtime_error("alloc");
 ggml_backend_tensor_set(a,w.data(),0,w.size());
 ggml_backend_tensor_set(x,input.data(),0,input.size()*sizeof(float));
 ggml_backend_tensor_set(route,ids.data(),0,ids.size()*sizeof(int32_t));
 ggml_backend_synchronize(backend);
 const double alloc_upload=ms(t0,Clock::now());
 const size_t bytes=ggml_backend_buffer_get_size(buf.get());
 if(bytes>32*1024*1024) throw std::runtime_error("backend buffer exceeds diagnostic limit");
 auto*graph=ggml_new_graph_custom(ctx.get(),64,false);ggml_build_forward_expand(graph,out);
 // Direct backend graph compute: no scheduler/CPU fallback.
 t0=Clock::now();
 if(ggml_backend_graph_compute(backend,graph)!=GGML_STATUS_SUCCESS)throw std::runtime_error("warmup compute");
 ggml_backend_synchronize(backend);
 const double first=ms(t0,Clock::now());
 constexpr int reps=5;std::vector<double> warm;
 for(int i=0;i<reps;i++){
  t0=Clock::now();
  if(ggml_backend_graph_compute(backend,graph)!=GGML_STATUS_SUCCESS)throw std::runtime_error("compute");
  ggml_backend_synchronize(backend);
  warm.push_back(ms(t0,Clock::now()));
 }
 std::sort(warm.begin(),warm.end());
 t0=Clock::now();
 std::vector<float> result(ggml_nelements(out));ggml_backend_tensor_get(out,result.data(),0,result.size()*sizeof(float));
 ggml_backend_synchronize(backend);
 return {std::move(result),alloc_upload,first,warm[2],warm[4],ms(t0,Clock::now()),bytes};
}
static void run_shape(std::ostringstream& log,ggml_backend_t gpu,ggml_backend_t cpu,ggml_type type,int64_t k,int64_t m,int& completed,const std::function<void(const std::string&)>& progress){
 constexpr int64_t e=8,used=8;
 const size_t bv=ggml_blck_size(type),bb=ggml_type_size(type);
 const mmoe::QuantShape shape{k,m,e,bb,bv};
 auto q=mmoe::make_quant_blocks(shape,0x13579bdfu+uint32_t(type));
 if(q.size()!=ggml_row_size(type,k)*m*e||!ggml_validate_row_data(type,q.data(),q.size()))throw std::runtime_error("synthetic quant bytes invalid");
 log<<"SHAPE "<<ggml_type_name(type)<<" K="<<k<<" M="<<m<<" E="<<e<<" weight_bytes="<<q.size()<<" (resident 8 experts, synthetic, not model weights)\n";
 progress(log.str());
 for(const int64_t n:{1,4,8}){
  std::vector<float>x(k*used*n);for(size_t i=0;i<x.size();i++)x[i]=0.6f*std::cos(float(i%1021)*0.033f);
  std::vector<int32_t> ids(used*n);for(int64_t b=0;b<n;b++)for(int64_t j=0;j<used;j++)ids[b*used+j]=int32_t((b+j)%e);
  const Run a=compute(cpu,type,k,m,e,used,n,q,x,ids),b=compute(gpu,type,k,m,e,used,n,q,x,ids);
  if(a.output.size()!=b.output.size()||a.output.size()!=size_t(m*used*n))throw std::runtime_error("output shape");
  double err=0,energy=0,max_abs=0;
  for(size_t i=0;i<a.output.size();i++){
   if(!std::isfinite(a.output[i])||!std::isfinite(b.output[i]))throw std::runtime_error("nonfinite");
   double d=double(a.output[i])-b.output[i];err+=d*d;energy+=double(a.output[i])*a.output[i];max_abs=std::max(max_abs,std::abs(d));
  }
  if(!std::isfinite(energy)||!std::isfinite(err)||energy<=0)throw std::runtime_error("bad reference");
  const double nmse=err/energy;
  log<<"MUL_MAT_ID type="<<ggml_type_name(type)<<" N="<<n<<" NMSE="<<nmse<<" max_abs="<<max_abs<<" result="<<(nmse<=5e-4?"PASS":"FAIL")<<"\n";
  const std::pair<const char*,const Run*> cases[]={{"CPU",&a},{"Vulkan",&b}};
  for(const auto& pair:cases){
   const Run& t=*pair.second;
   log<<pair.first<<" buffer_bytes="<<t.backend_bytes<<" alloc_upload_ms="<<t.alloc_upload_ms<<" first_ms="<<t.first_ms<<" warm_p50_ms="<<t.warm_p50_ms<<" warm_max_ms="<<t.warm_max_ms<<" download_ms="<<t.download_ms<<"\n";
  }
  if(nmse>5e-4){progress(log.str());throw std::runtime_error("NMSE exceeds upstream tolerance");}
  log<<"COMPLETED_CASES="<<++completed<<"/9\n";progress(log.str());
 }
}
std::string run_ggml_smoke(const std::function<void(const std::string&)>& progress){
 std::ostringstream log;log<<std::setprecision(8);int completed=0;
 try{
  log<<query_mali_capabilities();progress(log.str());
  // Static registration is supplied by ggml::ggml; deliberately no dlopen or dynamic backend search.
  ggml_backend_dev_t vk=nullptr;
  for(size_t i=0;i<ggml_backend_dev_count();i++){
   auto d=ggml_backend_dev_get(i);const char*name=ggml_backend_dev_name(d);
   const char*reg=ggml_backend_reg_name(ggml_backend_dev_backend_reg(d));const auto t=ggml_backend_dev_type(d);
   const char*desc=ggml_backend_dev_description(d);
   std::string identity=std::string(name?name:"")+" "+(desc?desc:"");
   std::transform(identity.begin(),identity.end(),identity.begin(),[](unsigned char c){return char(std::tolower(c));});
   log<<"device="<<(name?name:"?")<<" backend="<<(reg?reg:"?")<<" type="<<(int)t<<" description="<<(desc?desc:"?")<<"\n";
   const bool mali=identity.find("mali")!=std::string::npos||identity.find("immortalis")!=std::string::npos;
   const bool software=identity.find("llvmpipe")!=std::string::npos||identity.find("lavapipe")!=std::string::npos||identity.find("swrast")!=std::string::npos||identity.find("software")!=std::string::npos;
   if(!vk&&reg&&std::strncmp(reg,"Vulkan",6)==0&&mali&&!software&&(t==GGML_BACKEND_DEVICE_TYPE_GPU||t==GGML_BACKEND_DEVICE_TYPE_IGPU))vk=d;
  }
  if(!vk)throw std::runtime_error("no verified Mali/Immortalis Vulkan backend device; refusing software fallback");
  Backend cpu(ggml_backend_init_by_type(GGML_BACKEND_DEVICE_TYPE_CPU,nullptr)),gpu(ggml_backend_dev_init(vk,nullptr));
  if(!cpu||!gpu)throw std::runtime_error("backend init");
  ggml_backend_cpu_set_n_threads(cpu.get(),6);
  log<<"CPU_threads=6\n";
  ggml_backend_dev_props props{};
  ggml_backend_dev_get_props(vk,&props);
  log<<"Direct Vulkan="<<ggml_backend_dev_name(vk)<<" raw_memory_free="<<props.memory_free<<" raw_memory_total="<<props.memory_total<<" host_buffer="<<props.caps.host_buffer<<" buffer_from_host_ptr="<<props.caps.buffer_from_host_ptr<<"\n";
  run_shape(log,gpu.get(),cpu.get(),GGML_TYPE_IQ2_XXS,2816,1408,completed,progress);
  run_shape(log,gpu.get(),cpu.get(),GGML_TYPE_IQ4_NL,704,2816,completed,progress);
  run_shape(log,gpu.get(),cpu.get(),GGML_TYPE_Q4_0,704,2816,completed,progress);
  if(completed!=9)throw std::runtime_error("not all diagnostic cases complete");
  log<<"PASS_ALL_9 actual Vulkan real-shape synthetic compute (not model token speed)\n";
 }catch(const std::exception&e){log<<"FAIL "<<e.what()<<"\n";}
 return log.str();
}
