#define main legacyFixtureMain
#include "jni_callback_lifetime_test.cpp"
#undef main
#include "../../app/src/main/cpp/libjamesdsp-wrapper/LiveprogCandidates.h"
struct PreparedSnapshot {
    jlong candidate=0,generation=0,sourceLine=0,sectionLine=0;
    jint runtimeCode=0,loadCode=0,kind=0,section=0;
    std::u16string message;
};
static PreparedSnapshot prepared;
static std::u16string javaText;
static bool failObject=false,closeOnObject=false;
static jclass findClass(JNIEnv*,const char* name) {
    CHECK(std::strstr(name,"LiveprogNativePrepared") || std::strstr(name,"Exception") || std::strstr(name,"Error"));
    ++locals;return reinterpret_cast<jclass>(6);
}
static jmethodID candidateMethod(JNIEnv* env,jclass klass,const char* name,const char* signature) {
    if(!std::strcmp(name,"<init>")) {
        CHECK(!std::strcmp(signature,"(JJIIIIJJLjava/lang/String;)V"));
        return reinterpret_cast<jmethodID>(5);
    }
    return methodId(env,klass,name,signature);
}
static void byteRegion(JNIEnv*,jbyteArray input,jsize offset,jsize count,jbyte* output) {
    auto* array=reinterpret_cast<HostArray*>(input);
    CHECK(offset==0 && count==array->length);
    std::memcpy(output,array->data,static_cast<size_t>(count));
}
static jstring utf16(JNIEnv*,const jchar* text,jsize length) {
    javaText.clear();for(jsize i=0;i<length;++i)javaText.push_back(text[i]);
    ++locals;return reinterpret_cast<jstring>(&javaText);
}
static jint throwJava(JNIEnv*,jclass,const char*) {pending=true;return 0;}
static jobject constructPrepared(JNIEnv* env,jclass,jmethodID method,va_list args) {
    CHECK(method==reinterpret_cast<jmethodID>(5));
    prepared.candidate=va_arg(args,jlong);prepared.generation=va_arg(args,jlong);
    prepared.runtimeCode=va_arg(args,jint);prepared.loadCode=va_arg(args,jint);
    prepared.kind=va_arg(args,jint);prepared.section=va_arg(args,jint);
    prepared.sourceLine=va_arg(args,jlong);prepared.sectionLine=va_arg(args,jlong);
    CHECK(va_arg(args,jstring)==reinterpret_cast<jstring>(&javaText));prepared.message=javaText;
    if(closeOnObject)Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(env,nullptr,handle);
    if(failObject){pending=true;return nullptr;}
    ++locals;return reinterpret_cast<jobject>(&prepared);
}
#ifndef JDSP_CANDIDATE_FIXTURE_NO_MAIN
int main() {
    globals=0;locals=0;
    JNINativeInterface table{};
    table.NewGlobalRef=global;table.GetObjectClass=objectClass;table.GetMethodID=candidateMethod;
    table.NewLocalRef=local;table.DeleteLocalRef=deleteLocal;table.DeleteGlobalRef=deleteGlobal;
    table.FindClass=findClass;table.GetArrayLength=arrayLength;table.GetByteArrayRegion=byteRegion;
    table.NewString=utf16;table.NewObjectV=constructPrepared;table.ThrowNew=throwJava;table.ExceptionCheck=noException;
    JNIEnv env{&table};
    handle=Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_alloc(&env,nullptr,reinterpret_cast<jobject>(1));
    CHECK(handle>0 && globals==1 && locals==0);
    auto prepare=[&](const std::string& source) {
        HostArray input{const_cast<char*>(source.data()),static_cast<jsize>(source.size())};
        auto object=Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_prepareLiveprogCandidate(&env,nullptr,handle,reinterpret_cast<jbyteArray>(&input));
        CHECK(object && !pending);auto copy=prepared;env.DeleteLocalRef(object);CHECK(locals==0);return copy;
    };
    const std::string source="@init\n// \xf0\x9f\x98\x80\ngain=.5;\n@sample\nspl0*=gain;spl1*=gain;";
    auto first=prepare(source);CHECK(first.candidate>0 && first.runtimeCode==LIVEPROG_RUNTIME_OK);
    {
        auto current=wrapperRegistry.acquire(handle,false);
        CHECK(current->session->withControl([](dspsys* dsp,LiveProgRuntime*){
            JLimiterSetEnabled(dsp,0);originalProcess=dsp->processFloatMultiplexd;dsp->processFloatMultiplexd=holdProcess;
        }));
    }
    float in[128]{},out[128]{};
    auto audio=std::async(std::launch::async,[&]{auto current=wrapperRegistry.acquire(handle,false);CHECK(current->session->tryProcess(PcmFormat::F32,in,out,64));});
    while(!processHeld.load())std::this_thread::yield();
    auto preparing=std::async(std::launch::async,[&]{return prepare(source);});
    CHECK(preparing.wait_for(std::chrono::seconds(1))==std::future_status::ready);
    auto concurrent=preparing.get();CHECK(concurrent.runtimeCode==LIVEPROG_RUNTIME_OK && concurrent.candidate>0);
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_discardLiveprogCandidate(&env,nullptr,handle,concurrent.candidate)==LIVEPROG_RUNTIME_OK);
    auto publishing=std::async(std::launch::async,[&]{return Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(&env,nullptr,handle,first.candidate,true);});
    CHECK(publishing.wait_for(std::chrono::seconds(1))==std::future_status::ready);
    CHECK(publishing.get()==LIVEPROG_RUNTIME_BUSY);
    releaseProcess=true;audio.get();
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(&env,nullptr,handle,first.candidate,true)==LIVEPROG_RUNTIME_OK);
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(&env,nullptr,handle,first.candidate,true)==LIVEPROG_RUNTIME_INVALID);
    for(auto& x:in)x=.5f;
    {auto current=wrapperRegistry.acquire(handle,false);CHECK(current->session->tryProcess(PcmFormat::F32,in,out,64));}
    for(auto x:out)CHECK(std::fabs(x-.25f)<.00001f);
    auto stale=prepare(source),latest=prepare(source);
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(&env,nullptr,handle,latest.candidate,false)==LIVEPROG_RUNTIME_OK);
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(&env,nullptr,handle,stale.candidate,true)==LIVEPROG_RUNTIME_STALE);
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_discardLiveprogCandidate(&env,nullptr,handle,stale.candidate)==LIVEPROG_RUNTIME_OK);
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_discardLiveprogCandidate(&env,nullptr,handle,stale.candidate)==LIVEPROG_RUNTIME_INVALID);
    auto invalid=prepare("@sample\nspl0=;");
    CHECK(!invalid.candidate && invalid.runtimeCode==LIVEPROG_RUNTIME_FAILED && invalid.section==LIVEPROG_SECTION_SAMPLE && invalid.sourceLine==2 && !invalid.message.empty());
    CHECK(prepare(std::string("a\0b",3)).runtimeCode==LIVEPROG_RUNTIME_REJECTED);
    CHECK(prepare("\xc0\x80").runtimeCode==LIVEPROG_RUNTIME_REJECTED);
    auto enabledState=[&](bool expected) {
        auto current=wrapperRegistry.acquire(handle,false);
        CHECK(current->session->withControl([&](dspsys*,LiveProgRuntime* runtime){
            LiveProgSlotInfo info{};CHECK(LiveProgRuntimeGetSlotInfo(runtime,0,&info)==LIVEPROG_RUNTIME_OK);
            CHECK(bool(info.enabled)==expected);
        }));
    };
    Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_freezeLiveprogExecution(&env,nullptr,handle,true);
    auto frozen=prepare(source);
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(&env,nullptr,handle,frozen.candidate,true)==LIVEPROG_RUNTIME_OK);
    enabledState(false);
    Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_freezeLiveprogExecution(&env,nullptr,handle,false);
    enabledState(true);
    Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_freezeLiveprogExecution(&env,nullptr,handle,true);
    auto disabled=prepare(source);
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(&env,nullptr,handle,disabled.candidate,false)==LIVEPROG_RUNTIME_OK);
    Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_freezeLiveprogExecution(&env,nullptr,handle,false);
    enabledState(false);
    failObject=true;
    HostArray input{const_cast<char*>(source.data()),static_cast<jsize>(source.size())};
    CHECK(!Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_prepareLiveprogCandidate(&env,nullptr,handle,reinterpret_cast<jbyteArray>(&input)));
    CHECK(pending && locals==0 && prepared.candidate>0);pending=false;failObject=false;
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_discardLiveprogCandidate(&env,nullptr,handle,prepared.candidate)==LIVEPROG_RUNTIME_INVALID);
    // Result construction can reenter close: no native admission/registry lease may remain held.
    closeOnObject=true;auto closed=prepare(source);CHECK(closed.candidate>0 && globals==0);
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(&env,nullptr,handle,closed.candidate,true)==LIVEPROG_RUNTIME_INVALID);
    CHECK(locals==0 && notifications==0);
    std::puts("actual JNI owned prepare/publish/discard, BUSY/stale, diagnostics and reentrant close PASS");
}

#endif
