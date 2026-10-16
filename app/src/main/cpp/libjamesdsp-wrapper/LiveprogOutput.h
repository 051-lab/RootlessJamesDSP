#ifndef JDSP_ANDROID_LIVEPROG_OUTPUT_H
#define JDSP_ANDROID_LIVEPROG_OUTPUT_H
#include <array>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <thread>
class LiveprogOutput {
public:
    static constexpr size_t capacity=16,messageBytes=1024;
    struct Message {char text[messageBytes]{};};
    struct Batch {std::array<Message,capacity> messages{};size_t count=0;uint32_t dropped=0;};
    // Producer makes one admission attempt; never allocates, waits or invokes
    // listeners. Oversized messages are dropped whole rather than truncated.
    bool tryPush(const char* text) noexcept {
        if(!text)return false;
        size_t length=0;while(length<messageBytes && text[length])++length;
        if(length==messageBytes){dropped_.fetch_add(1,std::memory_order_relaxed);return false;}
        if(busy_.test_and_set(std::memory_order_acquire)) {
            dropped_.fetch_add(1,std::memory_order_relaxed);return false;
        }
        const bool accepted=count_<capacity;
        if(accepted)std::memcpy(messages_[count_++].text,text,length+1);
        else dropped_.fetch_add(1,std::memory_order_relaxed);
        busy_.clear(std::memory_order_release);return accepted;
    }
    // Control worker only. The returned batch owns its bytes; callback delivery
    // happens after native engine/registry access ends. Drop count wraps at2^32.
    Batch take() {
        while(busy_.test_and_set(std::memory_order_acquire))std::this_thread::yield();
        Batch result;result.count=count_;
        for(size_t i=0;i<count_;++i)result.messages[i]=messages_[i];
        count_=0;result.dropped=dropped_.exchange(0,std::memory_order_relaxed);
        busy_.clear(std::memory_order_release);return result;
    }
private:
    static_assert(std::atomic<uint32_t>::is_always_lock_free,"Output counters must be lock-free");
    std::atomic_flag busy_=ATOMIC_FLAG_INIT;
    std::atomic<uint32_t> dropped_{0};
    std::array<Message,capacity> messages_{};
    size_t count_=0;
};
#endif
