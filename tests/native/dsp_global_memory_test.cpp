#include "AndroidDspSession.h"
#include "DspGlobalMemory.h"
#include <cstdio>
#include <cstdlib>
extern "C" {
#include "jdsp_header.h"
#include "Effects/liveprogRuntime.h"
extern float* gbl_coeff[3];
}
#define CHECK(x) do{if(!(x)){std::fprintf(stderr,"FAIL %d: %s\n",__LINE__,#x);std::abort();}}while(0)
int main(){
    // Model the existing JNI wrapper and new owned session coexisting.
    retainDspGlobalMemory();
    float* coefficients[3]={gbl_coeff[0],gbl_coeff[1],gbl_coeff[2]};
    for(auto* table:coefficients)CHECK(table);
    auto* legacy=static_cast<JamesDSPLib*>(std::calloc(1,sizeof(JamesDSPLib)));
    CHECK(legacy);JamesDSPInit(legacy,64,48000);
    auto session=AndroidDspSession::create(48000,64);CHECK(session);
    for(unsigned i=0;i<3;++i)CHECK(gbl_coeff[i]==coefficients[i]);
    JamesDSPFree(legacy);std::free(legacy);releaseDspGlobalMemory();
    for(unsigned i=0;i<3;++i)CHECK(gbl_coeff[i]==coefficients[i]);
    CHECK(session->withControl([](dspsys*,LiveProgRuntime* runtime){
        LiveProgCandidate* candidate=nullptr;int code=0;char error[256];
        CHECK(LiveProgRuntimePrepare(runtime,0,"@sample\nspl0*=.5;spl1*=.5;",&candidate,&code,error,sizeof(error))==LIVEPROG_RUNTIME_OK);
        CHECK(LiveProgRuntimePublish(runtime,&candidate)==LIVEPROG_RUNTIME_OK);
    }));
    // A benchmark/control scope also participates in the same lifetime.
    {DspGlobalMemoryLease benchmark;session->finishClose();
     for(unsigned i=0;i<3;++i)CHECK(gbl_coeff[i]==coefficients[i]);}
    for(auto* table:gbl_coeff)CHECK(!table);
    auto recreated=AndroidDspSession::create(48000,64);CHECK(recreated);
    recreated.reset();session.reset();
    for(auto* table:gbl_coeff)CHECK(!table);
    std::puts("shared JNI/session/global-memory lifetime PASS");
}
