#include <jni.h>
#include <atomic>
#include <functional>
#include <stdexcept>
#include <string>
std::string run_ggml_smoke(const std::function<void(const std::string&)>&);
extern "C" JNIEXPORT jstring JNICALL Java_app_mobilemoe_vulkanops_OpActivity_runNative(JNIEnv* env,jclass,jobject listener){
 static std::atomic<bool> used{false};
 if(used.exchange(true))return env->NewStringUTF("Already attempted. Restart app process.");
 if(!listener)return env->NewStringUTF("FAIL: progress listener missing");
 jclass cls=env->GetObjectClass(listener);if(!cls)return nullptr;
 jmethodID callback=env->GetMethodID(cls,"onProgress","(Ljava/lang/String;)V");
 env->DeleteLocalRef(cls);
 if(!callback||env->ExceptionCheck())return nullptr;
 auto progress=[&](const std::string& msg){
  if(msg.size()>32768)throw std::runtime_error("progress report too long");
  jstring value=env->NewStringUTF(msg.c_str());
  if(!value||env->ExceptionCheck())throw std::runtime_error("progress allocation");
  env->CallVoidMethod(listener,callback,value);env->DeleteLocalRef(value);
  if(env->ExceptionCheck())throw std::runtime_error("progress callback failed");
 };
 auto result=run_ggml_smoke(progress);
 if(env->ExceptionCheck())return nullptr;
 return env->NewStringUTF(result.c_str());
}
