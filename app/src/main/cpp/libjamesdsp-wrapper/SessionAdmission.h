#ifndef JDSP_ANDROID_SESSION_ADMISSION_H
#define JDSP_ANDROID_SESSION_ADMISSION_H
#include <atomic>
#include <thread>

// The owner keeps this gate alive until handles stop resolving and finishClose
// returns. Audio attempts admission once; only the control thread may drain.
class SessionAdmission {
public:
    SessionAdmission() = default;
    SessionAdmission(const SessionAdmission&) = delete;
    SessionAdmission& operator=(const SessionAdmission&) = delete;

    bool tryEnter() noexcept {
        unsigned expected = 0;
        return state_.compare_exchange_strong(expected, active,
            std::memory_order_acquire, std::memory_order_relaxed);
    }
    void leave() noexcept {
        state_.fetch_and(~active, std::memory_order_release);
    }
    bool isClosed() const noexcept {
        return (state_.load(std::memory_order_acquire) & closed) != 0;
    }
    void beginClose() noexcept {
        state_.fetch_or(closed, std::memory_order_acq_rel);
    }
    void finishClose() noexcept {
        beginClose();
        while (state_.load(std::memory_order_acquire) & active)
            std::this_thread::yield();
    }
private:
    static constexpr unsigned active = 1, closed = 2;
    static_assert(std::atomic<unsigned>::is_always_lock_free,
        "Audio session admission requires lock-free atomics");
    std::atomic<unsigned> state_{0};
};
#endif
