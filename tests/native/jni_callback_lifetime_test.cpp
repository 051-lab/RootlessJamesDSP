#include <cstdio>
#include <cstdlib>
#include <cstdarg>
#include <cmath>
// Host libc exports ::log; Android logging namespace is isolated in this fixture.
#define log jdsp_host_log
#define NO_CRASHLYTICS 1
#include "../../app/src/main/cpp/libjamesdsp-wrapper/JamesDspWrapper.cpp"
// Keep real Java object type information available to host UBSan/vptr.
#undef TAG
#include "../../app/src/main/cpp/libjamesdsp-wrapper/JArrayList.cpp"
#undef TAG
#include "../../app/src/main/cpp/libjamesdsp-wrapper/EelVmVariable.cpp"
extern "C" {
#include "../../app/src/main/cpp/EELStdOutExtension.c"
}
namespace log {void toCrashlytics(const char*,const char*,const char*,...) {}}
#define CHECK(x) do{if(!(x)){std::fprintf(stderr,"FAIL %d: %s\n",__LINE__,#x);std::abort();}}while(0)
static jlong handle;
static int globals=1,locals=0,notifications=0;
static bool pending=false,throwExec=false,closeResult=false,vdc=false;
static const char* text(JNIEnv*,jstring string,jboolean*) {return reinterpret_cast<const char*>(string);}
static void releaseText(JNIEnv*,jstring,const char*){}
static jobject local(JNIEnv*,jobject object){++locals;return object;}
static void deleteLocal(JNIEnv*,jobject){--locals;}
static void deleteGlobal(JNIEnv*,jobject){--globals;}
static jboolean noException(JNIEnv*){return pending;}
static void notify(JNIEnv* env,jobject,jmethodID method,va_list) {
    CHECK(locals==1);++notifications;
    if(method==reinterpret_cast<jmethodID>(1)) {
        auto* wrapper=castWrapper(handle);
        CHECK(static_cast<JamesDSPLib*>(wrapper->dsp)->liveprogEnabled);
    }
    if((method==reinterpret_cast<jmethodID>(1) && !closeResult) ||
       (method==reinterpret_cast<jmethodID>(2) && closeResult) ||
       method==reinterpret_cast<jmethodID>(3)) {
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(env,nullptr,handle);
        CHECK(globals==0);
    }
    if(throwExec && method==reinterpret_cast<jmethodID>(1))pending=true;
}
int main(int argc,char** argv){
    throwExec=argc>1 && std::string(argv[1])=="throw";
    closeResult=argc>1 && std::string(argv[1])=="result";
    vdc=argc>1 && std::string(argv[1])=="vdc";
    JNINativeInterface functions{};
    functions.GetStringUTFChars=text;functions.ReleaseStringUTFChars=releaseText;
    functions.NewLocalRef=local;functions.DeleteLocalRef=deleteLocal;functions.DeleteGlobalRef=deleteGlobal;
    functions.CallVoidMethodV=notify;functions.ExceptionCheck=noException;
    JNIEnv env{&functions};
    retainGlobalMemory();
    auto* wrapper=new JamesDspWrapper{};
    auto* dsp=static_cast<JamesDSPLib*>(std::calloc(1,sizeof(JamesDSPLib)));
    JamesDSPInit(dsp,64,48000);wrapper->dsp=dsp;
    wrapper->callbackInterface=reinterpret_cast<jobject>(1);
    wrapper->callbackOnLiveprogExec=reinterpret_cast<jmethodID>(1);
    wrapper->callbackOnVdcParseError=reinterpret_cast<jmethodID>(3);
    wrapper->callbackOnLiveprogResult=reinterpret_cast<jmethodID>(2);
    liveWrappers.insert(wrapper);handle=reinterpret_cast<jlong>(wrapper);
    const char* source="@sample\nspl0*=.5;spl1*=.5;";
    if(vdc)CHECK(!Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setVdc(&env,nullptr,handle,true,reinterpret_cast<jstring>(const_cast<char*>(""))));
    else CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setLiveprog(&env,nullptr,handle,true,reinterpret_cast<jstring>(2),reinterpret_cast<jstring>(const_cast<char*>(source))));
    CHECK(notifications==((throwExec || vdc)?1:2) && globals==0 && locals==0);
    std::puts("JNI control callbacks may close engine after native commit PASS");
}
