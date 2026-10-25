#include "AndroidDspSession.h"
#include "SessionHandles.h"
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <future>
#include <cstring>
#include <vector>
extern "C" {
#include "jdsp_header.h"
#include "Effects/liveprogRuntime.h"
}
#define CHECK(x) do {if(!(x)){std::fprintf(stderr,"FAIL %d: %s\n",__LINE__,#x);std::abort();}} while(0)
using namespace std::chrono_literals;
int main(int argc,char** argv) {
    const bool wrongGain=argc==2&&!std::strcmp(argv[1],"--wrong-gain");
    SessionHandles<AndroidDspSession> handles;
    auto identity=handles.insert(AndroidDspSession::create(48000,64));CHECK(identity);
    auto caller=handles.acquire(identity,false);CHECK(caller);
    CHECK(caller->withControl([](dspsys* dsp,LiveProgRuntime* runtime) {
        JLimiterSetEnabled(dsp,0);
        LiveProgCandidate* candidate=nullptr;LiveProgDiagnostic diagnostic{};
        CHECK(LiveProgRuntimePrepareWithDiagnostic(runtime,0,
            "@init\nobserved_rate=srate;gain=.5;\n@slider\ncoefficient=gain;\n@block\nactive_gain=coefficient;\n@sample\nspl0*=active_gain;spl1*=active_gain;",
            &candidate,&diagnostic)==LIVEPROG_RUNTIME_OK);
        CHECK(LiveProgRuntimePublish(runtime,&candidate)==LIVEPROG_RUNTIME_OK);
        CHECK(LiveProgRuntimeSetEnabled(runtime,0,1)==LIVEPROG_RUNTIME_OK);
    }));
    // Exercise the production session around the same serialized core controls as JNI.
    // Revisit 96 kHz under both policies, then return to the original format.
    struct Format { float rate; int direct; size_t frames; };
    for (const auto format : {Format{96000,1,257}, Format{96000,0,31},
                              Format{22050,0,193}, Format{44100,1,17},
                              Format{48000,0,64}}) {
        CHECK(caller->withControl([&](dspsys* dsp,LiveProgRuntime*) {
            JamesDSPSetDirectSampleRate(dsp,format.direct);
            JamesDSPSetSampleRate(dsp,format.rate,1);
            JamesDSPSetBlockSize(dsp,format.frames);
            CHECK(dsp->trueSampleRate==format.rate);
            CHECK(dsp->directSampleRate==format.direct);
            CHECK(bool(dsp->enableASRC)==(!format.direct && (format.rate<44100 || format.rate>48000)));
            CHECK(dsp->blockSize==format.frames && dsp->blockSizeMax>=format.frames);
            JLimiterSetEnabled(dsp,0);
        }));
        std::vector<float> source(format.frames*2,.5f), result(format.frames*2+2,0);
        result[format.frames*2]=123;result[format.frames*2+1]=456;
        // Allow the real ASRC filter to settle before checking its DC gain.
        for (int block=0;block<64;++block)
            CHECK(caller->tryProcess(PcmFormat::F32,source.data(),result.data(),format.frames));
        for(size_t i=0;i<format.frames*2;++i)
            CHECK(std::fabs(result[i]-(wrongGain?.125f:.25f))<.001f);
        CHECK(result[format.frames*2]==123 && result[format.frames*2+1]==456);
        CHECK(caller->withControl([](dspsys* dsp,LiveProgRuntime* runtime) {
            float initializedRate=0;
            CHECK(LiveProgRuntimeGetVariable(runtime,0,"observed_rate",&initializedRate)==LIVEPROG_RUNTIME_OK);
            CHECK(initializedRate==dsp->fs);
        }));
    }
    auto preparation=caller->preparation();CHECK(preparation);
    std::promise<void> controlStarted,controlEntered,releaseControl;
    auto started=controlStarted.get_future(),entered=controlEntered.get_future();
    auto release=releaseControl.get_future().share();
    auto control=std::async(std::launch::async,[&] {
        auto lease=handles.acquire(identity,false);CHECK(lease);
        controlStarted.set_value();
        CHECK(lease->withControl([&](dspsys* dsp,LiveProgRuntime*) {
            controlEntered.set_value();release.wait();JLimiterSetEnabled(dsp,0);
        }));
    });
    CHECK(started.wait_for(5s)==std::future_status::ready);
    CHECK(entered.wait_for(25ms)==std::future_status::timeout);
    // Preparation and a waiting native control do not exclude real audio processing.
    float input[128],output[130];for(float& value:input)value=.5f;
    output[128]=123;output[129]=456;
    auto processing=std::async(std::launch::async,[&] {
        auto lease=handles.acquire(identity,true);CHECK(lease);
        CHECK(lease->tryProcess(PcmFormat::F32,input,output,64));
    });
    CHECK(processing.wait_for(1s)==std::future_status::ready);processing.get();
    const float expected=wrongGain?.125f:.25f;
    for(size_t i=0;i<128;++i)CHECK(std::fabs(output[i]-expected)<.00001f);
    CHECK(output[128]==123&&output[129]==456);
    std::promise<void> removed;auto removedFuture=removed.get_future();
    auto retirement=std::async(std::launch::async,[&] {
        auto retired=handles.remove(identity);CHECK(retired);removed.set_value();
        retired.drain();retired.get()->beginClose();retired.get()->finishClose();retired.reset();
    });
    CHECK(removedFuture.wait_for(5s)==std::future_status::ready);
    CHECK(!handles.acquire(identity,false));
    CHECK(retirement.wait_for(25ms)==std::future_status::timeout);
    preparation.reset();caller.reset();
    CHECK(entered.wait_for(5s)==std::future_status::ready);
    CHECK(retirement.wait_for(25ms)==std::future_status::timeout);
    releaseControl.set_value();control.get();retirement.get();
    auto replacement=handles.insert(AndroidDspSession::create(44100,64));CHECK(replacement&&replacement!=identity);
    CHECK(!handles.acquire(identity,false));
    auto final=handles.remove(replacement);final.drain();final.reset();
    std::puts("real runtime: four-section stereo gain during preparation/control wait, canaries, lease retirement and restart PASS");
}
