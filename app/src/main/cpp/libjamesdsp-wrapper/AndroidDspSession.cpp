#include "AndroidDspSession.h"
#include <cmath>
#include <climits>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <new>
extern "C" {
#include "jdsp_header.h"
#include "Effects/liveprogEngineBridge.h"
}
namespace {
std::mutex globalMutex;
size_t globalUsers = 0;
void retainGlobals() {
    std::lock_guard<std::mutex> lock(globalMutex);
    if(globalUsers++ == 0) JamesDSPGlobalMemoryAllocation();
}
void releaseGlobals() {
    std::lock_guard<std::mutex> lock(globalMutex);
    if(--globalUsers == 0) JamesDSPGlobalMemoryDeallocation();
}
size_t frameBytes(PcmFormat format) {
    switch(format) {
    case PcmFormat::S16: return 4;
    case PcmFormat::S32: case PcmFormat::F32: case PcmFormat::S24InS32: return 8;
    case PcmFormat::PackedS24: return 6;
    }
    return 0;
}
struct LeaveAdmission {
    SessionAdmission& admission;
    ~LeaveAdmission() { admission.leave(); }
};
}
std::unique_ptr<AndroidDspSession> AndroidDspSession::create(float rate, size_t capacity) {
    if(!std::isfinite(rate) || rate < 1 || static_cast<double>(rate)>INT_MAX ||
       capacity == 0 || capacity > INT_MAX) return nullptr;
    std::unique_ptr<AndroidDspSession> session(new(std::nothrow) AndroidDspSession);
    if(!session) return nullptr;
    retainGlobals(); session->globalMemory_=true;
    session->dsp_=static_cast<JamesDSPLib*>(std::calloc(1,sizeof(JamesDSPLib)));
    if(!session->dsp_) return nullptr;
    JamesDSPInit(session->dsp_,static_cast<int>(capacity),rate);
    auto* dsp=session->dsp_;
    if(!JamesDSPGetMutexStatus(dsp) || !dsp->tmpBuffer[0] || !dsp->tmpBuffer[1] ||
       !dsp->liveprogBank) return nullptr;
    LiveProgRuntimeFormat format={dsp->fs,dsp->workChannelCapacity,2};
    session->runtime_=LiveProgRuntimeCreate(1,&format);
    if(!session->runtime_ || JamesDSPAttachLiveprogRuntime(dsp,session->runtime_)!=LIVEPROG_RUNTIME_OK)
        return nullptr;
    return session;
}
AndroidDspSession::~AndroidDspSession() { finishClose(); }
bool AndroidDspSession::tryProcess(PcmFormat format,const void* input,void* output,size_t frames) {
    const size_t width=frameBytes(format);
    if(!input || !output || !width || !frames || frames>SIZE_MAX/width) return false;
    if(!admission_.tryEnter()) {
        std::memmove(output,input,frames*width);
        return false;
    }
    LeaveAdmission leave{admission_};
    auto* dsp=dsp_;
    switch(format) {
    case PcmFormat::S16: dsp->processInt16Multiplexd(dsp,(int16_t*)input,(int16_t*)output,frames);break;
    case PcmFormat::S32: dsp->processInt32Multiplexd(dsp,(int32_t*)input,(int32_t*)output,frames);break;
    case PcmFormat::F32: dsp->processFloatMultiplexd(dsp,(float*)input,(float*)output,frames);break;
    case PcmFormat::S24InS32: dsp->processInt8_24Multiplexd(dsp,(int32_t*)input,(int32_t*)output,frames);break;
    case PcmFormat::PackedS24: dsp->processInt24PackedMultiplexd(dsp,(uint8_t*)input,(uint8_t*)output,frames);break;
    }
    return true;
}
bool AndroidDspSession::withControl(const std::function<void(dspsys*,LiveProgRuntime*)>& operation) {
    std::lock_guard<std::mutex> lock(control_);
    while(!admission_.tryEnter()) {
        if(admission_.isClosed()) return false;
        std::this_thread::yield();
    }
    LeaveAdmission leave{admission_};
    // No processing can overlap this scope. Runtime candidates must be consumed
    // or discarded before final close, and no native pointers may escape it.
    if(LiveProgEngineControlEnter(dsp_)!=LIVEPROG_RUNTIME_OK) return false;
    struct LeaveCore { dspsys* dsp; ~LeaveCore(){LiveProgEngineControlLeave(dsp);} } core{dsp_};
    operation(dsp_,runtime_);
    return true;
}
void AndroidDspSession::beginClose() { admission_.beginClose(); }
void AndroidDspSession::finishClose() {
    beginClose();
    std::lock_guard<std::mutex> lock(control_);
    admission_.finishClose();
    if(dsp_) {
        JamesDSPFree(dsp_);
        std::free(dsp_); dsp_=nullptr;
    }
    if(runtime_) {
        LiveProgRuntimeBeginClose(runtime_);
        LiveProgRuntimeReclaim(runtime_,nullptr);
        LiveProgRuntimeDestroy(&runtime_);
    }
    if(globalMemory_ && !runtime_) {releaseGlobals();globalMemory_=false;}
}
