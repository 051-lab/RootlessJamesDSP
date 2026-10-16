#ifndef JDSP_ANDROID_GLOBAL_MEMORY_H
#define JDSP_ANDROID_GLOBAL_MEMORY_H
// Control-side participation shared by legacy JNI, owned sessions and benchmark
// scopes. Each retain must be paired with one release after DSP users drain.
void retainDspGlobalMemory();
void releaseDspGlobalMemory();
class DspGlobalMemoryLease {
public:
    DspGlobalMemoryLease(){retainDspGlobalMemory();}
    ~DspGlobalMemoryLease(){releaseDspGlobalMemory();}
    DspGlobalMemoryLease(const DspGlobalMemoryLease&)=delete;
    DspGlobalMemoryLease& operator=(const DspGlobalMemoryLease&)=delete;
};
#endif
