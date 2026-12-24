#include <vulkan/vulkan_core.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>
#include <cctype>

namespace {
void ck(VkResult r, const char* where) {if(r!=VK_SUCCESS) throw std::runtime_error(std::string(where)+": "+std::to_string(r));}
constexpr uint32_t N=11264;
constexpr VkDeviceSize BYTES=N*sizeof(float);
struct State {
 VkInstance i{}; VkDevice d{}; VkBuffer b{}; VkDeviceMemory mem{}; void* mapped{};
 VkDescriptorSetLayout dsl{}; VkPipelineLayout pl{}; VkShaderModule sm{}; VkPipeline p{};
 VkDescriptorPool dp{}; VkCommandPool cp{}; VkFence fence{}; VkQueryPool qp{};
 bool inflight=false;
 ~State() {
  // Never destroy resources in use after a timeout/device error. Require process restart.
  if(inflight)return;
  if(d){if(qp)vkDestroyQueryPool(d,qp,nullptr);if(fence)vkDestroyFence(d,fence,nullptr);
   if(cp)vkDestroyCommandPool(d,cp,nullptr);if(dp)vkDestroyDescriptorPool(d,dp,nullptr);
   if(p)vkDestroyPipeline(d,p,nullptr);if(sm)vkDestroyShaderModule(d,sm,nullptr);
   if(pl)vkDestroyPipelineLayout(d,pl,nullptr);if(dsl)vkDestroyDescriptorSetLayout(d,dsl,nullptr);
   if(mapped)vkUnmapMemory(d,mem);if(b)vkDestroyBuffer(d,b,nullptr);
   if(mem)vkFreeMemory(d,mem,nullptr);vkDestroyDevice(d,nullptr);}
  if(i)vkDestroyInstance(i,nullptr);
 }
};
std::string run(const std::vector<uint32_t>& spirv){
 State s;std::ostringstream out;
 if(spirv.size()<5||spirv.size()>65536||spirv[0]!=0x07230203u)throw std::runtime_error("invalid SPIR-V");
 VkApplicationInfo ai{};ai.sType=VK_STRUCTURE_TYPE_APPLICATION_INFO;ai.pApplicationName="MobileMoE Vulkan smoke";ai.apiVersion=VK_API_VERSION_1_0;
 VkInstanceCreateInfo ci{};ci.sType=VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;ci.pApplicationInfo=&ai;ck(vkCreateInstance(&ci,nullptr,&s.i),"instance");
 uint32_t nd=0;ck(vkEnumeratePhysicalDevices(s.i,&nd,nullptr),"enumerate");if(!nd||nd>32)throw std::runtime_error("no/bad device count");
 std::vector<VkPhysicalDevice> devices(nd);ck(vkEnumeratePhysicalDevices(s.i,&nd,devices.data()),"devices");
 VkPhysicalDevice phys{};VkPhysicalDeviceProperties prop{};uint32_t qidx=0,tbits=0;
 for(auto x:devices){VkPhysicalDeviceProperties pp{};vkGetPhysicalDeviceProperties(x,&pp);
  std::string name=pp.deviceName;std::transform(name.begin(),name.end(),name.begin(),[](unsigned char c){return std::tolower(c);});
  if(pp.deviceType==VK_PHYSICAL_DEVICE_TYPE_CPU||name.find("swrast")!=std::string::npos||name.find("llvmpipe")!=std::string::npos||name.find("lavapipe")!=std::string::npos||name.find("swiftshader")!=std::string::npos)continue;
  if(name.find("mali")==std::string::npos&&name.find("immortalis")==std::string::npos)continue;
  uint32_t nq=0;vkGetPhysicalDeviceQueueFamilyProperties(x,&nq,nullptr);if(!nq||nq>128)continue;
  std::vector<VkQueueFamilyProperties> qs(nq);vkGetPhysicalDeviceQueueFamilyProperties(x,&nq,qs.data());
  for(uint32_t k=0;k<nq;k++)if(qs[k].queueCount&&(qs[k].queueFlags&VK_QUEUE_COMPUTE_BIT)){phys=x;prop=pp;qidx=k;tbits=qs[k].timestampValidBits;break;}
  if(phys)break;
 }
 if(!phys)throw std::runtime_error("no hardware Mali/Immortalis compute device");
 if(prop.limits.maxComputeWorkGroupCount[0]<64||prop.limits.maxComputeWorkGroupSize[0]<64||prop.limits.maxComputeWorkGroupInvocations<64||prop.limits.maxStorageBufferRange<BYTES)throw std::runtime_error("compute limits insufficient");
 out<<"GPU="<<prop.deviceName<<"\nAPI="<<VK_VERSION_MAJOR(prop.apiVersion)<<"."<<VK_VERSION_MINOR(prop.apiVersion)<<"."<<VK_VERSION_PATCH(prop.apiVersion)<<"\n";
 float priority=1;VkDeviceQueueCreateInfo qi{};qi.sType=VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;qi.queueFamilyIndex=qidx;qi.queueCount=1;qi.pQueuePriorities=&priority;
 VkDeviceCreateInfo di{};di.sType=VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;di.queueCreateInfoCount=1;di.pQueueCreateInfos=&qi;ck(vkCreateDevice(phys,&di,nullptr,&s.d),"device");
 VkQueue q{};vkGetDeviceQueue(s.d,qidx,0,&q);
 VkBufferCreateInfo bi{};bi.sType=VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;bi.size=BYTES;bi.usage=VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;bi.sharingMode=VK_SHARING_MODE_EXCLUSIVE;ck(vkCreateBuffer(s.d,&bi,nullptr,&s.b),"buffer");
 VkMemoryRequirements req{};vkGetBufferMemoryRequirements(s.d,s.b,&req);if(req.size>1024*1024)throw std::runtime_error("allocation exceeds 1 MiB");
 VkPhysicalDeviceMemoryProperties mp{};vkGetPhysicalDeviceMemoryProperties(phys,&mp);
 uint32_t mt=UINT32_MAX;for(uint32_t k=0;k<mp.memoryTypeCount;k++)if((req.memoryTypeBits&(1u<<k))&&(mp.memoryTypes[k].propertyFlags&(VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT))==(VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)){mt=k;break;}
 if(mt==UINT32_MAX)throw std::runtime_error("no host-visible coherent memory");
 VkMemoryAllocateInfo ma{};ma.sType=VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;ma.allocationSize=req.size;ma.memoryTypeIndex=mt;
 ck(vkAllocateMemory(s.d,&ma,nullptr,&s.mem),"alloc");ck(vkBindBufferMemory(s.d,s.b,s.mem,0),"bind");ck(vkMapMemory(s.d,s.mem,0,BYTES,0,&s.mapped),"map");
 auto* v=static_cast<float*>(s.mapped);for(uint32_t k=0;k<6144;k++)v[k]=float(int(k%17)-8)/8.0f;for(uint32_t k=6144;k<N;k++)v[k]=-9999;
 VkDescriptorSetLayoutBinding binding{};binding.binding=0;binding.descriptorType=VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;binding.descriptorCount=1;binding.stageFlags=VK_SHADER_STAGE_COMPUTE_BIT;
 VkDescriptorSetLayoutCreateInfo dl{};dl.sType=VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;dl.bindingCount=1;dl.pBindings=&binding;ck(vkCreateDescriptorSetLayout(s.d,&dl,nullptr,&s.dsl),"dsl");
 VkPipelineLayoutCreateInfo pli{};pli.sType=VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;pli.setLayoutCount=1;pli.pSetLayouts=&s.dsl;ck(vkCreatePipelineLayout(s.d,&pli,nullptr,&s.pl),"pipeline layout");
 VkShaderModuleCreateInfo smi{};smi.sType=VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;smi.codeSize=spirv.size()*4;smi.pCode=spirv.data();ck(vkCreateShaderModule(s.d,&smi,nullptr,&s.sm),"shader");
 VkComputePipelineCreateInfo cpi{};cpi.sType=VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO;cpi.layout=s.pl;cpi.stage.sType=VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;cpi.stage.stage=VK_SHADER_STAGE_COMPUTE_BIT;cpi.stage.module=s.sm;cpi.stage.pName="main";ck(vkCreateComputePipelines(s.d,VK_NULL_HANDLE,1,&cpi,nullptr,&s.p),"pipeline");
 VkDescriptorPoolSize ps{VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,1};VkDescriptorPoolCreateInfo dpi{};dpi.sType=VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;dpi.maxSets=1;dpi.poolSizeCount=1;dpi.pPoolSizes=&ps;ck(vkCreateDescriptorPool(s.d,&dpi,nullptr,&s.dp),"descriptor pool");
 VkDescriptorSetAllocateInfo dai{};dai.sType=VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;dai.descriptorPool=s.dp;dai.descriptorSetCount=1;dai.pSetLayouts=&s.dsl;VkDescriptorSet ds{};ck(vkAllocateDescriptorSets(s.d,&dai,&ds),"descriptor");
 VkDescriptorBufferInfo dbi{s.b,0,BYTES};VkWriteDescriptorSet w{};w.sType=VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;w.dstSet=ds;w.descriptorCount=1;w.descriptorType=VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;w.pBufferInfo=&dbi;vkUpdateDescriptorSets(s.d,1,&w,0,nullptr);
 VkCommandPoolCreateInfo cpo{};cpo.sType=VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;cpo.queueFamilyIndex=qidx;ck(vkCreateCommandPool(s.d,&cpo,nullptr,&s.cp),"command pool");
 VkCommandBufferAllocateInfo cba{};cba.sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;cba.commandPool=s.cp;cba.level=VK_COMMAND_BUFFER_LEVEL_PRIMARY;cba.commandBufferCount=1;VkCommandBuffer cb{};ck(vkAllocateCommandBuffers(s.d,&cba,&cb),"command buffer");
 VkFenceCreateInfo fi{};fi.sType=VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;ck(vkCreateFence(s.d,&fi,nullptr,&s.fence),"fence");
 bool timing=tbits>0&&tbits<=64&&prop.limits.timestampComputeAndGraphics&&prop.limits.timestampPeriod>0;
 if(timing){VkQueryPoolCreateInfo qpi{};qpi.sType=VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO;qpi.queryType=VK_QUERY_TYPE_TIMESTAMP;qpi.queryCount=2;timing=vkCreateQueryPool(s.d,&qpi,nullptr,&s.qp)==VK_SUCCESS;}
 VkCommandBufferBeginInfo begin{};begin.sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;begin.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;ck(vkBeginCommandBuffer(cb,&begin),"begin");
 VkMemoryBarrier mb{};mb.sType=VK_STRUCTURE_TYPE_MEMORY_BARRIER;mb.srcAccessMask=VK_ACCESS_HOST_WRITE_BIT;mb.dstAccessMask=VK_ACCESS_SHADER_READ_BIT;vkCmdPipelineBarrier(cb,VK_PIPELINE_STAGE_HOST_BIT,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,0,1,&mb,0,nullptr,0,nullptr);
 if(timing){vkCmdResetQueryPool(cb,s.qp,0,2);vkCmdWriteTimestamp(cb,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,s.qp,0);}
 vkCmdBindPipeline(cb,VK_PIPELINE_BIND_POINT_COMPUTE,s.p);vkCmdBindDescriptorSets(cb,VK_PIPELINE_BIND_POINT_COMPUTE,s.pl,0,1,&ds,0,nullptr);vkCmdDispatch(cb,64,1,1);
 if(timing)vkCmdWriteTimestamp(cb,VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,s.qp,1);
 mb.srcAccessMask=VK_ACCESS_SHADER_WRITE_BIT;mb.dstAccessMask=VK_ACCESS_HOST_READ_BIT;vkCmdPipelineBarrier(cb,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_PIPELINE_STAGE_HOST_BIT,0,1,&mb,0,nullptr,0,nullptr);
 ck(vkEndCommandBuffer(cb),"end");VkSubmitInfo si{};si.sType=VK_STRUCTURE_TYPE_SUBMIT_INFO;si.commandBufferCount=1;si.pCommandBuffers=&cb;
 auto t0=std::chrono::steady_clock::now();ck(vkQueueSubmit(q,1,&si,s.fence),"submit");s.inflight=true;
 VkResult fr=vkWaitForFences(s.d,1,&s.fence,VK_TRUE,2000000000ull);if(fr!=VK_SUCCESS)throw std::runtime_error("fence timeout/error; restart process, no further runs: "+std::to_string(fr));
 s.inflight=false;auto t1=std::chrono::steady_clock::now();out<<"wall_ms="<<std::chrono::duration<double,std::milli>(t1-t0).count()<<"\n";
 if(timing){uint64_t ts[2]{};if(vkGetQueryPoolResults(s.d,s.qp,0,2,sizeof(ts),ts,sizeof(uint64_t),VK_QUERY_RESULT_64_BIT)==VK_SUCCESS){
  uint64_t delta=ts[1]-ts[0];if(tbits<64)delta&=(uint64_t(1)<<tbits)-1;out<<"gpu_timestamp_ms="<<double(delta)*prop.limits.timestampPeriod/1e6<<"\n";
 }else out<<"gpu_timestamp=unknown\n";}else out<<"gpu_timestamp=unsupported\n";
 auto input=[](uint32_t k){return float(int(k%17)-8)/8.0f;};
 uint32_t ie=0,ve=0,me=0;for(uint32_t k=0;k<6144;k++)if(v[k]!=input(k))ie++;
 for(uint32_t k=0;k<4096;k++){float ref=3.f*input(k)+7.f;if(!std::isfinite(v[6144+k])||std::abs(v[6144+k]-ref)>1e-5f)ve++;}
 for(uint32_t r=0;r<32;r++)for(uint32_t c=0;c<32;c++){float ref=0;for(uint32_t k=0;k<32;k++)ref+=input(4096+r*32+k)*input(5120+k*32+c);float got=v[10240+r*32+c];if(!std::isfinite(got)||std::abs(got-ref)>1e-5f)me++;}
 out<<"input_errors="<<ie<<"/6144\nvector_errors="<<ve<<"/4096\nmatrix_errors="<<me<<"/1024\n"<<((ie||ve||me)?"FAIL":"PASS")<<"\n";
 return out.str();
}
}
std::string run_smoke(const std::vector<uint32_t>& spirv){try{return run(spirv);}catch(const std::exception& e){return std::string("FAIL: ")+e.what();}}
