#include <jni.h>
#include <atomic>
#include <string>
std::string run_ggml_smoke();
extern "C" JNIEXPORT jstring JNICALL Java_app_mobilemoe_vulkanops_OpActivity_runNative(JNIEnv* env,jclass){
 static std::atomic<bool> used{false};
 if(used.exchange(true))return env->NewStringUTF("Already attempted. Restart app process.");
 const auto out=run_ggml_smoke();
 return env->NewStringUTF(out.c_str());
}
