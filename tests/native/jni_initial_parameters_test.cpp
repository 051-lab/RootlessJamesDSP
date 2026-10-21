#define JDSP_CANDIDATE_FIXTURE_NO_MAIN
#include "jni_candidate_test.cpp"
static bool failValues=false,failElement=false;
static jobject element(JNIEnv*,jobjectArray input,jsize index) {
    auto* array=reinterpret_cast<HostArray*>(input);CHECK(index>=0&&index<array->length);
    auto object=static_cast<jobject*>(array->data)[index];if(object)++locals;if(failElement)pending=true;return object;
}
static void floatRegion(JNIEnv*,jfloatArray input,jsize offset,jsize count,jfloat* output) {
    auto* array=reinterpret_cast<HostArray*>(input);CHECK(offset==0&&count==array->length);
    if(failValues){pending=true;return;}
    std::memcpy(output,array->data,static_cast<size_t>(count)*sizeof(float));
}
int main() {
    globals=0;locals=0;
    JNINativeInterface table{};
    table.NewGlobalRef=global;table.GetObjectClass=objectClass;table.GetMethodID=candidateMethod;
    table.NewLocalRef=local;table.DeleteLocalRef=deleteLocal;table.DeleteGlobalRef=deleteGlobal;
    table.FindClass=findClass;table.GetArrayLength=arrayLength;table.GetByteArrayRegion=byteRegion;
    table.GetObjectArrayElement=element;table.GetFloatArrayRegion=floatRegion;
    table.NewString=utf16;table.NewObjectV=constructPrepared;table.ThrowNew=throwJava;table.ExceptionCheck=noException;
    JNIEnv env{&table};handle=Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_alloc(&env,nullptr,reinterpret_cast<jobject>(1));
    std::string source="gain:.5<0,1>Gain\r\n@init\r\nderived=gain*2;\r\n@sample\r\nspl0*=derived; spl1*=derived;";
    std::string name="gain";float value=.5f;
    HostArray input{source.data(),static_cast<jsize>(source.size())},key{name.data(),static_cast<jsize>(name.size())};
    jobject entries[]={reinterpret_cast<jobject>(&key)};HostArray names{entries,1},values{&value,1};
    auto rawPrepare=[&]() {
        return Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_prepareLiveprogCandidateWithParameters(&env,nullptr,handle,
            reinterpret_cast<jbyteArray>(&input),reinterpret_cast<jobjectArray>(&names),reinterpret_cast<jfloatArray>(&values));
    };
    auto prepare=[&]() {
        auto object=rawPrepare();
        CHECK(object&&!pending);auto result=prepared;env.DeleteLocalRef(object);CHECK(locals==0);return result;
    };
    auto first=prepare();CHECK(first.runtimeCode==1&&first.candidate>0);
    name[0]='x';value=.9f; // Prepared values/names must already be owned.
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(&env,nullptr,handle,first.candidate,true)==1);
    auto observe=[&](const char* variable) {
        float result=-1;auto current=wrapperRegistry.acquire(handle,false);
        CHECK(current->session->withControl([&](dspsys*,LiveProgRuntime*r){CHECK(LiveProgRuntimeGetVariable(r,0,variable,&result)==1);}));return result;
    };
    CHECK(observe("gain")==.5f&&observe("derived")==1.f);
    name[0]='g';value=.5f;
    // Init-derived edits require a saved-source reload; rejected live mutation must not apply.
    const std::string original=source;
    auto enabledState=[&](bool expected) {
        auto current=wrapperRegistry.acquire(handle,false);
        CHECK(current->session->withControl([&](dspsys*,LiveProgRuntime* runtime){
            LiveProgSlotInfo info{};CHECK(LiveProgRuntimeGetSlotInfo(runtime,0,&info)==LIVEPROG_RUNTIME_OK);
            CHECK(bool(info.enabled)==expected);
        }));
    };
    for(bool intendedEnabled : {false,true}) {
        source=original;input.data=source.data();input.length=static_cast<jsize>(source.size());
        names.length=values.length=1;
        auto baseline=prepare();CHECK(baseline.candidate>0);
        CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(
            &env,nullptr,handle,baseline.candidate,intendedEnabled)==LIVEPROG_RUNTIME_OK);
        CHECK(executeLiveprogControl(handle,2,"",1.f).code==LIVEPROG_RUNTIME_OK);
        auto update=executeLiveprogControl(handle,3,"gain",.75f);
        CHECK(update.code==LIVEPROG_RUNTIME_OK&&update.parameter==LIVEPROG_PARAMETER_RELOAD_REQUIRED);
        CHECK(observe("gain")==.5f&&observe("derived")==1.f);
        source="gain:.5<0,1>Gain\r\n@init\r\ngain=.75; derived=gain*2;\r\n@sample\r\nspl0*=derived; spl1*=derived;";
        input.data=source.data();input.length=static_cast<jsize>(source.size());
        names.length=values.length=0; // Saved initializer wins; no implicit metadata seed.
        auto replacement=prepare();CHECK(replacement.candidate>0);
        CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(
            &env,nullptr,handle,replacement.candidate,intendedEnabled)==LIVEPROG_RUNTIME_OK);
        CHECK(observe("gain")==.75f&&observe("derived")==1.5f);
        enabledState(false); // Publishing while frozen must not resume processing.
        CHECK(executeLiveprogControl(handle,2,"",0.f).code==LIVEPROG_RUNTIME_OK);
        enabledState(intendedEnabled); // Unfreeze must retain explicit enable/disable intent.
    }
    source=original;input.data=source.data();input.length=static_cast<jsize>(source.size());
    names.length=values.length=1;
    auto restored=prepare();CHECK(restored.candidate>0);
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(
        &env,nullptr,handle,restored.candidate,true)==LIVEPROG_RUNTIME_OK);
    input.length=0;auto empty=prepare();CHECK(!empty.candidate&&empty.runtimeCode<0);input.length=static_cast<jsize>(source.size());
    values.length=0;CHECK(prepare().runtimeCode==LIVEPROG_RUNTIME_REJECTED);values.length=1;
    key.length=0;CHECK(prepare().runtimeCode<0);key.length=4;
    name[0]='\0';CHECK(prepare().runtimeCode==LIVEPROG_RUNTIME_REJECTED);name[0]='g';
    value=NAN;CHECK(prepare().runtimeCode<0);value=.5f;
    names.length=129;CHECK(prepare().runtimeCode==LIVEPROG_RUNTIME_REJECTED);names.length=1;
    entries[0]=nullptr;CHECK(prepare().runtimeCode==LIVEPROG_RUNTIME_REJECTED);entries[0]=reinterpret_cast<jobject>(&key);
    std::string invalidName="\xc0\x80";key.data=invalidName.data();key.length=2;
    CHECK(prepare().runtimeCode==LIVEPROG_RUNTIME_REJECTED);key.data=name.data();key.length=4;
    failValues=true;CHECK(!rawPrepare()&&pending&&locals==0);pending=false;failValues=false;
    failElement=true;CHECK(!rawPrepare()&&pending&&locals==0);pending=false;failElement=false;
    CHECK(observe("gain")==.5f&&observe("derived")==1.f);
    failObject=true;auto failed=Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_prepareLiveprogCandidateWithParameters(&env,nullptr,handle,
        reinterpret_cast<jbyteArray>(&input),reinterpret_cast<jobjectArray>(&names),reinterpret_cast<jfloatArray>(&values));
    CHECK(!failed&&pending&&locals==0);pending=false;failObject=false;
    closeOnObject=true;auto last=prepare();CHECK(last.candidate>0&&globals==0&&locals==0);
    CHECK(Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_discardLiveprogCandidate(&env,nullptr,handle,last.candidate)==LIVEPROG_RUNTIME_INVALID);
    std::puts("JNI exact-source initial values, validation, ownership and callback close PASS");
}
