#include <android/log.h>

#define TAG "JamesDspWrapper_JNI"
#include <Log.h>

#include <string>
#include <cmath>
#include <cstdlib>
#include <jni.h>
#include <mutex>
#include <new>
#include <cstring>
#include <climits>
#include "SessionHandles.h"
#include <vector>

#include "JamesDspWrapper.h"
#include "DspGlobalMemory.h"
#include "LiveprogCandidates.h"
#include "LiveprogJni.h"
#include "JArrayList.h"
#include "EelVmVariable.h"

extern "C" {
#include "../EELStdOutExtension.h"
#include <jdsp_header.h>
}

static JavaVM* javaVm = nullptr;
static SessionHandles<JamesDspWrapper> wrapperRegistry;
static void throwLiveprogException(JNIEnv*,const char*,const char*);

#define RETURN_IF_NULL(name, retval) \
    if(name == nullptr)      \
        return retval;

#define DECLARE_WRAPPER(retval) \
     auto wrapperLease = wrapperRegistry.acquire(static_cast<uint64_t>(self), false); \
     auto* wrapper = wrapperLease.get(); \
     if(wrapper == nullptr) \
        return retval;

class StdoutScope {
public:
    explicit StdoutScope(JamesDspWrapper* wrapper):previous_(getStdOutHandler()) {
        setStdOutHandler(receiveLiveprogStdOut,wrapper);
    }
    ~StdoutScope(){setStdOutHandler(previous_.handler,previous_.userData);}
private:
    StdOutBinding previous_;
};

#define DECLARE_DSP(retval) \
    DECLARE_WRAPPER(retval) \
    auto sessionControl = wrapper->session->control(); \
    if(!sessionControl)return retval; \
    auto* dsp = sessionControl.dsp(); \
    auto* runtime = sessionControl.runtime(); \
    StdoutScope stdoutScope(wrapper);

// Audio performs one registry admission attempt; denied interleaved calls
// still validate/copy the submitted range. Array-returning APIs return input.
#define DECLARE_AUDIO_DSP \
    auto wrapperLease = wrapperRegistry.acquire(static_cast<uint64_t>(self), true); \
    auto* wrapper = wrapperLease.get(); \
    auto* session = wrapper == nullptr ? nullptr : wrapper->session.get(); \
    StdoutScope stdoutScope(wrapper);

#define DECLARE_WRAPPER_V DECLARE_WRAPPER()
#define DECLARE_DSP_V DECLARE_DSP()
#define DECLARE_WRAPPER_B DECLARE_WRAPPER(false)
#define DECLARE_DSP_B DECLARE_DSP(false)

inline bool normalizeProcessRange(JNIEnv* env, jarray input, jarray output, jint& offset, jint& size)
{
    if(input == nullptr || output == nullptr)
        return false;

    const jsize inputLength = env->GetArrayLength(input);
    const jsize outputLength = env->GetArrayLength(output);
    if(offset < 0)
        offset = 0;
    if(size < 0)
        size = inputLength - offset;
    if(offset > inputLength || size <= 0 || size > inputLength - offset ||
       size > outputLength || (size & 1) != 0)
    {
        LOGE("JamesDspWrapper::process: invalid range offset=%d size=%d input=%d output=%d",
             offset, size, inputLength, outputLength)
        return false;
    }
    return true;
}

inline int32_t arySearch(int32_t *array, int32_t N, int32_t x)
{
    for (int32_t i = 0; i < N; i++)
    {
        if (array[i] == x)
            return i;
    }
    return -1;
}

#define FLOIDX 20000
/*inline void* GetStringForIndex(eel_string_context_state *st, float val, int32_t write)
{
    auto castedValue = (int32_t)(val + 0.5f);
    if (castedValue < FLOIDX)
        return nullptr;
    int32_t idx = arySearch(st->map, st->slot, castedValue);
    if (idx < 0)
        return nullptr;
    if (!write)
    {
        s_str *tmp = &st->m_literal_strings[idx];
        const char *s = s_str_c_str(tmp);
        return (void*)s;
    }
    else
        return (void*)&st->m_literal_strings[idx];
}*/

extern "C" JNIEXPORT jlong JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_alloc(JNIEnv *env, jobject obj, jobject callback)
{
    auto* self = new(std::nothrow) JamesDspWrapper{};
    if(self == nullptr)
        return 0;

    self->callbackInterface = env->NewGlobalRef(callback);
    auto cleanup = [&]() {
        if(self->callbackInterface != nullptr)
            env->DeleteGlobalRef(self->callbackInterface);
        delete self;
    };
    if(self->callbackInterface == nullptr)
    {
        cleanup();
        return 0;
    }

    jclass callbackClass = env->GetObjectClass(callback);
    if (callbackClass == nullptr)
    {
        LOGE("JamesDspWrapper::ctor: Cannot find callback class");
        cleanup();
        return 0;
    }
    else
    {
        self->callbackOnLiveprogOutput = env->GetMethodID(callbackClass, "onLiveprogOutput",
                                                      "(Ljava/lang/String;)V");
        self->callbackOnLiveprogExec = env->GetMethodID(callbackClass, "onLiveprogExec",
                                                    "(Ljava/lang/String;)V");
        self->callbackOnLiveprogResult = env->GetMethodID(callbackClass, "onLiveprogResult",
                                                          "(ILjava/lang/String;Ljava/lang/String;)V");
        self->callbackOnVdcParseError = env->GetMethodID(callbackClass, "onVdcParseError",
                                                          "()V");
        if (self->callbackOnLiveprogOutput == nullptr || self->callbackOnLiveprogExec == nullptr ||
            self->callbackOnLiveprogResult == nullptr || self->callbackOnVdcParseError == nullptr)
        {
            LOGE("JamesDspWrapper::ctor: Cannot find callback method");
            env->DeleteLocalRef(callbackClass);
            cleanup();
            return 0;
        }
    }
    env->DeleteLocalRef(callbackClass);

    self->session=AndroidDspSession::create(48000,128);
    if(!self->session){cleanup();return 0;}
    std::unique_ptr<JamesDspWrapper> owner(self);
    uint64_t identity=0;
    try { identity=wrapperRegistry.insert(std::move(owner)); }
    catch(const std::bad_alloc&) { /* caller ownership is retained */ }
    if(identity==0)
    {
        env->DeleteGlobalRef(self->callbackInterface);
        return 0;
    }
    return static_cast<jlong>(identity);
}

extern "C" JNIEXPORT void JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(JNIEnv *env, jobject obj, jlong self)
{
    auto retired=wrapperRegistry.remove(static_cast<uint64_t>(self));
    if(!retired)return;
    retired.drain();
    auto* wrapper=retired.get();
    wrapper->session->beginClose();
    wrapper->session->finishClose();
    env->DeleteGlobalRef(wrapper->callbackInterface);
}


extern "C" JNIEXPORT jint JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_getBenchmarkSize(JNIEnv *env, jobject obj) {
    return MAX_BENCHMARK;
}

extern "C" JNIEXPORT void JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_runBenchmark(JNIEnv *env, jobject obj, jdoubleArray jc0, jdoubleArray jc1)
{
    LOGD("JamesDspWrapper::runBenchmark: started");

    if(jc0 == nullptr || jc1 == nullptr || env->GetArrayLength(jc0) != MAX_BENCHMARK ||
       env->GetArrayLength(jc1) != MAX_BENCHMARK)
    {
        LOGE("JamesDspWrapper::runBenchmark: invalid output arrays")
        return;
    }

    auto c0 = env->GetDoubleArrayElements(jc0, nullptr);
    if(c0 == nullptr)
        return;
    auto c1 = env->GetDoubleArrayElements(jc1, nullptr);
    if(c1 == nullptr)
    {
        env->ReleaseDoubleArrayElements(jc0, c0, JNI_ABORT);
        return;
    }

    DspGlobalMemoryLease globalMemory;
    JamesDSP_Start_benchmark();
    JamesDSP_Save_benchmark(c0, c1);

    env->ReleaseDoubleArrayElements(jc0, c0, 0);
    env->ReleaseDoubleArrayElements(jc1, c1, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_loadBenchmark(JNIEnv *env, jobject obj, jdoubleArray jc0, jdoubleArray jc1)
{
    LOGD("JamesDspWrapper::loadBenchmark: loading data");

    if(jc0 == nullptr || jc1 == nullptr || env->GetArrayLength(jc0) != MAX_BENCHMARK ||
       env->GetArrayLength(jc1) != MAX_BENCHMARK)
    {
        LOGE("JamesDspWrapper::loadBenchmark: invalid input arrays")
        return;
    }

    auto c0 = env->GetDoubleArrayElements(jc0, nullptr);
    if(c0 == nullptr)
        return;
    auto c1 = env->GetDoubleArrayElements(jc1, nullptr);
    if(c1 == nullptr)
    {
        env->ReleaseDoubleArrayElements(jc0, c0, JNI_ABORT);
        return;
    }

    DspGlobalMemoryLease globalMemory;
    JamesDSP_Load_benchmark(c0, c1);

    env->ReleaseDoubleArrayElements(jc0, c0, JNI_ABORT);
    env->ReleaseDoubleArrayElements(jc1, c1, JNI_ABORT);
}

extern "C"
JNIEXPORT void JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setSamplingRate(JNIEnv *env,
                                                                                 jobject obj,
                                                                                 jlong self,
                                                                                 jfloat sample_rate,
                                                                                 jboolean force_refresh)
{
    DECLARE_DSP_V
    if(!std::isfinite(sample_rate) || sample_rate <= 0.0f)
    {
        LOGE("JamesDspWrapper::setSamplingRate: invalid sample rate %f", sample_rate)
        return;
    }
    JamesDSPSetDirectSampleRate(dsp, 0);
    JamesDSPSetSampleRate(dsp, sample_rate, force_refresh);
}

extern "C"
JNIEXPORT void JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setDirectSamplingRate(JNIEnv *env,
                                                                                       jobject obj,
                                                                                       jlong self,
                                                                                       jfloat sample_rate,
                                                                                       jboolean force_refresh)
{
    DECLARE_DSP_V
    if(!std::isfinite(sample_rate) || sample_rate <= 0.0f)
    {
        LOGE("JamesDspWrapper::setDirectSamplingRate: invalid sample rate %f", sample_rate)
        return;
    }
    JamesDSPSetDirectSampleRate(dsp, 1);
    JamesDSPSetSampleRate(dsp, sample_rate, force_refresh);
}

// Opt-in transactional acceptance for LocalEngine. Legacy void setters retain their ABI.
extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_configureSamplingRate(
        JNIEnv* env,jobject obj,jlong self,jfloat sample_rate,jboolean direct)
{
    if(!std::isfinite(sample_rate) || sample_rate<1.f ||
       static_cast<double>(sample_rate)>INT_MAX || (direct!=JNI_FALSE && direct!=JNI_TRUE))return false;
    DECLARE_DSP_B
    const int previousDirect=dsp->directSampleRate;
    const bool asrc=!direct && (sample_rate<44100.f || sample_rate>48000.f);
    float effective=sample_rate;
    if(asrc) {
        const int rounded=static_cast<int>(sample_rate);
        if((rounded%48000==0 || 48000%rounded==0) && rounded!=48000)effective=48000;
        else if((rounded%44100==0 || 44100%rounded==0) && rounded!=44100)effective=44100;
        else effective=48000;
    }
    JamesDSPSetDirectSampleRate(dsp,direct);
    JamesDSPSetSampleRate(dsp,sample_rate,0);
    const bool accepted=dsp->trueSampleRate==sample_rate && dsp->fs==effective &&
        bool(dsp->enableASRC)==asrc && bool(dsp->directSampleRate)==bool(direct);
    if(!accepted)JamesDSPSetDirectSampleRate(dsp,previousDirect);
    return accepted;
}

#ifdef JDSP_ANDROID_TEST_PROBES
// Test-only diagnostic: returns the engine's current sample-rate state as
// {trueSampleRate, fs, enableASRC, directSampleRate}. It mirrors the invariant
// guarded by the early-return in JamesDSPSetSampleRate and lets instrumented
// regression tests observe rate/ASRC transitions without reaching into the
// engine mutex or exposing production diagnostic APIs. The Kotlin declaration
// lives only in the androidTest source set (JamesDspStateProbe), so this is
// unreachable from production code paths.
extern "C" JNIEXPORT jfloatArray JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspStateProbe_getSamplingState(JNIEnv *env,
                                                                                    jobject obj,
                                                                                    jlong self)
{
    DECLARE_DSP(nullptr)
    jfloatArray result = env->NewFloatArray(4);
    if(result == nullptr)
        return nullptr;
    float state[4] = {
        dsp->trueSampleRate,
        dsp->fs,
        static_cast<float>(dsp->enableASRC),
        static_cast<float>(dsp->directSampleRate),
    };
    env->SetFloatArrayRegion(result, 0, 4, state);
    return result;
}

#endif

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setBlockSize(JNIEnv *env,
                                                                              jobject obj,
                                                                              jlong self,
                                                                              jint frames)
{
    DECLARE_DSP_B
    if(frames <= 0)
        return false;
    JamesDSPSetBlockSize(dsp, static_cast<size_t>(frames));
    return dsp->blockSizeMax>=static_cast<size_t>(frames) && dsp->blockSize==static_cast<size_t>(frames);
}


extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_isHandleValid(JNIEnv *env, jobject obj, jlong self)
{
    DECLARE_WRAPPER_B
    return wrapper->session != nullptr;
}

extern "C"
JNIEXPORT void JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processInt16(JNIEnv *env, jobject obj, jlong self, jshortArray inputObj, jshortArray outputObj, jint offset, jint size)
{
    DECLARE_AUDIO_DSP
    if(!normalizeProcessRange(env, inputObj, outputObj, offset, size))
        return;

    auto input = env->GetShortArrayElements(inputObj, nullptr);
    if(input == nullptr)
        return;
    auto output = env->GetShortArrayElements(outputObj, nullptr);
    if(output == nullptr)
    {
        env->ReleaseShortArrayElements(inputObj, input, JNI_ABORT);
        return;
    }
    if(session)session->tryProcess(PcmFormat::S16,input+offset,output,size/2);
    else std::memmove(output,input+offset,static_cast<size_t>(size)*sizeof(int16_t));
    env->ReleaseShortArrayElements(inputObj, input, JNI_ABORT);
    env->ReleaseShortArrayElements(outputObj, output, 0);
}

extern "C"
JNIEXPORT void JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processInt32(JNIEnv *env, jobject obj, jlong self, jintArray inputObj, jintArray outputObj, jint offset, jint size)
{
    DECLARE_AUDIO_DSP
    if(!normalizeProcessRange(env, inputObj, outputObj, offset, size))
        return;

    auto input = env->GetIntArrayElements(inputObj, nullptr);
    if(input == nullptr)
        return;
    auto output = env->GetIntArrayElements(outputObj, nullptr);
    if(output == nullptr)
    {
        env->ReleaseIntArrayElements(inputObj, input, JNI_ABORT);
        return;
    }
    if(session)session->tryProcess(PcmFormat::S32,input+offset,output,size/2);
    else std::memmove(output,input+offset,static_cast<size_t>(size)*sizeof(int32_t));
    env->ReleaseIntArrayElements(inputObj, input, JNI_ABORT);
    env->ReleaseIntArrayElements(outputObj, output, 0);
}

extern "C"
JNIEXPORT jbooleanArray JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processInt24Packed(JNIEnv *env, jobject obj, jlong self, jbooleanArray inputObj)
{
    /* We need to use jbooleanArray (= unsigned 8-bit) instead of jbyteArray (= signed 8-bit) here! */

    // Return inputObj if DECLARE failed
    DECLARE_AUDIO_DSP
    if(!session)return inputObj;

    if(inputObj == nullptr)
        return nullptr;

    auto inputLength = env->GetArrayLength(inputObj);
    if(inputLength == 0 || inputLength % 6 != 0)
    {
        LOGE("JamesDspWrapper::processInt24Packed: input must contain complete stereo frames")
        return inputObj;
    }
    auto outputObj = env->NewBooleanArray(inputLength);
    if(outputObj == nullptr)
        return inputObj;

    auto input = env->GetBooleanArrayElements(inputObj, nullptr);
    if(input == nullptr)
        return inputObj;
    auto output = env->GetBooleanArrayElements(outputObj, nullptr);
    if(output == nullptr)
    {
        env->ReleaseBooleanArrayElements(inputObj, input, JNI_ABORT);
        return inputObj;
    }
    session->tryProcess(PcmFormat::PackedS24,input,output,inputLength/6);
    env->ReleaseBooleanArrayElements(inputObj, input, JNI_ABORT);
    env->ReleaseBooleanArrayElements(outputObj, output, 0);
    return outputObj;
}

extern "C"
JNIEXPORT jintArray JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processInt8U24(JNIEnv *env, jobject obj, jlong self, jintArray inputObj)
{
    // Return inputObj if DECLARE failed
    DECLARE_AUDIO_DSP
    if(!session)return inputObj;

    if(inputObj == nullptr)
        return nullptr;

    auto inputLength = env->GetArrayLength(inputObj);
    if(inputLength == 0 || (inputLength & 1) != 0)
    {
        LOGE("JamesDspWrapper::processInt8U24: input must contain complete stereo frames")
        return inputObj;
    }
    auto outputObj = env->NewIntArray(inputLength);
    if(outputObj == nullptr)
        return inputObj;

    auto input = env->GetIntArrayElements(inputObj, nullptr);
    if(input == nullptr)
        return inputObj;
    auto output = env->GetIntArrayElements(outputObj, nullptr);
    if(output == nullptr)
    {
        env->ReleaseIntArrayElements(inputObj, input, JNI_ABORT);
        return inputObj;
    }
    session->tryProcess(PcmFormat::S24InS32,input,output,inputLength/2);
    env->ReleaseIntArrayElements(inputObj, input, JNI_ABORT);
    env->ReleaseIntArrayElements(outputObj, output, 0);
    return outputObj;
}

extern "C"
JNIEXPORT void JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_processFloat(JNIEnv *env, jobject obj, jlong self, jfloatArray inputObj, jfloatArray outputObj, jint offset, jint size)
{
    DECLARE_AUDIO_DSP
    if(!normalizeProcessRange(env, inputObj, outputObj, offset, size))
        return;

    auto input = env->GetFloatArrayElements(inputObj, nullptr);
    if(input == nullptr)
        return;
    auto output = env->GetFloatArrayElements(outputObj, nullptr);
    if(output == nullptr)
    {
        env->ReleaseFloatArrayElements(inputObj, input, JNI_ABORT);
        return;
    }

    if(session)session->tryProcess(PcmFormat::F32,input+offset,output,size/2);
    else std::memmove(output,input+offset,static_cast<size_t>(size)*sizeof(float));

    env->ReleaseFloatArrayElements(inputObj, input, JNI_ABORT);
    env->ReleaseFloatArrayElements(outputObj, output, 0);
}

// Bounded handoff bundle: no Java callbacks, source execution, allocation or reclamation.
extern "C" JNIEXPORT jint JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_tryDarwinHandoff(
    JNIEnv*,jobject,jlong self,jboolean external,jboolean harmonics,
    jfloat threshold,jfloat release,jfloat gain) {
    if(!std::isfinite(threshold)||!std::isfinite(release)||!std::isfinite(gain)||(!external&&harmonics))
        return LIVEPROG_RUNTIME_REJECTED;
    if(self<=0)return LIVEPROG_RUNTIME_INVALID;
    auto wrapper=wrapperRegistry.acquire(static_cast<uint64_t>(self),true);
    // A missed nonblocking registry admission and a retired identity both require caller recheck.
    if(!wrapper)return LIVEPROG_RUNTIME_BUSY;
    auto control=wrapper->session->tryControl();
    if(!control)return LIVEPROG_RUNTIME_BUSY;
    auto* dsp=control.dsp();
    if(external) {
        Convolver1DDisable(dsp);
        if(harmonics)VacuumTubeDisable(dsp);
    }
    JLimiterSetCoefficients(dsp,threshold,release);
    JamesDSPSetPostGain(dsp,external?0.f:gain);
    JLimiterSetEnabled(dsp,!external);
    return LIVEPROG_RUNTIME_OK;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setLimiter(JNIEnv *env, jobject obj, jlong self, jfloat threshold, jfloat release)
{
    DECLARE_DSP_B
    if(!std::isfinite(threshold) || !std::isfinite(release))
        return false;
    JLimiterSetCoefficients(dsp, threshold, release);
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setLimiterEnabled(JNIEnv *env, jobject obj, jlong self, jboolean enabled)
{
    DECLARE_DSP_B
    JLimiterSetEnabled(dsp, enabled);
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setPostGain(JNIEnv *env, jobject obj, jlong self, jfloat gain)
{
    DECLARE_DSP_B
    if(!std::isfinite(gain))
        return false;
    JamesDSPSetPostGain(dsp, gain);
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setMultiEqualizer(JNIEnv *env, jobject obj, jlong self,
                                                                                   jboolean enable, jint filterType, jint interpolationMode,
                                                                                   jdoubleArray bands)
{
    DECLARE_DSP_B

    if(bands == nullptr)
    {
        LOGW("JamesDspWrapper::setMultiEqualizer: EQ band pointer is NULL. Disabling EQ");
        MultimodalEqualizerDisable(dsp);
        return !enable;
    }

    if(env->GetArrayLength(bands) != 30)
    {
        LOGE("JamesDspWrapper::setMultiEqualizer: Invalid EQ data. 30 semicolon-separated fields expected, "
                      "found %d fields instead.", env->GetArrayLength(bands));
        return false;
    }

    if(enable)
    {
        auto* nativeBands = (env->GetDoubleArrayElements(bands, nullptr));
        if(nativeBands == nullptr)
            return false;
        MultimodalEqualizerAxisInterpolation(dsp, interpolationMode, filterType, nativeBands, nativeBands + 15);
        env->ReleaseDoubleArrayElements(bands, nativeBands, JNI_ABORT);
        MultimodalEqualizerEnable(dsp, 1);
    }
    else
    {
        MultimodalEqualizerDisable(dsp);
    }
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setVdc(JNIEnv *env, jobject obj, jlong self,
                                                                       jboolean enable, jstring vdcContents)
{
    DECLARE_DSP_B
    if(enable)
    {
        if(vdcContents == nullptr)
            return false;
        const char *nativeString = env->GetStringUTFChars(vdcContents, nullptr);
        if(nativeString == nullptr)
            return false;
        DDCStringParser(dsp, (char*)nativeString);
        env->ReleaseStringUTFChars(vdcContents, nativeString);

        int ret = DDCEnable(dsp, 1);
        if (ret <= 0)
        {
            LOGE("JamesDspWrapper::setVdc: Call to DDCEnable failed. Invalid DDC parameter?");
            LOGE("JamesDspWrapper::setVdc: Disabling DDC engine");
            DDCDisable(dsp);
            jobject callback = env->NewLocalRef(wrapper->callbackInterface);
            const jmethodID onError = wrapper->callbackOnVdcParseError;
            sessionControl.reset();
            wrapperLease.reset();
            if(callback != nullptr)
            {
                env->CallVoidMethod(callback, onError);
                env->DeleteLocalRef(callback);
            }
            return false;
        }
    }
    else
    {
        DDCDisable(dsp);
    }
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setCompander(JNIEnv *env, jobject obj, jlong self,
                                                                              jboolean enable, jfloat timeConstant, jint granularity, jint tfresolution, jdoubleArray bands)
{
    DECLARE_DSP_B

    if(bands == nullptr)
    {
        LOGW("JamesDspWrapper::setCompander: Compander band pointer is NULL. Disabling compander");
        CompressorDisable(dsp);
        return !enable;
    }

    if(env->GetArrayLength(bands) != 14)
    {
        LOGE("JamesDspWrapper::setCompander: Invalid compander data. 14 semicolon-separated fields expected, "
             "found %d fields instead.", env->GetArrayLength(bands));
        return false;
    }

    if(enable)
    {
        CompressorSetParam(dsp, timeConstant, granularity, tfresolution, 0);
        auto* nativeBands = (env->GetDoubleArrayElements(bands, nullptr));
        if(nativeBands == nullptr)
            return false;
        CompressorSetGain(dsp, nativeBands, nativeBands + 7, 1);
        env->ReleaseDoubleArrayElements(bands, nativeBands, JNI_ABORT);
        CompressorEnable(dsp, 1);
    }
    else
    {
        CompressorDisable(dsp);
    }
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setReverb(JNIEnv *env, jobject obj, jlong self,
                                                                          jboolean enable, jint preset)
{
    DECLARE_DSP_B
    if(enable)
    {
        Reverb_SetParam(dsp, preset);
        ReverbEnable(dsp);
    }
    else
    {
        ReverbDisable(dsp);
    }
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setConvolver(JNIEnv *env, jobject obj, jlong self,
                                                                             jboolean enable, jfloatArray impulseResponse,
                                                                             jint irChannels, jint irFrames)
{
    DECLARE_DSP_B

    if(!enable)
    {
        Convolver1DDisable(dsp);
        return true;
    }

    if(impulseResponse == nullptr || irChannels <= 0 || irFrames <= 0)
    {
        LOGW("JamesDspWrapper::setConvolver: Invalid impulse response metadata");
        return false;
    }

    const jsize impulseLength = env->GetArrayLength(impulseResponse);
    const jlong expectedLength = static_cast<jlong>(irChannels) * irFrames;
    if(expectedLength != impulseLength)
    {
        LOGW("JamesDspWrapper::setConvolver: Invalid impulse response length: expected=%lld actual=%d",
             static_cast<long long>(expectedLength), impulseLength);
        return false;
    }

    LOGD("JamesDspWrapper::setConvolver: Impulse response loaded: channels=%d, frames=%d", irChannels, irFrames);
    auto* nativeImpulse = env->GetFloatArrayElements(impulseResponse, nullptr);
    if(nativeImpulse == nullptr)
        return false;

    Convolver1DDisable(dsp);
    const int success = Convolver1DLoadImpulseResponse(dsp, nativeImpulse, irChannels, irFrames, 1);
    env->ReleaseFloatArrayElements(impulseResponse, nativeImpulse, JNI_ABORT);

    if(success > 0)
        Convolver1DEnable(dsp);
    else
    {
        LOGD("JamesDspWrapper::setConvolver: Failed to update convolver. Convolver1DLoadImpulseResponse returned an error.");
        return false;
    }

    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setGraphicEq(JNIEnv *env, jobject obj, jlong self,
                                                                             jboolean enable, jstring graphicEq)
{
    DECLARE_DSP_B
    if(graphicEq == nullptr || env->GetStringUTFLength(graphicEq) <= 0)
    {
        LOGE("JamesDspWrapper::setGraphicEq: graphicEq is empty or NULL. Disabling graphic eq.");
        enable = false;
    }

    if(enable)
    {
        const char *nativeString = env->GetStringUTFChars(graphicEq, nullptr);
        if(nativeString == nullptr)
            return false;
        ArbitraryResponseEqualizerStringParser(dsp, (char*)nativeString);
        env->ReleaseStringUTFChars(graphicEq, nativeString);

        ArbitraryResponseEqualizerEnable(dsp, 1);
    }
    else
        ArbitraryResponseEqualizerDisable(dsp);

    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setCrossfeed(JNIEnv *env, jobject obj, jlong self,
                                                                             jboolean enable, jint mode, jint customFcut, jint customFeed)
{
    DECLARE_DSP_B
    if(mode == 99)
    {
        memset(&dsp->advXF.bs2b, 0, sizeof(dsp->advXF.bs2b));
        BS2BInit(&dsp->advXF.bs2b[1], (unsigned int)dsp->fs, ((unsigned int)customFcut | ((unsigned int)customFeed << 16)));
        dsp->advXF.mode = 1;
    }
    else
    {
       CrossfeedChangeMode(dsp, mode);
    }

    if(enable)
        CrossfeedEnable(dsp, 1);
    else
        CrossfeedDisable(dsp);

    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setBassBoost(JNIEnv *env, jobject obj, jlong self,
                                                                             jboolean enable, jfloat maxGain)
{
    DECLARE_DSP_B
    if(enable)
    {
        BassBoostSetParam(dsp, maxGain);
        BassBoostEnable(dsp);
    }
    else
    {
        BassBoostDisable(dsp);
    }
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setStereoEnhancement(JNIEnv *env, jobject obj, jlong self,
                                                                                     jboolean enable, jfloat level)
{
    DECLARE_DSP_B
    StereoEnhancementDisable(dsp);
    StereoEnhancementSetParam(dsp, level / 100.0f);
    if(enable)
    {
        StereoEnhancementEnable(dsp);
    }
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setVacuumTube(JNIEnv *env, jobject obj, jlong self,
                                                                              jboolean enable, jfloat level)
{
    DECLARE_DSP_B
    if(!std::isfinite(level))
        return false;
    if(enable)
    {
        VacuumTubeSetGain(dsp, level / 100.0f);
        VacuumTubeEnable(dsp);
    }
    else
    {
        VacuumTubeDisable(dsp);
    }
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setVacuumTubeHarmonicGain(JNIEnv *env, jobject obj,
                                                                                           jlong self, jfloat amount)
{
    DECLARE_DSP_B
    if(!std::isfinite(amount))
        return false;
    VacuumTubeSetHarmonicGain(dsp, amount);
    return true;
}

extern "C" JNIEXPORT jfloat JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_getLimiterGainReduction(JNIEnv *env, jobject obj, jlong self)
{
    DECLARE_DSP(0.0f)
    if(!dsp->limiter.enabled || dsp->limiter.envOverThreshold <= dsp->limiter.threshold)
        return 0.0f;
    return 20.0f * std::log10(dsp->limiter.envOverThreshold / dsp->limiter.threshold);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_setLiveprog(JNIEnv *env, jobject obj, jlong self,
                                                                            jboolean enable, jstring id, jstring liveprogContent)
{
    DECLARE_DSP_B

    if(id == nullptr || liveprogContent == nullptr)
        return false;

    const char *nativeString = env->GetStringUTFChars(liveprogContent, nullptr);
    if(nativeString == nullptr)
        return false;
    if(strlen(nativeString) < 1) {
        LOGD("JamesDspWrapper::setLiveprog: empty file")
        env->ReleaseStringUTFChars(liveprogContent, nativeString);
        if(LiveProgRuntimeSetEnabled(runtime,0,0)!=LIVEPROG_RUNTIME_OK)return false;
        wrapper->liveprogEnabled=false;
        return true;
    }

    char errorBuffer[512] = { 0 };
    int ret=LIVEPROG_LOAD_INVALID_ARGUMENT;
    LiveProgCandidate* candidate=nullptr;
    LiveProgRuntimeInfo info;
    // Publish and enable are serialized here; reserve both revision advances.
    if(LiveProgRuntimeGetInfo(runtime,&info)==LIVEPROG_RUNTIME_OK && info.revision<UINT64_MAX-1)
    {
        const auto prepared=LiveProgRuntimePrepare(runtime,0,nativeString,&candidate,&ret,errorBuffer,sizeof(errorBuffer));
        if(prepared==LIVEPROG_RUNTIME_OK)
        {
            if(LiveProgRuntimePublish(runtime,&candidate)!=LIVEPROG_RUNTIME_OK)ret=LIVEPROG_LOAD_INVALID_ARGUMENT;
            else if(LiveProgRuntimeSetEnabled(runtime,0,enable && !wrapper->liveprogFrozen)!=LIVEPROG_RUNTIME_OK)ret=LIVEPROG_LOAD_INVALID_ARGUMENT;
            else wrapper->liveprogEnabled=enable;
        }
    }
    if(candidate)LiveProgCandidateDiscard(&candidate);
    LiveProgRuntimeReclaim(runtime,nullptr);
    env->ReleaseStringUTFChars(liveprogContent, nativeString);

    const char* errorString = errorBuffer[0] == '\0' ? nullptr : errorBuffer;
    if(errorString != nullptr)
    {
        LOGW("JamesDspWrapper::setLiveprog: NSEEL_code_getcodeerror: Syntax error in script file, cannot load. Reason: %s", errorString);
    }
    if(ret <= 0)
    {
        LOGW("JamesDspWrapper::setLiveprog: %s", checkErrorCode(ret));
    }

    // A listener may synchronously close this engine. Finish native work first,
    // snapshot the recipient and never dereference wrapper/dsp after delivery.
    jobject callback = env->NewLocalRef(wrapper->callbackInterface);
    const jmethodID onExec = wrapper->callbackOnLiveprogExec;
    const jmethodID onResult = wrapper->callbackOnLiveprogResult;
    sessionControl.reset();
    wrapperLease.reset();
    jstring errorStringJni = callback == nullptr || errorString == nullptr ? nullptr : env->NewStringUTF(errorString);
    if(callback != nullptr && !env->ExceptionCheck())
    {
        env->CallVoidMethod(callback, onExec, id);
        if(!env->ExceptionCheck())
            env->CallVoidMethod(callback, onResult, ret, id, errorStringJni);
    }
    if(errorStringJni != nullptr)
        env->DeleteLocalRef(errorStringJni);
    if(callback != nullptr)
        env->DeleteLocalRef(callback);
    return ret > 0;
}


extern "C" JNIEXPORT jobject JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_enumerateEelVariables(JNIEnv *env, jobject obj, jlong self)
{
    auto array = JArrayList(env);

    // Return empty array if DECLARE failed
    DECLARE_DSP(array.getJavaReference())

    size_t required = 0;
    const auto queried = LiveProgRuntimeCopyVariables(runtime,0,nullptr,0,&required);
    if(queried != LIVEPROG_RUNTIME_OK || required == 0)
        return array.getJavaReference();
    std::vector<LiveProgVariableSnapshot> variables;
    try { variables.resize(required); }
    catch(const std::bad_alloc&) { return array.getJavaReference(); }
    const auto copied = LiveProgRuntimeCopyVariables(runtime,0,variables.data(),variables.size(),&required);
    if(copied != LIVEPROG_RUNTIME_OK)
        return array.getJavaReference();
    for(size_t i = 0; i < required; ++i)
    {
        const auto value = std::to_string(variables[i].value);
        auto var = EelVmVariable(env, variables[i].name, value.c_str(), false);
        if(var.isValid()) array.add(var.getJavaReference());
    }

    return array.getJavaReference();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_manipulateEelVariable(JNIEnv *env, jobject obj, jlong self,
                                                                                      jstring name, jfloat value)
{
    DECLARE_DSP_B
    if(name == nullptr)
        return false;

    const char *nativeName = env->GetStringUTFChars(name, nullptr);
    if(nativeName == nullptr)
        return false;
    LiveProgParameterResult outcome=LIVEPROG_PARAMETER_REJECTED;
    const bool updated = LiveProgRuntimeSetParameter(runtime,0,nativeName,value,&outcome)==LIVEPROG_RUNTIME_OK && outcome==LIVEPROG_PARAMETER_APPLIED;
    if(!updated)
        LOGE("JamesDspWrapper::manipulateEelVariable: parameter was not applied: '%s'", nativeName);
    env->ReleaseStringUTFChars(name, nativeName);
    return updated;
}

extern "C" JNIEXPORT void JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_freezeLiveprogExecution(JNIEnv *env, jobject obj, jlong self,
                                                                                        jboolean freeze)
{
    DECLARE_DSP_V
    if(LiveProgRuntimeSetEnabled(runtime,0,wrapper->liveprogEnabled && !freeze)==LIVEPROG_RUNTIME_OK)
        wrapper->liveprogFrozen=freeze;
    LOGD("JamesDspWrapper::freezeLiveprogExecution: Liveprog execution has been %s", (freeze ? "frozen" : "resumed"));
}

extern "C" JNIEXPORT jstring JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_eelErrorCodeToString(JNIEnv *env,
                                                                                     jobject obj,
                                                                                     jint error_code)
{
    return env->NewStringUTF(checkErrorCode(error_code));
}

void receiveLiveprogStdOut(const char *buffer, void* userData)
{
    auto* wrapper=static_cast<JamesDspWrapper*>(userData);
    if(wrapper)wrapper->output.tryPush(buffer);
}

// Called by the serialized control worker, never by audio processing. A listener
// can close the engine: own all output bytes and Java references before delivery.
extern "C" JNIEXPORT jlong JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_drainLiveprogOutput(JNIEnv* env,jobject,jlong self)
{
    jobject callback=nullptr;
    jstring message=nullptr;
    jlong dropped=0;
    try {
        DECLARE_WRAPPER(0)
        auto batch=wrapper->output.take();
        dropped=batch.dropped;
        if(!batch.count)return dropped;
        callback=env->NewLocalRef(wrapper->callbackInterface);
        const jmethodID onOutput=wrapper->callbackOnLiveprogOutput;
        wrapperLease.reset();
        if(!callback)return dropped;
        for(size_t i=0;i<batch.count && !env->ExceptionCheck();++i) {
            message=liveprogNewString(env,batch.messages[i].text);
            if(!message) {
                throwLiveprogException(env,"java/lang/IllegalStateException","Invalid UTF-8 in LiveProg output");break;
            }
            env->CallVoidMethod(callback,onOutput,message);
            env->DeleteLocalRef(message);message=nullptr;
        }
    } catch(const std::bad_alloc&) {
        throwLiveprogException(env,"java/lang/OutOfMemoryError","LiveProg output allocation failed");
    } catch(...) {
        throwLiveprogException(env,"java/lang/IllegalStateException","LiveProg output delivery failed");
    }
    if(message)env->DeleteLocalRef(message);
    if(callback)env->DeleteLocalRef(callback);
    return dropped;
}


// JNI candidate operations use session-owned IDs. No Java construction or
// listener invocation occurs while holding session admission or registry leases.
static void throwLiveprogException(JNIEnv* env,const char* klass,const char* message) {
    if(env->ExceptionCheck())return;
    jclass type=env->FindClass(klass);
    if(type){env->ThrowNew(type,message);env->DeleteLocalRef(type);}
}
static LiveProgRuntimeResult discardNativeLiveprogCandidate(jlong self,uint64_t candidate) noexcept {
    try {
        auto wrapper=wrapperRegistry.acquire(static_cast<uint64_t>(self),false);
        if(!wrapper)return LIVEPROG_RUNTIME_INVALID;
        auto preparation=wrapper->session->preparation();
        if(!preparation)return LIVEPROG_RUNTIME_CLOSED;
        return preparation.candidates()->discard(candidate);
    } catch(...) {return LIVEPROG_RUNTIME_FAILED;}
}
class LiveprogLocalRef {
    JNIEnv* env_;jobject value_;
public:
    LiveprogLocalRef(JNIEnv* env,jobject value):env_(env),value_(value){}
    LiveprogLocalRef(const LiveprogLocalRef&)=delete;
    LiveprogLocalRef& operator=(const LiveprogLocalRef&)=delete;
    ~LiveprogLocalRef(){if(value_)env_->DeleteLocalRef(value_);}
    jobject get() const{return value_;}
};
static jobject makeLiveprogPrepared(JNIEnv* env,const LiveprogPreparedCandidate& result) {
    jstring message=liveprogNewString(env,result.diagnostic.message);
    if(!message) {
        throwLiveprogException(env,"java/lang/IllegalStateException","Invalid UTF-8 in native LiveProg diagnostic");
        return nullptr;
    }
    jclass type=env->FindClass("me/timschneeberger/rootlessjamesdsp/interop/liveprog/LiveprogNativePrepared");
    if(!type){env->DeleteLocalRef(message);return nullptr;}
    jmethodID constructor=env->GetMethodID(type,"<init>","(JJIIIIJJLjava/lang/String;)V");
    jobject object=nullptr;
    if(constructor && !env->ExceptionCheck())object=env->NewObject(type,constructor,
        static_cast<jlong>(result.handle),static_cast<jlong>(result.generation),
        static_cast<jint>(result.status),static_cast<jint>(result.diagnostic.loadResult),
        static_cast<jint>(result.diagnostic.kind),static_cast<jint>(result.diagnostic.section),
        static_cast<jlong>(result.diagnostic.sourceLine),static_cast<jlong>(result.diagnostic.sectionLine),message);
    env->DeleteLocalRef(type);env->DeleteLocalRef(message);
    return object;
}
static bool readLiveprogInitialParameters(JNIEnv* env,jobjectArray names,jfloatArray values,
    std::vector<LiveprogInitialParameter>& output) {
    if(!names || !values)return false;
    const jsize count=env->GetArrayLength(names);
    if(env->ExceptionCheck())return false;
    const jsize valueCount=env->GetArrayLength(values);
    if(env->ExceptionCheck() || count<0 || count>LIVEPROG_INITIAL_PARAMETER_MAX || count!=valueCount)return false;
    std::vector<jfloat> scalars(static_cast<size_t>(count));
    if(count)env->GetFloatArrayRegion(values,0,count,scalars.data());
    if(env->ExceptionCheck())return false;
    output.reserve(static_cast<size_t>(count));
    for(jsize index=0;index<count;++index) {
        LiveprogLocalRef key(env,env->GetObjectArrayElement(names,index));
        if(env->ExceptionCheck() || !key.get())return false;
        const auto bytes=static_cast<jbyteArray>(key.get());
        const jsize length=env->GetArrayLength(bytes);
        if(env->ExceptionCheck() || length<1 || length>LIVEPROG_VARIABLE_NAME_MAX)return false;
        std::string name;
        if(liveprogReadSource(env,bytes,name)!=LiveprogTextStatus::Ok)return false;
        output.push_back({std::move(name),scalars[index]});
    }
    return true;
}
static jobject prepareLiveprogCandidate(JNIEnv* env,jlong self,jbyteArray input,
    jobjectArray names,jfloatArray values,bool withInitialParameters) {
    uint64_t unpublished=0;
    try {
        std::string source;
        const auto text=liveprogReadSource(env,input,source);
        if(text==LiveprogTextStatus::JniException)return nullptr;
        std::vector<LiveprogInitialParameter> parameters;
        const bool validParameters=text!=LiveprogTextStatus::Ok || !withInitialParameters ||
            readLiveprogInitialParameters(env,names,values,parameters);
        if(env->ExceptionCheck())return nullptr;
        LiveprogPreparedCandidate result;
        if(text!=LiveprogTextStatus::Ok || !validParameters) {
            result.status=LIVEPROG_RUNTIME_REJECTED;
            result.diagnostic.kind=LIVEPROG_DIAGNOSTIC_INVALID_ARGUMENT;
            result.diagnostic.loadResult=LIVEPROG_LOAD_INVALID_ARGUMENT;
            std::snprintf(result.diagnostic.message,sizeof(result.diagnostic.message),"%s",
                !validParameters?"Invalid initial LiveProg parameters":
                text==LiveprogTextStatus::EmbeddedNul?"Embedded NUL in LiveProg source":
                text==LiveprogTextStatus::NullInput?"Null LiveProg source":"Invalid UTF-8 in LiveProg source");
        } else {
            auto wrapper=wrapperRegistry.acquire(static_cast<uint64_t>(self),false);
            if(wrapper) {
                auto preparation=wrapper->session->preparation();
                if(!preparation)result.status=LIVEPROG_RUNTIME_CLOSED;
                else {
                    StdoutScope stdoutScope(wrapper.get());
                    result=preparation.candidates()->prepare(source,parameters);
                }
            }
        }
        unpublished=result.handle;
        jobject object=makeLiveprogPrepared(env,result);
        if(!object || env->ExceptionCheck()) {
            if(unpublished)discardNativeLiveprogCandidate(self,unpublished);
            if(object)env->DeleteLocalRef(object);
            return nullptr;
        }
        return object;
    } catch(const std::bad_alloc&) {
        if(unpublished)discardNativeLiveprogCandidate(self,unpublished);
        throwLiveprogException(env,"java/lang/OutOfMemoryError","LiveProg preparation allocation failed");
    } catch(...) {
        if(unpublished)discardNativeLiveprogCandidate(self,unpublished);
        throwLiveprogException(env,"java/lang/IllegalStateException","LiveProg preparation failed");
    }
    return nullptr;
}
extern "C" JNIEXPORT jobject JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_prepareLiveprogCandidate(
    JNIEnv* env,jobject,jlong self,jbyteArray source) {
    return prepareLiveprogCandidate(env,self,source,nullptr,nullptr,false);
}
extern "C" JNIEXPORT jobject JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_prepareLiveprogCandidateWithParameters(
    JNIEnv* env,jobject,jlong self,jbyteArray source,jobjectArray names,jfloatArray values) {
    return prepareLiveprogCandidate(env,self,source,names,values,true);
}

extern "C" JNIEXPORT jint JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_publishLiveprogCandidate(
    JNIEnv* env,jobject,jlong self,jlong candidate,jboolean enabled) {
    try {
        DECLARE_WRAPPER(LIVEPROG_RUNTIME_INVALID)
        auto control=wrapper->session->tryControl();
        if(!control)return LIVEPROG_RUNTIME_BUSY;
        auto* runtime=control.runtime();
        LiveProgRuntimeInfo info{};
        auto result=LiveProgRuntimeGetInfo(runtime,&info);
        if(result!=LIVEPROG_RUNTIME_OK)return result;
        // Publication and configured enable each may advance revision. No other
        // session control or host audio can enter between these operations.
        if(info.revision>=UINT64_MAX-1)return LIVEPROG_RUNTIME_REJECTED;
        result=control.candidates()->publish(static_cast<uint64_t>(candidate));
        if(result!=LIVEPROG_RUNTIME_OK)return result;
        result=LiveProgRuntimeSetEnabled(runtime,0,enabled && !wrapper->liveprogFrozen);
        if(result==LIVEPROG_RUNTIME_OK)wrapper->liveprogEnabled=enabled;
        LiveProgRuntimeReclaim(runtime,nullptr);
        return result;
    } catch(const std::bad_alloc&) {
        throwLiveprogException(env,"java/lang/OutOfMemoryError","LiveProg publication allocation failed");
    } catch(...) {
        throwLiveprogException(env,"java/lang/IllegalStateException","LiveProg publication failed");
    }
    return LIVEPROG_RUNTIME_FAILED;
}
extern "C" JNIEXPORT jint JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_discardLiveprogCandidate(
    JNIEnv*,jobject,jlong self,jlong candidate) {
    return discardNativeLiveprogCandidate(self,static_cast<uint64_t>(candidate));
}


struct LiveprogOwnedControl {
    LiveProgRuntimeResult code=LIVEPROG_RUNTIME_INVALID;
    LiveProgParameterResult parameter=LIVEPROG_PARAMETER_REJECTED;
    uint64_t generation=0;
    std::vector<LiveProgVariableSnapshot> variables;
};
static LiveprogOwnedControl executeLiveprogControl(jlong self,int operation,const std::string& name,float value) {
    LiveprogOwnedControl result;
    auto wrapper=wrapperRegistry.acquire(static_cast<uint64_t>(self),false);
    if(!wrapper)return result;
    auto control=wrapper->session->tryControl();
    if(!control){result.code=LIVEPROG_RUNTIME_BUSY;return result;}
    StdoutScope stdoutScope(wrapper.get());
    auto* runtime=control.runtime();
    LiveProgRuntimeInfo info{};
    result.code=LiveProgRuntimeGetInfo(runtime,&info);
    if(result.code!=LIVEPROG_RUNTIME_OK)return result;
    if(info.revision>static_cast<uint64_t>(INT64_MAX) ||
       (operation!=4 && info.revision==static_cast<uint64_t>(INT64_MAX))) {
        result.code=LIVEPROG_RUNTIME_REJECTED;return result;
    }
    result.generation=info.revision;
    switch(operation) {
    case 1: case 2: {
        if(value!=0.f && value!=1.f){result.code=LIVEPROG_RUNTIME_REJECTED;break;}
        const bool enabled=operation==1?value!=0.f:wrapper->liveprogEnabled;
        const bool frozen=operation==2?value!=0.f:wrapper->liveprogFrozen;
        result.code=LiveProgRuntimeSetEnabled(runtime,0,enabled && !frozen);
        if(result.code==LIVEPROG_RUNTIME_OK){wrapper->liveprogEnabled=enabled;wrapper->liveprogFrozen=frozen;}
        break;
    }
    case 3:
        result.code=LiveProgRuntimeSetParameter(runtime,0,name.c_str(),value,&result.parameter);break;
    case 4: {
        size_t count=0;
        result.code=LiveProgRuntimeCopyVariables(runtime,0,nullptr,0,&count);
        if(result.code!=LIVEPROG_RUNTIME_OK)break;
        if(count>static_cast<size_t>(INT32_MAX)){result.code=LIVEPROG_RUNTIME_REJECTED;break;}
        if(count) {
            result.variables.resize(count);
            result.code=LiveProgRuntimeCopyVariables(runtime,0,result.variables.data(),count,&count);
            if(result.code==LIVEPROG_RUNTIME_OK)result.variables.resize(count);
            else result.variables.clear();
        }
        break;
    }
    default:result.code=LIVEPROG_RUNTIME_INVALID;break;
    }
    const auto observed=LiveProgRuntimeGetInfo(runtime,&info);
    if(observed==LIVEPROG_RUNTIME_OK)result.generation=info.revision;
    // Never advertise retryable BUSY after an operation may have committed.
    else if(result.code==LIVEPROG_RUNTIME_OK)result.code=LIVEPROG_RUNTIME_FAILED;
    return result;
}
static jobject makeLiveprogControl(JNIEnv* env,const LiveprogOwnedControl& result) {
    const auto count=static_cast<jsize>(result.variables.size());
    std::vector<jfloat> values;values.reserve(result.variables.size());
    for(const auto& variable:result.variables)values.push_back(variable.value);
    LiveprogLocalRef stringClass(env,env->FindClass("java/lang/String"));
    if(!stringClass.get())return nullptr;
    LiveprogLocalRef names(env,env->NewObjectArray(count,static_cast<jclass>(stringClass.get()),nullptr));
    if(!names.get() || env->ExceptionCheck())return nullptr;
    for(jsize index=0;index<count;++index) {
        LiveprogLocalRef name(env,liveprogNewString(env,result.variables[index].name));
        if(!name.get()) {
            throwLiveprogException(env,"java/lang/IllegalStateException","Invalid UTF-8 variable name");return nullptr;
        }
        env->SetObjectArrayElement(static_cast<jobjectArray>(names.get()),index,name.get());
        if(env->ExceptionCheck())return nullptr;
    }
    LiveprogLocalRef floats(env,env->NewFloatArray(count));
    if(!floats.get() || env->ExceptionCheck())return nullptr;
    if(count)env->SetFloatArrayRegion(static_cast<jfloatArray>(floats.get()),0,count,values.data());
    if(env->ExceptionCheck())return nullptr;
    LiveprogLocalRef type(env,env->FindClass("me/timschneeberger/rootlessjamesdsp/interop/liveprog/LiveprogNativeControl"));
    if(!type.get())return nullptr;
    const auto constructor=env->GetMethodID(static_cast<jclass>(type.get()),"<init>","(IIJ[Ljava/lang/String;[F)V");
    if(!constructor || env->ExceptionCheck())return nullptr;
    jobject object=env->NewObject(static_cast<jclass>(type.get()),constructor,
        static_cast<jint>(result.code),static_cast<jint>(result.parameter),static_cast<jlong>(result.generation),
        static_cast<jobjectArray>(names.get()),static_cast<jfloatArray>(floats.get()));
    if(env->ExceptionCheck()) {if(object)env->DeleteLocalRef(object);return nullptr;}
    return object;
}
extern "C" JNIEXPORT jobject JNICALL
Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_liveprogControl(
    JNIEnv* env,jobject,jlong self,jint operation,jbyteArray input,jfloat value) {
    try {
        std::string name;
        LiveprogOwnedControl result;
        if(operation==3) {
            const auto text=liveprogReadSource(env,input,name);
            if(text==LiveprogTextStatus::JniException)return nullptr;
            if(text!=LiveprogTextStatus::Ok){result.code=LIVEPROG_RUNTIME_REJECTED;return makeLiveprogControl(env,result);}
        }
        result=executeLiveprogControl(self,operation,name,value);
        // All native admission/control/registry scopes ended before Java construction.
        return makeLiveprogControl(env,result);
    } catch(const std::bad_alloc&) {
        throwLiveprogException(env,"java/lang/OutOfMemoryError","LiveProg control allocation failed");
    } catch(...) {
        throwLiveprogException(env,"java/lang/IllegalStateException","LiveProg control failed");
    }
    return nullptr;
}

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *)
{
    javaVm = vm;
#ifndef NO_CRASHLYTICS
    firebase::crashlytics::Initialize();
#endif
    LOGD("JNI_OnLoad called")
    return JNI_VERSION_1_6;
}
