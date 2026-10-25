#define main legacyFixtureMain
#include "jni_callback_lifetime_test.cpp"
#undef main
int main() {
    globals=0;locals=0;
    JNINativeInterface table{};
    table.NewGlobalRef=global;table.GetObjectClass=objectClass;table.GetMethodID=methodId;
    table.DeleteLocalRef=deleteLocal;table.DeleteGlobalRef=deleteGlobal;
    JNIEnv env{&table};
    handle=Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_alloc(&env,nullptr,reinterpret_cast<jobject>(1));
    CHECK(handle>0);
    auto handoff=[&](bool external,bool harmonics,float threshold,float release,float gain) {
        return Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_tryDarwinHandoff(
            &env,nullptr,handle,external,harmonics,threshold,release,gain);
    };
    auto owner=wrapperRegistry.acquire(handle,false);CHECK(owner);
    CHECK(owner->session->withControl([](dspsys* dsp,LiveProgRuntime*) {
        dsp->convolverEnabled=1;dsp->tubeEnabled=1;JamesDSPSetPostGain(dsp,-6.0206f);JLimiterSetEnabled(dsp,1);
    }));
    {
        auto preparation=owner->session->preparation();CHECK(preparation);
        auto attempt=std::async(std::launch::async,[&]{return handoff(true,true,-1.f,50.f,0.f);});
        CHECK(attempt.wait_for(std::chrono::seconds(1))==std::future_status::ready);
        CHECK(attempt.get()==0);
    }
    auto initialUnchanged=[&] {
        CHECK(owner->session->withControl([](dspsys* dsp,LiveProgRuntime*) {
            CHECK(dsp->convolverEnabled&&dsp->tubeEnabled&&dsp->limiter.enabled);
            CHECK(std::fabs(dsp->postGain-.5f)<.00001f);
        }));
    };
    initialUnchanged();
    CHECK(handoff(true,true,NAN,50.f,0.f)==-4);initialUnchanged();
    CHECK(handoff(true,true,-1.f,50.f,0.f)==1);
    CHECK(owner->session->withControl([](dspsys* dsp,LiveProgRuntime*) {
        CHECK(!dsp->convolverEnabled&&!dsp->tubeEnabled&&!dsp->limiter.enabled);
        CHECK(dsp->postGain==1.f);
        originalProcess=dsp->processFloatMultiplexd;dsp->processFloatMultiplexd=holdProcess;
    }));
    float input[128],output[130];for(float& sample:input)sample=.5f;output[128]=123;output[129]=456;
    auto processing=std::async(std::launch::async,[&]{CHECK(owner->session->tryProcess(PcmFormat::F32,input,output,64));});
    const auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(5);
    while(!processHeld.load()){CHECK(std::chrono::steady_clock::now()<deadline);std::this_thread::yield();}
    auto heldAttempt=std::async(std::launch::async,[&]{return handoff(false,false,-1.f,50.f,-6.0206f);});
    CHECK(heldAttempt.wait_for(std::chrono::seconds(1))==std::future_status::ready);
    CHECK(heldAttempt.get()==0);
    releaseProcess=true;processing.get();
    for(size_t i=0;i<128;++i)CHECK(std::fabs(output[i]-.5f)<.00001f);
    CHECK(output[128]==123&&output[129]==456);
    CHECK(handoff(false,false,-1.f,50.f,-6.0206f)==1);
    CHECK(owner->session->withControl([](dspsys* dsp,LiveProgRuntime*) {
        CHECK(dsp->limiter.enabled&&std::fabs(dsp->postGain-.5f)<.00001f);
    }));
    owner.reset();Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(&env,nullptr,handle);
    CHECK(globals==0&&locals==0);
    std::puts("Darwin handoff: BUSY without mutation, validated bundled controls, held PCM, gain and canaries PASS");
}
