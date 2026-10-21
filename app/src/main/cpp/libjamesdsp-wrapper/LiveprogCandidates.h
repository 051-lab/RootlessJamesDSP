#ifndef JDSP_LIVEPROG_CANDIDATES_H
#define JDSP_LIVEPROG_CANDIDATES_H
#include <cstdint>
#include <map>
#include <memory>
#include <string>
#include <vector>
extern "C" {
#include "Effects/liveprogRuntime.h"
}
struct LiveprogInitialParameter { std::string name; float value; };
struct LiveprogPreparedCandidate {
    uint64_t handle=0,generation=0;
    LiveProgRuntimeResult status=LIVEPROG_RUNTIME_INVALID;
    LiveProgDiagnostic diagnostic{};
};
// One serialized control owner. Runtime/global memory must outlive this store.
// IDs are process-unique positive signed-64-bit values; never native pointers.
class LiveprogCandidates {
    struct Discard {void operator()(LiveProgCandidate*) const noexcept;};
    using Owner=std::unique_ptr<LiveProgCandidate,Discard>;
    LiveProgRuntime* runtime_;
    std::map<uint64_t,Owner> candidates_;
public:
    explicit LiveprogCandidates(LiveProgRuntime* runtime):runtime_(runtime){}
    LiveprogCandidates(const LiveprogCandidates&)=delete;
    LiveprogCandidates& operator=(const LiveprogCandidates&)=delete;
    LiveprogPreparedCandidate prepare(const std::string& source, const std::vector<LiveprogInitialParameter>& parameters = {});
    LiveProgRuntimeResult publish(uint64_t handle);
    LiveProgRuntimeResult discard(uint64_t handle);
};
#endif
