#include "AndroidDspSession.h"
#include "DspGlobalMemory.h"
#include "LiveprogCandidates.h"
#include <cmath>
#include <climits>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <new>
#include <utility>
extern "C" {
#include "jdsp_header.h"
#include "Effects/liveprogEngineBridge.h"
}
namespace {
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
    retainDspGlobalMemory(); session->globalMemory_=true;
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
    session->candidates_.reset(new(std::nothrow) LiveprogCandidates(session->runtime_));
    if(!session->candidates_)return nullptr;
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
AndroidDspSession::ControlAccess::ControlAccess(AndroidDspSession& session,bool nonblocking):lock_(session.control_,std::defer_lock) {
    if(nonblocking) {
        if(!lock_.try_lock())return;
        if(!session.admission_.tryEnter()){lock_.unlock();return;}
    } else {
        lock_.lock();
        while(!session.admission_.tryEnter()) {
            if(session.admission_.isClosed()){lock_.unlock();return;}
            std::this_thread::yield();
        }
    }
    if(LiveProgEngineControlEnter(session.dsp_)!=LIVEPROG_RUNTIME_OK) {
        session.admission_.leave();lock_.unlock();return;
    }
    owner_=&session;
}
AndroidDspSession::ControlAccess::ControlAccess(ControlAccess&& other) noexcept:
    owner_(std::exchange(other.owner_,nullptr)),lock_(std::move(other.lock_)){}
AndroidDspSession::ControlAccess::~ControlAccess(){reset();}
dspsys* AndroidDspSession::ControlAccess::dsp() const noexcept{return owner_?owner_->dsp_:nullptr;}
LiveProgRuntime* AndroidDspSession::ControlAccess::runtime() const noexcept{return owner_?owner_->runtime_:nullptr;}
LiveprogCandidates* AndroidDspSession::ControlAccess::candidates() const noexcept{return owner_?owner_->candidates_.get():nullptr;}
void AndroidDspSession::ControlAccess::reset() noexcept {
    if(!owner_)return;
    LiveProgEngineControlLeave(owner_->dsp_);
    owner_->admission_.leave();owner_=nullptr;lock_.unlock();
}
AndroidDspSession::ControlAccess AndroidDspSession::control(){return ControlAccess(*this);}
AndroidDspSession::ControlAccess AndroidDspSession::tryControl(){return ControlAccess(*this,true);}
AndroidDspSession::PreparationAccess::PreparationAccess(AndroidDspSession& session):lock_(session.control_) {
    if(session.admission_.isClosed()){lock_.unlock();return;}
    owner_=&session;
}
AndroidDspSession::PreparationAccess::PreparationAccess(PreparationAccess&& other) noexcept:
    owner_(std::exchange(other.owner_,nullptr)),lock_(std::move(other.lock_)){}
AndroidDspSession::PreparationAccess::~PreparationAccess(){reset();}
LiveProgRuntime* AndroidDspSession::PreparationAccess::runtime() const noexcept{return owner_?owner_->runtime_:nullptr;}
LiveprogCandidates* AndroidDspSession::PreparationAccess::candidates() const noexcept{return owner_?owner_->candidates_.get():nullptr;}
void AndroidDspSession::PreparationAccess::reset() noexcept {
    if(!owner_)return;
    owner_=nullptr;lock_.unlock();
}
AndroidDspSession::PreparationAccess AndroidDspSession::preparation(){return PreparationAccess(*this);}
bool AndroidDspSession::withControl(const std::function<void(dspsys*,LiveProgRuntime*)>& operation) {
    auto access=control();
    if(!access)return false;
    operation(access.dsp(),access.runtime());return true;
}
void AndroidDspSession::beginClose() { admission_.beginClose(); }
void AndroidDspSession::finishClose() {
    beginClose();
    std::lock_guard<std::mutex> lock(control_);
    admission_.finishClose();
    candidates_.reset(); // Discard all unpublished candidates while runtime/globals still live.
    if(dsp_) {
        JamesDSPFree(dsp_);
        std::free(dsp_); dsp_=nullptr;
    }
    if(runtime_) {
        LiveProgRuntimeBeginClose(runtime_);
        LiveProgRuntimeReclaim(runtime_,nullptr);
        LiveProgRuntimeDestroy(&runtime_);
    }
    if(globalMemory_ && !runtime_) {releaseDspGlobalMemory();globalMemory_=false;}
}
