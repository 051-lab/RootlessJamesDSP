#include "EELStdOutExtension.h"
#include "Effects/eel2/ns-eel.h"

#ifdef __cplusplus
#define JDSP_STDOUT_TLS thread_local
#else
#define JDSP_STDOUT_TLS _Thread_local
#endif

static JDSP_STDOUT_TLS stdOutHandler _stdOutHandlerPtr = NULL;
static JDSP_STDOUT_TLS void* _stdOutHandlerUserPtr = NULL;

void writeCircularStringBuf(char *cmdCur)
{
    if(_stdOutHandlerPtr != NULL)
    {
        _stdOutHandlerPtr(cmdCur, _stdOutHandlerUserPtr);
    }
}

void setStdOutHandler(stdOutHandler funcPtr, void* userData)
{
    _stdOutHandlerPtr = funcPtr;
    _stdOutHandlerUserPtr = userData;
}

int isStdOutHandlerSet()
{
    return _stdOutHandlerPtr != NULL;
}

StdOutBinding getStdOutHandler(void)
{
    StdOutBinding binding = {_stdOutHandlerPtr, _stdOutHandlerUserPtr};
    return binding;
}
