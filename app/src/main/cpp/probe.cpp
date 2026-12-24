#include <jni.h>
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <dlfcn.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/auxv.h>
#include <cerrno>
#include <cstring>
#include <cstdlib>
#include <chrono>
#include <sstream>
#include <vector>
#include <iomanip>
#include "budget.h"
using Clock=std::chrono::steady_clock;
static std::string ver(uint32_t v) {
 return std::to_string(VK_VERSION_MAJOR(v))+"."+std::to_string(VK_VERSION_MINOR(v))+"."+std::to_string(VK_VERSION_PATCH(v));
}
static jstring out(JNIEnv* e,const std::string& s) { return e->NewStringUTF(s.c_str()); }
extern "C" JNIEXPORT jlongArray JNICALL Java_app_mobilemoe_chat_benchmark_MainActivity_nativeBudget(
 JNIEnv* e,jclass,jlong a,jlong total,jlong threshold,jlong current,jint thermal,jboolean low,jint cores) {
 auto d=mmoe::decide(a,total,threshold,current,thermal,low,cores);
 jlong v[]={d.cap,d.reserve,d.extra,d.threads,d.reason};
 auto arr=e->NewLongArray(5); if(arr)e->SetLongArrayRegion(arr,0,5,v); return arr;
}
extern "C" JNIEXPORT jstring JNICALL Java_app_mobilemoe_chat_benchmark_MainActivity_nativeHardware(JNIEnv* e,jclass) {
 std::ostringstream s;
 s<<"ABI: "<<(sizeof(void*)==8?"64-bit":"32-bit")<<"\nPage size: "<<sysconf(_SC_PAGESIZE)
  <<" B\nHWCAP: 0x"<<std::hex<<getauxval(AT_HWCAP)<<"\nHWCAP2: 0x"<<getauxval(AT_HWCAP2)<<std::dec<<"\n";
 void* lib=dlopen("libvulkan.so",RTLD_NOW|RTLD_LOCAL);
 if(!lib){s<<"Vulkan loader unavailable";return out(e,s.str());}
 auto get=reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(lib,"vkGetInstanceProcAddr"));
 if(!get){dlclose(lib);s<<"Vulkan entry unavailable";return out(e,s.str());}
 auto ev=reinterpret_cast<PFN_vkEnumerateInstanceVersion>(get(VK_NULL_HANDLE,"vkEnumerateInstanceVersion"));
 uint32_t loader=VK_API_VERSION_1_0;
 if(ev&&ev(&loader)!=VK_SUCCESS)loader=VK_API_VERSION_1_0;
 s<<"Vulkan loader API: "<<ver(loader)<<"\n";
 auto create=reinterpret_cast<PFN_vkCreateInstance>(get(VK_NULL_HANDLE,"vkCreateInstance"));
 VkApplicationInfo app{}; app.sType=VK_STRUCTURE_TYPE_APPLICATION_INFO; app.pApplicationName="Local benchmark"; app.apiVersion=VK_API_VERSION_1_0;
 VkInstanceCreateInfo info{}; info.sType=VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO; info.pApplicationInfo=&app;
 VkInstance instance=VK_NULL_HANDLE;
 VkResult r=create?create(&info,nullptr,&instance):VK_ERROR_INITIALIZATION_FAILED;
 if(r!=VK_SUCCESS){s<<"vkCreateInstance FAILED "<<r;dlclose(lib);return out(e,s.str());}
 auto destroy=reinterpret_cast<PFN_vkDestroyInstance>(get(instance,"vkDestroyInstance"));
 auto enumerate=reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(get(instance,"vkEnumeratePhysicalDevices"));
 auto props=reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(get(instance,"vkGetPhysicalDeviceProperties"));
 auto qs=reinterpret_cast<PFN_vkGetPhysicalDeviceQueueFamilyProperties>(get(instance,"vkGetPhysicalDeviceQueueFamilyProperties"));
 uint32_t n=0;
 if(enumerate&&props&&qs&&enumerate(instance,&n,nullptr)==VK_SUCCESS&&n>0&&n<=32){
   std::vector<VkPhysicalDevice> devices(n);
   if(enumerate(instance,&n,devices.data())==VK_SUCCESS) {
    for(uint32_t i=0;i<n;i++) {
      VkPhysicalDeviceProperties p{};props(devices[i],&p);
      uint32_t count=0;qs(devices[i],&count,nullptr);
      bool compute=false;
      if(count>0&&count<=256){
       std::vector<VkQueueFamilyProperties> f(count);qs(devices[i],&count,f.data());
       for(uint32_t j=0;j<count;j++) if(f[j].queueCount&&(f[j].queueFlags&VK_QUEUE_COMPUTE_BIT))compute=true;
      }
      s<<"GPU["<<i<<"]: "<<p.deviceName<<"\n  API "<<ver(p.apiVersion)<<" driver raw "<<p.driverVersion<<"\n  compute queue="<<(compute?"yes":"no")<<"\n";
    }
   } else s<<"Vulkan enumeration FAILED\n";
 } else s<<"No enumerated Vulkan physical device\n";
 if(destroy)destroy(instance,nullptr);
 dlclose(lib);
 s<<"Enumeration only: no GPU inference or shader execution tested.";
 return out(e,s.str());
}
static bool writeAll(int fd,const unsigned char* p,size_t n) {
 while(n){ssize_t w=write(fd,p,n);if(w<0&&errno==EINTR)continue;if(w<=0)return false;p+=w;n-=w;}return true;
}
extern "C" JNIEXPORT jstring JNICALL Java_app_mobilemoe_chat_benchmark_MainActivity_nativeStorage(JNIEnv* e,jclass,jstring path) {
 if(!path)return out(e,"File unavailable");
 const char* raw=e->GetStringUTFChars(path,nullptr); if(!raw)return out(e,"Path unavailable");
 std::string p(raw);e->ReleaseStringUTFChars(path,raw);
 constexpr size_t block=4*1024*1024, blocks=16, size=block*blocks;
 void* ptr=nullptr;if(posix_memalign(&ptr,65536,block)!=0)return out(e,"Buffer allocation failed");
 auto* bytes=static_cast<unsigned char*>(ptr);
 int fd=open(p.c_str(),O_WRONLY|O_TRUNC|O_CLOEXEC|O_NOFOLLOW);
 if(fd<0){free(ptr);return out(e,"Temporary file open failed");}
 uint32_t x=0x91b542f3; bool ok=true;
 // Prepare distinct nonzero pseudorandom blocks outside the timed read.
 for(size_t b=0;b<blocks&&ok;b++) {
  for(size_t i=0;i<block;i+=4){x^=x<<13;x^=x>>17;x^=x<<5;memcpy(bytes+i,&x,4);}
  ok=writeAll(fd,bytes,block);
 }
 if(ok)ok=fsync(fd)==0;
 close(fd);
 if(!ok){free(ptr);return out(e,"Temporary file preparation failed");}
 std::ostringstream s;s<<std::fixed<<std::setprecision(3);
 for(int run=1;run<=3;run++) {
   fd=open(p.c_str(),O_RDONLY|O_CLOEXEC|O_NOFOLLOW|O_DIRECT);
   if(fd<0){s<<"O_DIRECT unavailable (errno="<<errno<<"); no cached fallback.";break;}
   auto start=Clock::now();size_t sum=0;int err=0;
   while(sum<size){ssize_t n=read(fd,bytes,block);if(n<0&&errno==EINTR)continue;if(n<=0){err=n<0?errno:EIO;break;}sum+=static_cast<size_t>(n);}
   auto sec=std::chrono::duration<double>(Clock::now()-start).count();close(fd);
   if(err||sum!=size||sec<=0){s<<"Direct read failed errno="<<err<<" bytes="<<sum;break;}
   s<<"Direct read "<<run<<": "<<sec<<" s, "<<sum/sec/1e9<<" GB/s ("<<sum/sec/(1024.0*1024*1024)<<" GiB/s)\n";
 }
 free(ptr);s<<"64 MiB per pass. Sequential-file throughput, not expert random-I/O or model generation.";
 return out(e,s.str());
}
