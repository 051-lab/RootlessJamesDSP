#define JDSP_CANDIDATE_FIXTURE_NO_MAIN
#include "jni_candidate_test.cpp"
struct ControlSnapshot {jint code=0,parameter=0;jlong generation=0;std::vector<std::u16string> names;std::vector<float> values;};
static ControlSnapshot controlResult;
static std::vector<std::u16string> namesArray;
static std::vector<float> valuesArray;
static bool closeOnControl=false,failControl=false;
static jclass controlClass(JNIEnv* env,const char* name) {
    if(std::strstr(name,"LiveprogNativeControl") || !std::strcmp(name,"java/lang/String")) {++locals;return reinterpret_cast<jclass>(7);}
    return findClass(env,name);
}
static jmethodID controlMethod(JNIEnv* env,jclass klass,const char* name,const char* signature) {
    if(!std::strcmp(signature,"(IIJ[Ljava/lang/String;[F)V"))return reinterpret_cast<jmethodID>(7);
    return candidateMethod(env,klass,name,signature);
}
static jobjectArray newNames(JNIEnv*,jsize count,jclass,jobject initial) {
    CHECK(!initial);namesArray.assign(count,u"");++locals;return reinterpret_cast<jobjectArray>(&namesArray);
}
static void setName(JNIEnv*,jobjectArray,jsize index,jobject name) {CHECK(name==reinterpret_cast<jobject>(&javaText));namesArray.at(index)=javaText;}
static jfloatArray newValues(JNIEnv*,jsize count) {valuesArray.assign(count,0);++locals;return reinterpret_cast<jfloatArray>(&valuesArray);}
static void setValues(JNIEnv*,jfloatArray,jsize start,jsize count,const jfloat* values) {
    CHECK(start==0 && static_cast<size_t>(count)==valuesArray.size());
    if(count)std::memcpy(valuesArray.data(),values,sizeof(float)*count);
}
static jobject constructControl(JNIEnv* env,jclass klass,jmethodID method,va_list args) {
    if(method!=reinterpret_cast<jmethodID>(7))return constructPrepared(env,klass,method,args);
    controlResult.code=va_arg(args,jint);controlResult.parameter=va_arg(args,jint);controlResult.generation=va_arg(args,jlong);
    CHECK(va_arg(args,jobjectArray)==reinterpret_cast<jobjectArray>(&namesArray));
    CHECK(va_arg(args,jfloatArray)==reinterpret_cast<jfloatArray>(&valuesArray));
    controlResult.names=namesArray;controlResult.values=valuesArray;
    if(closeOnControl)Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(env,nullptr,handle);
    if(failControl){pending=true;return nullptr;}
    ++locals;return reinterpret_cast<jobject>(&controlResult);
}
int main() {
    globals=0;locals=0;
    JNINativeInterface table{};
    table.NewGlobalRef=global;table.GetObjectClass=objectClass;table.GetMethodID=controlMethod;
    table.DeleteLocalRef=deleteLocal;table.DeleteGlobalRef=deleteGlobal;
    table.FindClass=controlClass;table.GetArrayLength=arrayLength;table.GetByteArrayRegion=byteRegion;
    table.NewString=utf16;table.NewObjectV=constructControl;table.ThrowNew=throwJava;table.ExceptionCheck=noException;
    table.NewObjectArray=newNames;table.SetObjectArrayElement=setName;table.NewFloatArray=newValues;table.SetFloatArrayRegion=setValues;
    JNIEnv env{&table};
    handle=Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_alloc(&env,nullptr,reinterpret_cast<jobject>(1));CHECK(handle>0);
    auto load=[&](const std::string& source) {
        HostArray bytes{const_cast<char*>(source.data()),static_cast<jsize>(source.size())};
        auto object=Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_prepareLiveprogCandidate(&env,nullptr,handle,reinterpret_cast<jbyteArray>(&bytes));
        CHECK(object && prepared.runtimeCode==1);env.DeleteLocalRef(object);
        CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(&env,nullptr,handle,prepared.candidate,true)==1);
    };
    auto call=[&](int operation,const std::string& name,float value) {
        HostArray bytes{const_cast<char*>(name.data()),static_cast<jsize>(name.size())};
        auto object=Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_liveprogControl(&env,nullptr,handle,operation,reinterpret_cast<jbyteArray>(&bytes),value);
        CHECK(object && !pending);auto snapshot=controlResult;env.DeleteLocalRef(object);CHECK(locals==0);return snapshot;
    };
    load("@init\ngain=.5;\n@slider\nderived=gain*2;\n@sample\nspl0*=gain;spl1*=gain;");
    auto before=call(4,"",0);CHECK(before.code==1 && !before.names.empty());
    auto gain=[&](const ControlSnapshot& snapshot) {for(size_t i=0;i<snapshot.names.size();++i)if(snapshot.names[i]==u"gain")return snapshot.values[i];CHECK(false);return 0.f;};
    CHECK(gain(before)==.5f);
    auto applied=call(3,"gain",.25f);CHECK(applied.code==1 && applied.parameter==1 && applied.generation>before.generation);
    CHECK(gain(before)==.5f && gain(call(4,"",0))==.25f);
    CHECK(call(3,"missing",.5f).code==-4);
    CHECK(call(3,"gain",NAN).code==-4);
    CHECK(call(3,std::string("gain\0bad",8),.5f).code==-4);
    CHECK(call(2,"",1).code==1);CHECK(call(1,"",0).code==1);CHECK(call(2,"",0).code==1);
    {auto current=wrapperRegistry.acquire(handle,false);CHECK(current->session->withControl([](dspsys*,LiveProgRuntime* runtime){LiveProgSlotInfo info{};CHECK(LiveProgRuntimeGetSlotInfo(runtime,0,&info)==1 && !info.enabled);}));}
    load("@init\ngain=.5;\n@sample\nspl0*=gain;spl1*=gain;");
    auto reload=call(3,"gain",.25f);CHECK(reload.code==1 && reload.parameter==2);
    CHECK(gain(call(4,"",0))==.5f);
    {auto current=wrapperRegistry.acquire(handle,false);CHECK(current->session->withControl([](dspsys* dsp,LiveProgRuntime*){originalProcess=dsp->processFloatMultiplexd;dsp->processFloatMultiplexd=holdProcess;}));}
    float in[128]{},out[128]{};
    auto audio=std::async(std::launch::async,[&]{auto current=wrapperRegistry.acquire(handle,false);CHECK(current->session->tryProcess(PcmFormat::F32,in,out,64));});
    while(!processHeld.load())std::this_thread::yield();
    auto busy=std::async(std::launch::async,[&]{return call(1,"",0);});
    CHECK(busy.wait_for(std::chrono::seconds(1))==std::future_status::ready && busy.get().code==0);
    releaseProcess=true;audio.get();
    failControl=true;
    CHECK(!Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_liveprogControl(&env,nullptr,handle,1,nullptr,0));
    CHECK(pending && locals==0);pending=false;failControl=false;
    closeOnControl=true;auto closing=call(4,"",0);CHECK(closing.code==1 && globals==0 && locals==0);
    CHECK(call(4,"",0).code==-1);
    std::puts("JNI queued controls preserve parameter outcomes, owned snapshots, freeze/enable, BUSY and close safety PASS");
}
