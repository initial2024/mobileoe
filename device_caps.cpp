#include <vulkan/vulkan_core.h>
#include <algorithm>
#include <cctype>
#include <cstring>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
struct Instance { VkInstance i{}; ~Instance(){if(i)vkDestroyInstance(i,nullptr);} };
void check(VkResult r,const char* label){if(r!=VK_SUCCESS)throw std::runtime_error(std::string(label)+":"+std::to_string(r));}
bool mali(const VkPhysicalDeviceProperties& p){
 std::string name=p.deviceName;std::transform(name.begin(),name.end(),name.begin(),[](unsigned char c){return char(std::tolower(c));});
 return p.deviceType!=VK_PHYSICAL_DEVICE_TYPE_CPU&&(name.find("mali")!=std::string::npos||name.find("immortalis")!=std::string::npos)&&name.find("swiftshader")==std::string::npos&&name.find("llvmpipe")==std::string::npos&&name.find("swrast")==std::string::npos&&name.find("lavapipe")==std::string::npos;
}
}
std::string query_mali_capabilities(){
 Instance in;
 uint32_t loader=VK_API_VERSION_1_0;
 auto getver=reinterpret_cast<PFN_vkEnumerateInstanceVersion>(vkGetInstanceProcAddr(VK_NULL_HANDLE,"vkEnumerateInstanceVersion"));
 if(!getver)throw std::runtime_error("loader API unknown; expected Vulkan1.3");
 check(getver(&loader),"loader version");
 if(loader<VK_API_VERSION_1_3)throw std::runtime_error("loader API <1.3");
 VkApplicationInfo ai{};ai.sType=VK_STRUCTURE_TYPE_APPLICATION_INFO;ai.pApplicationName="MobileMoE GPU capability test";ai.apiVersion=VK_API_VERSION_1_3;
 VkInstanceCreateInfo ci{};ci.sType=VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;ci.pApplicationInfo=&ai;check(vkCreateInstance(&ci,nullptr,&in.i),"instance");
 uint32_t n=0;check(vkEnumeratePhysicalDevices(in.i,&n,nullptr),"devices");if(n==0||n>32)throw std::runtime_error("device count");
 std::vector<VkPhysicalDevice> devices(n);check(vkEnumeratePhysicalDevices(in.i,&n,devices.data()),"devices list");
 VkPhysicalDevice d{};VkPhysicalDeviceProperties props{};
 for(auto x:devices){VkPhysicalDeviceProperties p{};vkGetPhysicalDeviceProperties(x,&p);if(mali(p)&&p.apiVersion>=VK_API_VERSION_1_3){d=x;props=p;break;}}
 if(!d)throw std::runtime_error("no hardware Mali/Immortalis Vulkan1.3");
 uint32_t ne=0;check(vkEnumerateDeviceExtensionProperties(d,nullptr,&ne,nullptr),"extensions");
 if(ne>4096)throw std::runtime_error("extension count");
 std::vector<VkExtensionProperties> e(ne);if(ne)check(vkEnumerateDeviceExtensionProperties(d,nullptr,&ne,e.data()),"extension list");
 auto has=[&e](const char* name){return std::any_of(e.begin(),e.end(),[name](const VkExtensionProperties& x){return std::strcmp(x.extensionName,name)==0;});};
 bool coop=has(VK_KHR_COOPERATIVE_MATRIX_EXTENSION_NAME);
 VkPhysicalDeviceFeatures2 f{};f.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;
 VkPhysicalDeviceVulkan11Features f11{};f11.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES;
 VkPhysicalDeviceVulkan12Features f12{};f12.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;
 VkPhysicalDeviceVulkan13Features f13{};f13.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES;
 VkPhysicalDeviceCooperativeMatrixFeaturesKHR fc{};fc.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_COOPERATIVE_MATRIX_FEATURES_KHR;
 f.pNext=&f11;f11.pNext=&f12;f12.pNext=&f13;if(coop)f13.pNext=&fc;
 vkGetPhysicalDeviceFeatures2(d,&f);
 VkPhysicalDeviceProperties2 p2{};p2.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
 VkPhysicalDeviceSubgroupProperties sub{};sub.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_PROPERTIES;
 VkPhysicalDeviceVulkan13Properties p13{};p13.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_PROPERTIES;
 p2.pNext=&sub;sub.pNext=&p13;vkGetPhysicalDeviceProperties2(d,&p2);
 std::ostringstream o;
 o<<"PHYSICAL_GPU="<<props.deviceName<<" API="<<VK_VERSION_MAJOR(props.apiVersion)<<"."<<VK_VERSION_MINOR(props.apiVersion)<<"."<<VK_VERSION_PATCH(props.apiVersion)<<"\n";
 o<<"shaderFloat16="<<f12.shaderFloat16<<" shaderInt8="<<f12.shaderInt8<<" shaderInt16="<<f.features.shaderInt16<<" storage8="<<f12.storageBuffer8BitAccess<<" storage16="<<f11.storageBuffer16BitAccess<<"\n";
 o<<"shaderIntegerDotProduct="<<f13.shaderIntegerDotProduct<<" i8signedAccel="<<p13.integerDotProduct8BitSignedAccelerated<<" packedSignedAccel="<<p13.integerDotProduct4x8BitPackedSignedAccelerated<<"\n";
 o<<"coopmat_ext="<<coop<<" coopmat_feature="<<fc.cooperativeMatrix<<" external_host_ext="<<has(VK_EXT_EXTERNAL_MEMORY_HOST_EXTENSION_NAME)<<"\n";
 o<<"subgroupSize="<<sub.subgroupSize<<" subgroupOps="<<sub.supportedOperations<<" maxSharedBytes="<<props.limits.maxComputeSharedMemorySize<<" maxStorageBufferRange="<<props.limits.maxStorageBufferRange<<"\n";
 return o.str();
}
