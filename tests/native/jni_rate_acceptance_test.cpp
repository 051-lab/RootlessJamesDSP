#define main legacyFixtureMain
#include "jni_callback_lifetime_test.cpp"
#undef main
extern "C" {
#include "Effects/liveprogEngineBridge.h"
}
int main() {
    globals=0;locals=0;
    JNINativeInterface table{};
    table.NewGlobalRef=global;table.GetObjectClass=objectClass;table.GetMethodID=methodId;
    table.DeleteLocalRef=deleteLocal;table.DeleteGlobalRef=deleteGlobal;
    JNIEnv env{&table};
    handle=Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_alloc(&env,nullptr,reinterpret_cast<jobject>(1));CHECK(handle>0);
    auto rate=[&](float value,bool direct) {
        return Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_configureSamplingRate(&env,nullptr,handle,value,direct);
    };
    auto state=[&](float value,bool direct) {
        auto owner=wrapperRegistry.acquire(handle,false);CHECK(owner);
        CHECK(owner->session->withControl([&](dspsys* dsp,LiveProgRuntime*) {
            CHECK(dsp->trueSampleRate==value && bool(dsp->directSampleRate)==direct);
            CHECK(bool(LiveProgEngineGetDirectPolicy(dsp))==direct);
        }));
    };
    CHECK(rate(48000,true));state(48000,true);
    for(float invalid:{NAN,INFINITY,.5f,0.f,-1.f,2147483648.f}) {CHECK(!rate(invalid,false));state(48000,true);}
    JamesDSPFailNextEngineBufferForTests();CHECK(!rate(96000,false));state(48000,true);
    CHECK(rate(96000,false));state(96000,false);
    JamesDSPFailNextEngineBufferForTests();CHECK(!rate(96000,true));state(96000,false);
    CHECK(rate(96000,true));state(96000,true);
    JamesDSPFailNextEngineBufferForTests();CHECK(!rate(44100,true));state(96000,true);
    CHECK(rate(44100,true));state(44100,true);
    Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(&env,nullptr,handle);
    CHECK(!rate(48000,true));CHECK(globals==0 && locals==0);
    std::puts("JNI rate acceptance rejects invalid/allocation failure, preserves committed format, retries and rejects retired handle PASS");
}
