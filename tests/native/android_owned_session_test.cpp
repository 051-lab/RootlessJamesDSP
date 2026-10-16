#include "AndroidDspSession.h"
#include "SessionHandles.h"

#include <atomic>
#include <cmath>
#include <cstring>
#include <cstdio>
#include <cstdlib>
#include <thread>
#include <future>
#include <chrono>
#include <vector>
extern "C" {
#include "jdsp_header.h"
#include "Effects/liveprogRuntime.h"
}
#define CHECK(x) do { if (!(x)) { std::fprintf(stderr,"FAIL line %d: %s\n",__LINE__,#x); std::abort(); } } while(0)
static std::atomic<bool> callbackHeld{false}, callbackRelease{false};
static void (*realFloatProcess)(dspsys*,float*,float*,size_t)=nullptr;
static void heldFloatProcess(dspsys* dsp,float* input,float* output,size_t frames) {
    callbackHeld.store(true,std::memory_order_release);
    while(!callbackRelease.load(std::memory_order_acquire))std::this_thread::yield();
    realFloatProcess(dsp,input,output,frames);
}
int main() {
    CHECK(!AndroidDspSession::create(NAN,64));
    CHECK(!AndroidDspSession::create(48000,0));
    auto first=AndroidDspSession::create(48000,64);
    auto second=AndroidDspSession::create(48000,64);
    CHECK(first && second);
    CHECK(first->withControl([](dspsys* dsp, LiveProgRuntime* runtime) {
        JLimiterSetEnabled(dsp,0);
        LiveProgCandidate* candidate=nullptr;
        char error[256]; int load=0;
        CHECK(LiveProgRuntimePrepare(runtime,0,"@init\ngain=.5;\n@slider\ncoefficient=gain;\n@block\nactive_gain=coefficient;\n@sample\nspl0*=active_gain;spl1*=active_gain;",&candidate,&load,error,sizeof(error))==LIVEPROG_RUNTIME_OK);
        CHECK(LiveProgRuntimePublish(runtime,&candidate)==LIVEPROG_RUNTIME_OK);
        CHECK(LiveProgRuntimeSetEnabled(runtime,0,1)==LIVEPROG_RUNTIME_OK);
    }));
    float input[128], output[130];
    for(float& x:input)x=0.5f;
    output[128]=123; output[129]=456;
    CHECK(first->tryProcess(PcmFormat::F32,input,output,64));
    for(size_t i=0;i<128;++i)CHECK(std::fabs(output[i]-0.25f)<0.00001f);
    CHECK(output[128]==123 && output[129]==456);
    // Actual processing exercises every PCM conversion, exact aliasing,
    // submitted subranges and output canaries. Disable limiter startup latency
    // to isolate conversion and the shared runtime.
    CHECK(second->withControl([](dspsys* dsp,LiveProgRuntime*) {JLimiterSetEnabled(dsp,0);}));
    for(auto format:{PcmFormat::S16,PcmFormat::S32,PcmFormat::F32,PcmFormat::S24InS32,PcmFormat::PackedS24}) {
        const size_t width=format==PcmFormat::S16?4:format==PcmFormat::PackedS24?6:8;
        // uint64 storage guarantees scalar alignment for non-packed formats.
        std::vector<uint64_t> storage(68,0), destination(68,0);
        auto* bytes=reinterpret_cast<unsigned char*>(storage.data());
        auto* out=reinterpret_cast<unsigned char*>(destination.data());
        std::memset(out,0x5a,destination.size()*sizeof(uint64_t));
        for(size_t sample=0;sample<12;++sample) {
            if(format==PcmFormat::S16) {int16_t value=8192;std::memcpy(bytes+sample*2,&value,2);}
            else if(format==PcmFormat::F32) {float value=0.25f;std::memcpy(bytes+sample*4,&value,4);}
            else if(format==PcmFormat::PackedS24) {bytes[sample*3]=0;bytes[sample*3+1]=0;bytes[sample*3+2]=0x20;}
            else {int32_t value=format==PcmFormat::S32?536870912:2097152;std::memcpy(bytes+sample*4,&value,4);}
        }
        CHECK(second->tryProcess(format,bytes+width*2,out,4));
        CHECK(std::memcmp(out,bytes+width*2,width*4)==0);
        for(size_t i=width*4;i<destination.size()*sizeof(uint64_t);++i)CHECK(out[i]==0x5a);
        CHECK(second->tryProcess(format,bytes,bytes,4));
        CHECK(!second->tryProcess(format,bytes,out,SIZE_MAX));
        std::memset(out,0x5a,destination.size()*sizeof(uint64_t));
        CHECK(second->tryProcess(format,bytes,out,65));
        for(size_t i=0;i<width*65;++i)CHECK(out[i]==0);
        for(size_t i=width*65;i<destination.size()*sizeof(uint64_t);++i)CHECK(out[i]==0x5a);
    }
    std::atomic<bool> holding{false}, release{false}, closed{false};
    std::thread control([&] { CHECK(first->withControl([&](dspsys*,LiveProgRuntime*) {
        holding.store(true,std::memory_order_release);
        while(!release.load(std::memory_order_acquire))std::this_thread::yield();
    })); });
    while(!holding.load(std::memory_order_acquire))std::this_thread::yield();
    CHECK(!first->tryProcess(PcmFormat::F32,input,output,64));
    CHECK(std::memcmp(input,output,sizeof(input))==0);
    first->beginClose();
    std::thread closer([&] {first->finishClose();closed.store(true,std::memory_order_release);});
    CHECK(!closed.load(std::memory_order_acquire));
    CHECK(second->tryProcess(PcmFormat::F32,input,output,64));
    release.store(true,std::memory_order_release);control.join();closer.join();
    CHECK(!first->withControl([](dspsys*,LiveProgRuntime*) {CHECK(false);}));
    for(auto format:{PcmFormat::S16,PcmFormat::S32,PcmFormat::F32,PcmFormat::S24InS32,PcmFormat::PackedS24}) {
        size_t bytes=format==PcmFormat::S16?4:format==PcmFormat::PackedS24?6:8;
        std::vector<unsigned char> data(bytes*4+2);
        for(size_t i=0;i<data.size();++i)data[i]=static_cast<unsigned char>(i);
        auto expected=data;
        std::memmove(expected.data()+1,expected.data(),bytes*4);
        CHECK(!first->tryProcess(format,data.data(),data.data()+1,4));
        CHECK(data==expected);
    }
    auto held=AndroidDspSession::create(48000,64);CHECK(held);
    CHECK(held->withControl([](dspsys* dsp,LiveProgRuntime*) {
        realFloatProcess=dsp->processFloatMultiplexd;
        dsp->processFloatMultiplexd=heldFloatProcess;
    }));
    std::thread callback([&] {CHECK(held->tryProcess(PcmFormat::F32,input,output,64));});
    while(!callbackHeld.load(std::memory_order_acquire))std::this_thread::yield();
    held->beginClose();
    float bypass[128];
    CHECK(!held->tryProcess(PcmFormat::F32,input,bypass,64));
    CHECK(std::memcmp(input,bypass,sizeof(input))==0);
    std::promise<void> closeStarted;
    auto started=closeStarted.get_future();
    auto closing=std::async(std::launch::async,[&] {closeStarted.set_value();held->finishClose();});
    started.wait();
    CHECK(closing.wait_for(std::chrono::milliseconds(25))==std::future_status::timeout);
    callbackRelease.store(true,std::memory_order_release);
    callback.join();closing.get();held.reset();
    first->finishClose(); first.reset(); second.reset();
    auto recreated=AndroidDspSession::create(22050,64);CHECK(recreated);
    recreated->beginClose();recreated->finishClose();
    SessionHandles<AndroidDspSession> handles;
    auto identity=handles.insert(AndroidDspSession::create(48000,64));CHECK(identity);
    auto caller=handles.acquire(identity,true);CHECK(caller);
    auto retired=handles.remove(identity);CHECK(retired);
    CHECK(!handles.acquire(identity,true));
    retired.get()->beginClose();
    CHECK(!caller->tryProcess(PcmFormat::F32,input,bypass,64));
    CHECK(std::memcmp(input,bypass,sizeof(input))==0);
    caller.reset();retired.drain();retired.get()->finishClose();retired.reset();
    auto newIdentity=handles.insert(AndroidDspSession::create(48000,64));
    CHECK(newIdentity && newIdentity!=identity);
    CHECK(!handles.acquire(identity,false));
    auto finalSession=handles.remove(newIdentity);finalSession.drain();finalSession.reset();
    std::puts("owned session real-core gain, close, bypass, recreation PASS");
}
