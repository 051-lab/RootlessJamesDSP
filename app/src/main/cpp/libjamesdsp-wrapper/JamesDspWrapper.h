#ifndef DSPHOST_H
#define DSPHOST_H

#include <jni.h>
#include "LiveprogOutput.h"
#include "AndroidDspSession.h"

typedef struct
{
    std::unique_ptr<AndroidDspSession> session;
    bool liveprogEnabled=false;
    bool liveprogFrozen=false;
    LiveprogOutput output;
    jobject callbackInterface;
    jmethodID callbackOnLiveprogOutput;
    jmethodID callbackOnLiveprogExec;
    jmethodID callbackOnLiveprogResult;
    jmethodID callbackOnVdcParseError;
} JamesDspWrapper;

/* C interop function */
static void receiveLiveprogStdOut(const char* buffer, void* userData);

#endif // DSPHOST_H
