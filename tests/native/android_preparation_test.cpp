#include "AndroidDspSession.h"
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <future>
extern "C" {
#include "jdsp_header.h"
#include "Effects/liveprogRuntime.h"
}
#define CHECK(x) do { if(!(x)) {std::fprintf(stderr,"FAIL %d: %s\n",__LINE__,#x);std::abort();} } while(0)
using namespace std::chrono_literals;
int main() {
    auto session=AndroidDspSession::create(48000,64);CHECK(session);
    CHECK(session->withControl([](dspsys* dsp,LiveProgRuntime* runtime) {
        JLimiterSetEnabled(dsp,0);
        LiveProgCandidate* candidate=nullptr;int code=0;char error[256];
        CHECK(LiveProgRuntimePrepare(runtime,0,"@sample\nspl0*=.5;spl1*=.5;",&candidate,&code,error,sizeof(error))==LIVEPROG_RUNTIME_OK);
        CHECK(LiveProgRuntimePublish(runtime,&candidate)==LIVEPROG_RUNTIME_OK);
        CHECK(LiveProgRuntimeSetEnabled(runtime,0,1)==LIVEPROG_RUNTIME_OK);
    }));
    auto preparation=session->preparation();CHECK(preparation);
    CHECK(preparation.runtime());
    LiveProgCandidate* candidate=nullptr;int code=0;char error[256];
    CHECK(LiveProgRuntimePrepare(preparation.runtime(),0,"@sample\nspl0*=.25;spl1*=.25;",&candidate,&code,error,sizeof(error))==LIVEPROG_RUNTIME_OK);
    CHECK(candidate);
    // Preparing must neither exclude processing nor publish the new program.
    auto audio=std::async(std::launch::async,[&] {
        float input[128],output[128];for(auto& x:input)x=.5f;
        CHECK(session->tryProcess(PcmFormat::F32,input,output,64));
        for(auto x:output)CHECK(std::fabs(x-.25f)<.00001f);
    });
    CHECK(audio.wait_for(1s)==std::future_status::ready);audio.get();
    std::promise<void> controlStarted;
    auto control=std::async(std::launch::async,[&] {
        controlStarted.set_value();
        CHECK(session->withControl([](dspsys*,LiveProgRuntime*) {}));
    });
    controlStarted.get_future().wait();
    CHECK(control.wait_for(25ms)==std::future_status::timeout);
    CHECK(LiveProgCandidateDiscard(&candidate)==LIVEPROG_RUNTIME_OK);
    preparation.reset();control.get();
    // A close cannot destroy the runtime under an outstanding preparation scope.
    auto closingPreparation=session->preparation();CHECK(closingPreparation);
    session->beginClose();
    std::promise<void> closeStarted;
    auto closing=std::async(std::launch::async,[&] {closeStarted.set_value();session->finishClose();});
    closeStarted.get_future().wait();
    CHECK(closing.wait_for(25ms)==std::future_status::timeout);
    closingPreparation.reset();closing.get();
    CHECK(!session->preparation());
    CHECK(!session->control());
    std::puts("preparation preserves audio, serializes control and drains before close PASS");
}
