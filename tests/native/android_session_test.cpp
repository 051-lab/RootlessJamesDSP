#include "SessionAdmission.h"
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <thread>
#define CHECK(x) do { if (!(x)) { std::fprintf(stderr,"FAIL line %d: %s\n",__LINE__,#x); std::abort(); } } while(0)

int main() {
    SessionAdmission first, second;
    CHECK(first.tryEnter());
    CHECK(!first.tryEnter()); // one whole-engine caller at a time
    first.beginClose();
    CHECK(!first.tryEnter());
    CHECK(second.tryEnter()); // closing one engine cannot close another
    second.leave();
    std::atomic<bool> started{false}, finished{false};
    std::thread closer([&] {
        started.store(true, std::memory_order_release);
        first.finishClose();
        finished.store(true, std::memory_order_release);
    });
    while (!started.load(std::memory_order_acquire)) std::this_thread::yield();
    CHECK(!finished.load(std::memory_order_acquire));
    first.leave();
    closer.join();
    CHECK(finished.load(std::memory_order_acquire));
    CHECK(!first.tryEnter());
    first.beginClose(); first.finishClose(); // idempotent close
    SessionAdmission startup;
    startup.beginClose(); startup.finishClose();
    CHECK(!startup.tryEnter());
    SessionAdmission recreated;
    CHECK(recreated.tryEnter()); recreated.leave();
    std::puts("session admission close/drain/isolation PASS");
}
