#include "AndroidDspSession.h"
#include "DspGlobalMemory.h"
#include <cstdio>
#include <cstdlib>
extern "C" {
#include "jdsp_header.h"
#include "Effects/liveprogRuntime.h"
}
#define CHECK(x) do{if(!(x)){std::fprintf(stderr,"FAIL %d: %s\n",__LINE__,#x);std::abort();}}while(0)
int main(){
    // Model the existing JNI wrapper and new owned session coexisting.
    retainDspGlobalMemory();
    auto* legacy=static_cast<JamesDSPLib*>(std::calloc(1,sizeof(JamesDSPLib)));
    CHECK(legacy);JamesDSPInit(legacy,64,48000);
    auto session=AndroidDspSession::create(48000,64);CHECK(session);
    JamesDSPFree(legacy);std::free(legacy);releaseDspGlobalMemory();
    CHECK(session->withControl([](dspsys*,LiveProgRuntime* runtime){
        LiveProgCandidate* candidate=nullptr;int code=0;char error[256];
        CHECK(LiveProgRuntimePrepare(runtime,0,"@sample\nspl0*=.5;spl1*=.5;",&candidate,&code,error,sizeof(error))==LIVEPROG_RUNTIME_OK);
        CHECK(LiveProgRuntimePublish(runtime,&candidate)==LIVEPROG_RUNTIME_OK);
    }));
    // A benchmark/control scope also participates in the same lifetime.
    {DspGlobalMemoryLease benchmark;session->finishClose();}
    auto recreated=AndroidDspSession::create(48000,64);CHECK(recreated);
    recreated.reset();session.reset();
    std::puts("shared JNI/session/global-memory lifetime PASS");
}
