#include <jni.h>
#include <cstdint>
#include <vector>
#include <string>
#include <cstring>
#include <atomic>
std::string run_smoke(const std::vector<uint32_t>&);
extern "C" JNIEXPORT jstring JNICALL Java_app_mobilemoe_vulkan_SmokeActivity_runNative(JNIEnv* env,jclass,jbyteArray bytes){
 static std::atomic<bool> used{false};
 if(used.exchange(true))return env->NewStringUTF("Already attempted. Restart app process.");
 if(!bytes)return env->NewStringUTF("FAIL: missing shader");
 const jsize n=env->GetArrayLength(bytes);if(n<20||n>262144||n%4)return env->NewStringUTF("FAIL: invalid shader size");
 std::vector<uint32_t> words(n/4);env->GetByteArrayRegion(bytes,0,n,reinterpret_cast<jbyte*>(words.data()));
 if(env->ExceptionCheck())return nullptr;
 auto result=run_smoke(words);return env->NewStringUTF(result.c_str());
}
