#include "LiveprogCandidates.h"
#include "AndroidDspSession.h"
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <future>
#define CHECK(x) do{if(!(x)){std::fprintf(stderr,"FAIL %d: %s\n",__LINE__,#x);std::abort();}}while(0)
using namespace std::chrono_literals;
int main() {
    auto session=AndroidDspSession::create(48000,64);CHECK(session);
    auto other=AndroidDspSession::create(48000,64);CHECK(other);
    const std::string source="@sample\nspl0*=.5;spl1*=.5;";
    auto preparation=session->preparation();CHECK(preparation);
    auto* candidates=preparation.candidates();CHECK(candidates);
    auto first=candidates->prepare(source);
    CHECK(first.status==LIVEPROG_RUNTIME_OK && first.handle>0);
    auto busy=std::async(std::launch::async,[&]{return bool(session->tryControl());});
    CHECK(busy.wait_for(1s)==std::future_status::ready && !busy.get());
    auto* lease=LiveProgProcessingLeaseCreate();CHECK(lease);
    CHECK(LiveProgRuntimeTryAcquire(preparation.runtime(),lease)==LIVEPROG_RUNTIME_OK);
    // Candidate ownership survives BUSY; it can still be published afterward.
    CHECK(candidates->publish(first.handle)==LIVEPROG_RUNTIME_BUSY);
    CHECK(LiveProgProcessingLeaseRelease(lease)==LIVEPROG_RUNTIME_OK);
    CHECK(candidates->publish(first.handle)==LIVEPROG_RUNTIME_OK);
    CHECK(candidates->publish(first.handle)==LIVEPROG_RUNTIME_INVALID);
    CHECK(candidates->discard(first.handle)==LIVEPROG_RUNTIME_INVALID);
    auto stale=candidates->prepare(source);
    auto replacement=candidates->prepare(source);
    CHECK(stale.status==LIVEPROG_RUNTIME_OK && replacement.status==LIVEPROG_RUNTIME_OK);
    CHECK(stale.handle!=replacement.handle && first.handle!=stale.handle);
    CHECK(candidates->publish(replacement.handle)==LIVEPROG_RUNTIME_OK);
    CHECK(candidates->publish(stale.handle)==LIVEPROG_RUNTIME_STALE);
    CHECK(candidates->discard(stale.handle)==LIVEPROG_RUNTIME_OK);
    CHECK(candidates->discard(stale.handle)==LIVEPROG_RUNTIME_INVALID);
    auto invalid=candidates->prepare("@sample\nspl0=;");
    CHECK(invalid.status==LIVEPROG_RUNTIME_FAILED && invalid.handle==0);
    CHECK(invalid.diagnostic.section==LIVEPROG_SECTION_SAMPLE && invalid.diagnostic.sourceLine==2);
    CHECK(invalid.diagnostic.message[0]);
    CHECK(candidates->prepare(std::string("@sample\n\0spl0=0;",17)).status==LIVEPROG_RUNTIME_REJECTED);
    auto outstanding=candidates->prepare(source);CHECK(outstanding.handle);
    auto otherPreparation=other->preparation();CHECK(otherPreparation);
    auto foreign=otherPreparation.candidates()->prepare(source);CHECK(foreign.handle && foreign.handle!=outstanding.handle);
    CHECK(otherPreparation.candidates()->publish(outstanding.handle)==LIVEPROG_RUNTIME_INVALID);
    CHECK(candidates->publish(foreign.handle)==LIVEPROG_RUNTIME_INVALID);
    // Session teardown must discard forgotten candidates before destroying runtime/global memory.
    preparation.reset();otherPreparation.reset();
    auto control=session->tryControl();CHECK(control);control.reset();
    session->finishClose();other->finishClose();
    CHECK(!session->tryControl());
    CHECK(LiveProgProcessingLeaseDestroy(&lease)==LIVEPROG_RUNTIME_OK);
    std::puts("owned candidate IDs, BUSY retention, stale/foreign rejection and close cleanup PASS");
}
