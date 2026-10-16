#ifndef JDSP_ANDROID_SESSION_HANDLES_H
#define JDSP_ANDROID_SESSION_HANDLES_H
#include <atomic>
#include <cstdint>
#include <limits>
#include <memory>
#include <mutex>
#include <thread>
#include <unordered_map>
#include <utility>

// Registry lifetime encloses every caller. Insert/remove/destruction are control
// operations. A lease never destroys its engine; retirement drains on control.
template<class T> class SessionHandles {
    struct Record {
        explicit Record(std::unique_ptr<T> value):engine(std::move(value)){}
        std::unique_ptr<T> engine;
        std::atomic<unsigned> callers{0};
        void drain() {while(callers.load(std::memory_order_acquire))std::this_thread::yield();}
        ~Record(){drain();}
    };
public:
    using Handle=uint64_t;
    class Lease {
        friend class SessionHandles;
        explicit Lease(Record* record):record_(record){}
        Record* record_=nullptr;
    public:
        Lease()=default;
        Lease(const Lease&)=delete;
        Lease& operator=(const Lease&)=delete;
        Lease(Lease&& other) noexcept:record_(std::exchange(other.record_,nullptr)){}
        Lease& operator=(Lease&& other) noexcept {
            if(this!=&other){reset();record_=std::exchange(other.record_,nullptr);}return *this;
        }
        ~Lease(){reset();}
        void reset() noexcept {
            auto* record=std::exchange(record_,nullptr);
            if(record)record->callers.fetch_sub(1,std::memory_order_release);
        }
        explicit operator bool() const noexcept{return record_!=nullptr;}
        T* get() const noexcept{return record_?record_->engine.get():nullptr;}
        T* operator->() const noexcept{return get();}
    };
    class Retired {
        friend class SessionHandles;
        explicit Retired(std::unique_ptr<Record> record):record_(std::move(record)){}
        std::unique_ptr<Record> record_;
    public:
        Retired()=default;
        Retired(Retired&&)=default;
        Retired& operator=(Retired&&)=default;
        explicit operator bool() const noexcept{return bool(record_);}
        void drain(){if(record_)record_->drain();}
        T* get() const noexcept{return record_?record_->engine.get():nullptr;}
        void reset(){record_.reset();}
    };
    Handle insert(std::unique_ptr<T>&& value) {
        if(!value)return 0;
        std::lock_guard<std::mutex> lock(mutex_);
        if(next_>static_cast<Handle>(INT64_MAX))return 0;
        Handle id=next_++;
        // Allocate/map an empty record before transferring caller ownership.
        // Failure or an exhausted identity space leaves the caller's value intact.
        auto record=std::make_unique<Record>(nullptr);
        auto inserted=records_.emplace(id,std::move(record));
        inserted.first->second->engine=std::move(value);
        return id;
    }
    // Audio passes nonblocking=true: exactly one registry try_lock attempt.
    Lease acquire(Handle id,bool nonblocking) {
        std::unique_lock<std::mutex> lock(mutex_,std::defer_lock);
        if(nonblocking){if(!lock.try_lock())return {};}
        else lock.lock();
        auto found=records_.find(id);
        if(found==records_.end())return {};
        auto* record=found->second.get();
        if(record->callers.load(std::memory_order_relaxed)==std::numeric_limits<unsigned>::max())return {};
        record->callers.fetch_add(1,std::memory_order_relaxed);
        return Lease(record);
    }
    Retired remove(Handle id) {
        std::lock_guard<std::mutex> lock(mutex_);
        auto found=records_.find(id);
        if(found==records_.end())return {};
        auto record=std::move(found->second);records_.erase(found);
        return Retired(std::move(record));
    }
private:
    static_assert(std::atomic<unsigned>::is_always_lock_free,"Audio lease release must be lock-free");
    std::mutex mutex_;
    Handle next_=1;
    std::unordered_map<Handle,std::unique_ptr<Record>> records_;
};
#endif
