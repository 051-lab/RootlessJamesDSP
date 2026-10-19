#ifndef JDSP_LIVEPROG_JNI_H
#define JDSP_LIVEPROG_JNI_H
#include <jni.h>
#include <string>
#include <string_view>

enum class LiveprogTextStatus { Ok, NullInput, EmbeddedNul, InvalidUtf8, JniException };
// Owns exact standard UTF-8 bytes; never pins a Java array across compilation.
// Failure clears output and preserves pending Java exceptions. These helpers
// may allocate: the enclosing JNI entrypoint must translate C++ exceptions.
LiveprogTextStatus liveprogReadSource(JNIEnv*, jbyteArray, std::string& output);
// Standard UTF-8 to actual UTF-16 (including surrogate pairs), not JNI modified
// UTF-8. Returns null on invalid text or an existing/new Java exception.
jstring liveprogNewString(JNIEnv*, std::string_view);
#endif
