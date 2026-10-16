#include "SessionHandles.h"
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <future>
#include <memory>
#define CHECK(x) do {if(!(x)){std::fprintf(stderr,"FAIL %d: %s\n",__LINE__,#x);std::abort();}}while(0)
struct Engine { explicit Engine(std::atomic<int>& count):destroyed(count){} ~Engine(){++destroyed;} std::atomic<int>& destroyed; };
int main(){
    std::atomic<int> destroyed{0};
    SessionHandles<Engine> handles;
    auto first=handles.insert(std::make_unique<Engine>(destroyed));
    auto second=handles.insert(std::make_unique<Engine>(destroyed));
    CHECK(first && second && first!=second);
    auto held=handles.acquire(first,true);CHECK(held);
    std::promise<void> removed;
    auto removedFuture=removed.get_future();
    auto closing=std::async(std::launch::async,[&]{
        auto retired=handles.remove(first);
        CHECK(retired);
        removed.set_value();
        retired.drain();
        CHECK(destroyed.load()==0);
    });
    removedFuture.wait();
    CHECK(!handles.acquire(first,true));
    CHECK(handles.acquire(second,true));
    CHECK(closing.wait_for(std::chrono::milliseconds(25))==std::future_status::timeout);
    CHECK(destroyed.load()==0);
    held.reset();closing.get();CHECK(destroyed.load()==1);
    CHECK(!handles.remove(first));
    auto replacement=handles.insert(std::make_unique<Engine>(destroyed));
    CHECK(replacement!=first && replacement!=second);
    CHECK(!handles.acquire(first,false));
    auto other=handles.remove(second);CHECK(other);other.drain();other.reset();
    auto last=handles.remove(replacement);last.drain();last.reset();
    CHECK(destroyed.load()==3);
    std::puts("stable handles: retirement, drain, isolation and stale identity PASS");
}
