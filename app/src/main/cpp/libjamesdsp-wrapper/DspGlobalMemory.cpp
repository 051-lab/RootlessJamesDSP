#include "DspGlobalMemory.h"
#include <cstddef>
#include <mutex>
extern "C" {
void JamesDSPGlobalMemoryAllocation();
void JamesDSPGlobalMemoryDeallocation();
}
namespace {
std::mutex globalMemoryMutex;
size_t globalMemoryUsers=0;
}
void retainDspGlobalMemory(){
    std::lock_guard<std::mutex> lock(globalMemoryMutex);
    if(globalMemoryUsers++==0)JamesDSPGlobalMemoryAllocation();
}
void releaseDspGlobalMemory(){
    std::lock_guard<std::mutex> lock(globalMemoryMutex);
    if(globalMemoryUsers && --globalMemoryUsers==0)JamesDSPGlobalMemoryDeallocation();
}
