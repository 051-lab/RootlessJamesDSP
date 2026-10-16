#ifndef JDSP_ANDROID_DSP_SESSION_H
#define JDSP_ANDROID_DSP_SESSION_H
#include "SessionAdmission.h"
#include <cstddef>
#include <functional>
#include <memory>
#include <mutex>
struct dspsys;
struct LiveProgRuntime;
enum class PcmFormat { S16, S32, F32, S24InS32, PackedS24 };

// External handle ownership must stop future callers before destruction.
// All native DSP/runtime access is scoped to processing or serialized control.
class AndroidDspSession {
public:
    // Thread-affine control scope. Release before any Java listener upcall.
    class ControlAccess {
        friend class AndroidDspSession;
        explicit ControlAccess(AndroidDspSession&);
        AndroidDspSession* owner_=nullptr;
        std::unique_lock<std::mutex> lock_;
    public:
        ControlAccess(const ControlAccess&)=delete;
        ControlAccess& operator=(const ControlAccess&)=delete;
        ControlAccess(ControlAccess&&) noexcept;
        ~ControlAccess();
        explicit operator bool() const noexcept{return owner_!=nullptr;}
        dspsys* dsp() const noexcept;
        LiveProgRuntime* runtime() const noexcept;
        void reset() noexcept;
    };
    ControlAccess control();
    static std::unique_ptr<AndroidDspSession> create(float rate, size_t capacity);
    ~AndroidDspSession();
    bool tryProcess(PcmFormat, const void* input, void* output, size_t frames);
    bool withControl(const std::function<void(dspsys*, LiveProgRuntime*)>& operation);
    void beginClose();
    void finishClose();
private:
    AndroidDspSession() = default;
    SessionAdmission admission_;
    std::mutex control_;
    dspsys* dsp_ = nullptr;
    LiveProgRuntime* runtime_ = nullptr;
    bool globalMemory_ = false;
};
#endif
