#include <cstdio>
#include <cstdlib>
#include <cstdarg>
#include <cmath>
#include <thread>
#include <atomic>
#include <future>
#include <chrono>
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
static std::atomic<bool> processHeld{false},releaseProcess{false};
static void (*originalProcess)(dspsys*,float*,float*,size_t)=nullptr;
static void holdProcess(dspsys* dsp,float* input,float* output,size_t frames){
    processHeld.store(true,std::memory_order_release);
    while(!releaseProcess.load(std::memory_order_acquire))std::this_thread::yield();
    originalProcess(dsp,input,output,frames);
}
static int globals=1,locals=0,notifications=0;
static bool pending=false,throwExec=false,closeResult=false,vdc=false,stdoutMode=false,runtimeMode=false;
static bool unicodeOutput=false,outputUtf16=false;
static std::u16string callbackText;
static jstring callbackString(JNIEnv*,const jchar* text,jsize size){callbackText.clear();for(jsize i=0;i<size;++i)callbackText.push_back(text[i]);outputUtf16=true;++locals;return reinterpret_cast<jstring>(&callbackText);}
struct HostArray {void* data;jsize length;};
static jsize arrayLength(JNIEnv*,jarray array){return reinterpret_cast<HostArray*>(array)->length;}
static jfloat* floats(JNIEnv*,jfloatArray array,jboolean*){return static_cast<jfloat*>(reinterpret_cast<HostArray*>(array)->data);}
static void releaseFloats(JNIEnv*,jfloatArray,jfloat*,jint){}
static jshort* shorts(JNIEnv*,jshortArray array,jboolean*){return static_cast<jshort*>(reinterpret_cast<HostArray*>(array)->data);}
static jint* ints(JNIEnv*,jintArray array,jboolean*){return static_cast<jint*>(reinterpret_cast<HostArray*>(array)->data);}
static void releaseShorts(JNIEnv*,jshortArray,jshort*,jint){}
static void releaseInts(JNIEnv*,jintArray,jint*,jint){}

static jstring newString(JNIEnv*,const char* text){++locals;return reinterpret_cast<jstring>(const_cast<char*>(text));}
static const char* text(JNIEnv*,jstring string,jboolean*) {return reinterpret_cast<const char*>(string);}
static void releaseText(JNIEnv*,jstring,const char*){}
static jobject local(JNIEnv*,jobject object){++locals;return object;}
static void deleteLocal(JNIEnv*,jobject){--locals;}
static void deleteGlobal(JNIEnv*,jobject){--globals;}
static jobject global(JNIEnv*,jobject object){++globals;return object;}
static jclass objectClass(JNIEnv*,jobject){++locals;return reinterpret_cast<jclass>(5);}
static jmethodID methodId(JNIEnv*,jclass,const char* name,const char*){
    if(!std::strcmp(name,"onLiveprogExec"))return reinterpret_cast<jmethodID>(1);
    if(!std::strcmp(name,"onLiveprogResult"))return reinterpret_cast<jmethodID>(2);
    if(!std::strcmp(name,"onVdcParseError"))return reinterpret_cast<jmethodID>(3);
    if(!std::strcmp(name,"onLiveprogOutput"))return reinterpret_cast<jmethodID>(4);
    return nullptr;
}
static jboolean noException(JNIEnv*){return pending;}
static void notify(JNIEnv* env,jobject,jmethodID method,va_list arguments) {
    if(runtimeMode)return;
    if(stdoutMode){
        if(method!=reinterpret_cast<jmethodID>(4))return;
        CHECK(locals==2);++notifications;
        CHECK(!unicodeOutput || outputUtf16);
        auto message=va_arg(arguments,jstring);
        if(outputUtf16) {
            const auto expected=notifications==1?(unicodeOutput?u"init1\U0001f600":u"init1"):notifications==2?u"init2":u"audio";
            CHECK(*reinterpret_cast<std::u16string*>(message)==expected);
        } else CHECK(!std::strcmp(reinterpret_cast<const char*>(message),notifications==1?"init1":notifications==2?"init2":"audio"));
        if(notifications==1)Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(env,nullptr,handle);
        return;
    }
    CHECK(locals==1);++notifications;
    if(method==reinterpret_cast<jmethodID>(1)) {
        auto current=wrapperRegistry.acquire(static_cast<uint64_t>(handle),false);
        auto* wrapper=current.get();
        CHECK(wrapper);
        CHECK(wrapper->session->withControl([](dspsys*,LiveProgRuntime* runtime){LiveProgSlotInfo info;CHECK(LiveProgRuntimeGetSlotInfo(runtime,0,&info)==LIVEPROG_RUNTIME_OK && info.enabled);}));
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
    if(argc>1 && std::string(argv[1])=="threads"){
        JamesDspWrapper first{},second{};std::atomic<int> ready{0},written{0};
        auto produce=[&](JamesDspWrapper* owner,char* text){StdoutScope scope(owner);++ready;while(ready.load()!=2)std::this_thread::yield();writeCircularStringBuf(text);++written;while(written.load()!=2)std::this_thread::yield();};
        char one[]="one",two[]="two";
        std::thread a(produce,&first,one),b(produce,&second,two);a.join();b.join();
        auto firstBatch=first.output.take(),secondBatch=second.output.take();
        CHECK(firstBatch.count==1 && !std::strcmp(firstBatch.messages[0].text,"one"));
        CHECK(secondBatch.count==1 && !std::strcmp(secondBatch.messages[0].text,"two"));
        CHECK(!isStdOutHandlerSet());return 0;
    }
    runtimeMode=argc>1 && std::string(argv[1])=="runtime";
    unicodeOutput=argc>1 && std::string(argv[1])=="stdout_unicode";
    stdoutMode=unicodeOutput || (argc>1 && std::string(argv[1])=="stdout");
    throwExec=argc>1 && std::string(argv[1])=="throw";
    closeResult=argc>1 && std::string(argv[1])=="result";
    vdc=argc>1 && std::string(argv[1])=="vdc";
    JNINativeInterface functions{};
    functions.NewGlobalRef=global;functions.GetObjectClass=objectClass;functions.GetMethodID=methodId;
    functions.GetStringUTFChars=text;functions.ReleaseStringUTFChars=releaseText;
    functions.NewLocalRef=local;functions.DeleteLocalRef=deleteLocal;functions.DeleteGlobalRef=deleteGlobal;
    functions.GetShortArrayElements=shorts;functions.ReleaseShortArrayElements=releaseShorts;
    functions.GetIntArrayElements=ints;functions.ReleaseIntArrayElements=releaseInts;
    functions.NewString=callbackString;functions.NewStringUTF=newString;functions.GetArrayLength=arrayLength;functions.GetFloatArrayElements=floats;functions.ReleaseFloatArrayElements=releaseFloats;
    functions.CallVoidMethodV=notify;functions.ExceptionCheck=noException;
    JNIEnv env{&functions};
    if(argc>1 && std::string(argv[1])=="alloc"){
        globals=0;
        auto first=Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_alloc(&env,nullptr,reinterpret_cast<jobject>(1));
        CHECK(first>0 && globals==1 && locals==0);
        {auto current=wrapperRegistry.acquire(static_cast<uint64_t>(first),false);CHECK(current->session->withControl([](dspsys* dsp,LiveProgRuntime* runtime){CHECK(dsp->liveprogEngineBridge!=nullptr);LiveProgRuntimeInfo info;CHECK(LiveProgRuntimeGetInfo(runtime,&info)==LIVEPROG_RUNTIME_OK && info.slotCount==1);}));}
        CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_isHandleValid(&env,nullptr,first));
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(&env,nullptr,first);
        CHECK(globals==0 && !Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_isHandleValid(&env,nullptr,first));
        auto second=Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_alloc(&env,nullptr,reinterpret_cast<jobject>(1));
        CHECK(second>first && globals==1 && locals==0);
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(&env,nullptr,first);
        CHECK(globals==1 && Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_isHandleValid(&env,nullptr,second));
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(&env,nullptr,second);
        CHECK(globals==0);return 0;
    }
    auto* wrapper=new JamesDspWrapper{};
    wrapper->session=AndroidDspSession::create(48000,64);CHECK(wrapper->session);
    wrapper->callbackInterface=reinterpret_cast<jobject>(1);
    wrapper->callbackOnLiveprogExec=reinterpret_cast<jmethodID>(1);
    wrapper->callbackOnLiveprogOutput=reinterpret_cast<jmethodID>(4);
    wrapper->callbackOnVdcParseError=reinterpret_cast<jmethodID>(3);
    wrapper->callbackOnLiveprogResult=reinterpret_cast<jmethodID>(2);
    handle=static_cast<jlong>(wrapperRegistry.insert(std::unique_ptr<JamesDspWrapper>(wrapper)));
    if(argc>1 && std::string(argv[1])=="handles"){
        CHECK(wrapper->session->withControl([](dspsys* dsp,LiveProgRuntime*){originalProcess=dsp->processFloatMultiplexd;dsp->processFloatMultiplexd=holdProcess;}));
        float input[128]{},output[128]{};HostArray in{input,128},out{output,128};
        auto processing=std::async(std::launch::async,[&]{Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processFloat(&env,nullptr,handle,reinterpret_cast<jfloatArray>(&in),reinterpret_cast<jfloatArray>(&out),0,128);});
        while(!processHeld.load(std::memory_order_acquire))std::this_thread::yield();
        auto closing=std::async(std::launch::async,[&]{Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(&env,nullptr,handle);});
        const auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(2);
        while(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_isHandleValid(&env,nullptr,handle)){
            CHECK(std::chrono::steady_clock::now()<deadline);std::this_thread::yield();
        }
        CHECK(closing.wait_for(std::chrono::milliseconds(25))==std::future_status::timeout);
        releaseProcess.store(true,std::memory_order_release);processing.get();closing.get();
        CHECK(globals==0);
        CHECK(!Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_isHandleValid(&env,nullptr,handle));
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(&env,nullptr,handle);
        // Stale/denied entry preserves exactly the valid submitted range.
        float fIn[8]={1,2,3,4,5,6,7,8},fOut[8]={};
        jshort sIn[8]={1,2,3,4,5,6,7,8},sOut[8]={};
        jint iIn[8]={1,2,3,4,5,6,7,8},iOut[8]={};
        HostArray fi{fIn,8},fo{fOut,8},si{sIn,8},so{sOut,8},ii{iIn,8},io{iOut,8};
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processFloat(&env,nullptr,handle,reinterpret_cast<jfloatArray>(&fi),reinterpret_cast<jfloatArray>(&fo),2,4);
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processInt16(&env,nullptr,handle,reinterpret_cast<jshortArray>(&si),reinterpret_cast<jshortArray>(&so),2,4);
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processInt32(&env,nullptr,handle,reinterpret_cast<jintArray>(&ii),reinterpret_cast<jintArray>(&io),2,4);
        for(int i=0;i<4;++i)CHECK(fOut[i]==fIn[i+2] && sOut[i]==sIn[i+2] && iOut[i]==iIn[i+2]);
        CHECK(fOut[4]==0 && sOut[4]==0 && iOut[4]==0);
        fo.length=2;
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processFloat(&env,nullptr,handle,reinterpret_cast<jfloatArray>(&fi),reinterpret_cast<jfloatArray>(&fo),0,4);
        CHECK(fOut[0]==3 && fOut[1]==4);
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processFloat(&env,nullptr,handle,reinterpret_cast<jfloatArray>(&fi),reinterpret_cast<jfloatArray>(&fi),2,4);
        CHECK(fIn[0]==3 && fIn[1]==4 && fIn[2]==5 && fIn[3]==6 && fIn[4]==5);
        auto packed=reinterpret_cast<jbooleanArray>(&si);
        CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processInt24Packed(&env,nullptr,handle,packed)==packed);
        auto unpacked=reinterpret_cast<jintArray>(&ii);
        CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processInt8U24(&env,nullptr,handle,unpacked)==unpacked);
        return 0;
    }
    if(runtimeMode){
        CHECK(wrapper->session->withControl([](dspsys* dsp,LiveProgRuntime*){JLimiterSetEnabled(dsp,0);}));
        auto load=[&](const char* source,bool enabled){return Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setLiveprog(&env,nullptr,handle,enabled,reinterpret_cast<jstring>(2),reinterpret_cast<jstring>(const_cast<char*>(source)));};
        const char* program="@init\ngain=.5;counter=0;\n@slider\ncoefficient=gain;\n@block\nactive_gain=coefficient;\n@sample\ncounter+=1;spl0*=active_gain;spl1*=active_gain;";
        float input[128],output[130];for(float& value:input)value=.5f;
        HostArray in{input,128},out{output+1,128};
        auto process=[&](float expected){output[0]=123;output[129]=456;
            Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processFloat(&env,nullptr,handle,reinterpret_cast<jfloatArray>(&in),reinterpret_cast<jfloatArray>(&out),0,128);
            CHECK(output[0]==123 && output[129]==456);
            for(int i=1;i<=128;++i)CHECK(std::fabs(output[i]-expected)<0.00001f);
        };
        CHECK(load(program,true));process(.25f);
        CHECK(!load("@sample\nspl0=;",false));process(.25f); // active source/enable survive
        CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_manipulateEelVariable(&env,nullptr,handle,reinterpret_cast<jstring>(const_cast<char*>("gain")),.25f));process(.125f);
        jshort sIn[128],sOut[128];jint iIn[128],iOut[128];
        for(int i=0;i<128;++i){sIn[i]=16384;iIn[i]=536870912;}
        HostArray si{sIn,128},so{sOut,128},ii{iIn,128},io{iOut,128};
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processInt16(&env,nullptr,handle,reinterpret_cast<jshortArray>(&si),reinterpret_cast<jshortArray>(&so),0,128);
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processInt32(&env,nullptr,handle,reinterpret_cast<jintArray>(&ii),reinterpret_cast<jintArray>(&io),0,128);
        for(int i=0;i<128;++i)CHECK(sOut[i]==4096 && iOut[i]==134217728);
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_freezeLiveprogExecution(&env,nullptr,handle,true);process(.5f);
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_freezeLiveprogExecution(&env,nullptr,handle,false);process(.125f);
        std::atomic<bool> held{false},release{false};
        auto control=std::async(std::launch::async,[&]{auto current=wrapperRegistry.acquire(handle,false);CHECK(current->session->withControl([&](dspsys*,LiveProgRuntime*){held=true;while(!release.load())std::this_thread::yield();}));});
        while(!held.load())std::this_thread::yield();
        process(.5f); // nonblocking audio admission bypasses while control owns engine
        release=true;control.get();process(.125f);
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setDirectSamplingRate(&env,nullptr,handle,96000,false);
        CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setBlockSize(&env,nullptr,handle,256));process(.125f);
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setSamplingRate(&env,nullptr,handle,22050,false);
        CHECK(wrapper->session->withControl([](dspsys* dsp,LiveProgRuntime* runtime){LiveProgRuntimeInfo info;CHECK(LiveProgRuntimeGetInfo(runtime,&info)==LIVEPROG_RUNTIME_OK);CHECK(info.format.effectiveRate==dsp->fs && info.format.frameCapacity==dsp->workChannelCapacity && dsp->enableASRC);}));
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setDirectSamplingRate(&env,nullptr,handle,48000,false);
        CHECK(load(program,false));process(.5f);
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_freezeLiveprogExecution(&env,nullptr,handle,true);
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_freezeLiveprogExecution(&env,nullptr,handle,false);process(.5f); // unfreeze does not enable
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(&env,nullptr,handle);
        CHECK(globals==0 && locals==0);return 0;
    }
    const char* source="@sample\nspl0*=.5;spl1*=.5;";
    if(stdoutMode){
        const char* printing="@init\nprintf(\"init1\");printf(\"init2\");counter=0;\n@sample\ncounter==0 ? printf(\"audio\");counter+=1;";
        if(unicodeOutput)printing="@init\nprintf(\"init1\xf0\x9f\x98\x80\");printf(\"init2\");counter=0;\n@sample\ncounter==0 ? printf(\"audio\");counter+=1;";
        CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setLiveprog(&env,nullptr,handle,true,reinterpret_cast<jstring>(2),reinterpret_cast<jstring>(const_cast<char*>(printing))));
        CHECK(notifications==0);
        float input[128]{},output[128]{};HostArray in{input,128},out{output,128};
        Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processFloat(&env,nullptr,handle,reinterpret_cast<jfloatArray>(&in),reinterpret_cast<jfloatArray>(&out),0,128);
        CHECK(notifications==0);
        CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_drainLiveprogOutput(&env,nullptr,handle)==0);
        CHECK(notifications==3 && globals==0 && locals==0);return 0;
    }
    if(vdc)CHECK(!Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setVdc(&env,nullptr,handle,true,reinterpret_cast<jstring>(const_cast<char*>(""))));
    else CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setLiveprog(&env,nullptr,handle,true,reinterpret_cast<jstring>(2),reinterpret_cast<jstring>(const_cast<char*>(source))));
    CHECK(notifications==((throwExec || vdc)?1:2) && globals==0 && locals==0);
    std::puts("JNI control callbacks may close engine after native commit PASS");
    return 0;
}
