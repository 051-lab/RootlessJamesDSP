#include "LiveprogCandidates.h"
#include <atomic>
#include <limits>
#include <cstdio>
namespace {
std::atomic<uint64_t> nextHandle{1};
uint64_t reserveHandle() {
    uint64_t value=nextHandle.load(std::memory_order_relaxed);
    while(value<=static_cast<uint64_t>(INT64_MAX)) {
        if(nextHandle.compare_exchange_weak(value,value+1,std::memory_order_relaxed))return value;
    }
    return 0;
}
}
void LiveprogCandidates::Discard::operator()(LiveProgCandidate* candidate) const noexcept {
    if(candidate)LiveProgCandidateDiscard(&candidate);
}
LiveprogPreparedCandidate LiveprogCandidates::prepare(const std::string& source, const std::vector<LiveprogInitialParameter>& parameters) {
    LiveprogPreparedCandidate result;
    if(source.find('\0')!=std::string::npos) {
        result.status=LIVEPROG_RUNTIME_REJECTED;
        result.diagnostic.kind=LIVEPROG_DIAGNOSTIC_INVALID_ARGUMENT;
        result.diagnostic.loadResult=-9;
        std::snprintf(result.diagnostic.message,sizeof(result.diagnostic.message),"Embedded NUL in LiveProg source");
        return result;
    }
    LiveProgRuntimeInfo info{};
    result.status=LiveProgRuntimeGetInfo(runtime_,&info);
    if(result.status!=LIVEPROG_RUNTIME_OK)return result;
    if(info.revision>static_cast<uint64_t>(INT64_MAX)) {result.status=LIVEPROG_RUNTIME_REJECTED;return result;}
    result.generation=info.revision;
    LiveProgCandidate* raw=nullptr;
    std::vector<LiveProgInitialParameter> values;values.reserve(parameters.size());
    for(const auto& parameter:parameters) values.push_back({parameter.name.c_str(),parameter.value});
    result.status=LiveProgRuntimePrepareWithInitialParameters(runtime_,0,source.c_str(),
        values.data(),values.size(),&raw,&result.diagnostic);
    Owner owner(raw);
    if(result.status!=LIVEPROG_RUNTIME_OK)return result;
    const auto identity=reserveHandle();
    if(!identity){result.status=LIVEPROG_RUNTIME_REJECTED;return result;}
    // Allocation failure still discards the unpublished candidate on control.
    candidates_.emplace(identity,std::move(owner));
    result.handle=identity;
    return result;
}
LiveProgRuntimeResult LiveprogCandidates::publish(uint64_t handle) {
    auto entry=candidates_.find(handle);
    if(entry==candidates_.end())return LIVEPROG_RUNTIME_INVALID;
    auto* raw=entry->second.release();
    const auto result=LiveProgRuntimePublish(runtime_,&raw);
    entry->second.reset(raw);
    if(result==LIVEPROG_RUNTIME_OK)candidates_.erase(entry);
    return result;
}
LiveProgRuntimeResult LiveprogCandidates::discard(uint64_t handle) {
    auto entry=candidates_.find(handle);
    if(entry==candidates_.end())return LIVEPROG_RUNTIME_INVALID;
    candidates_.erase(entry);
    return LIVEPROG_RUNTIME_OK;
}
