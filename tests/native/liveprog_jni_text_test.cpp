#include "LiveprogJni.h"
#include <jni.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#define CHECK(x) do {if(!(x)){std::fprintf(stderr,"FAIL %d: %s\n",__LINE__,#x);std::abort();}}while(0)
namespace {
struct Bytes {std::vector<jbyte> value;};
std::u16string received;
int regionCalls=0,stringCalls=0,token=0;
bool pending=false,failRegion=false;
jsize length(JNIEnv*,jarray value){return static_cast<jsize>(reinterpret_cast<Bytes*>(value)->value.size());}
void region(JNIEnv*,jbyteArray value,jsize start,jsize count,jbyte* out) {
    ++regionCalls;
    if(failRegion){pending=true;return;}
    auto& bytes=reinterpret_cast<Bytes*>(value)->value;
    CHECK(start==0 && static_cast<size_t>(count)==bytes.size());
    std::memcpy(out,bytes.data(),static_cast<size_t>(count));
}
jboolean exception(JNIEnv*){return pending?JNI_TRUE:JNI_FALSE;}
jstring newString(JNIEnv*,const jchar* text,jsize size) {
    ++stringCalls;received.clear();
    for(jsize i=0;i<size;++i)received.push_back(static_cast<char16_t>(text[i]));
    return reinterpret_cast<jstring>(&token);
}
LiveprogTextStatus read(JNIEnv* env,const std::string& text,std::string& output) {
    Bytes bytes;bytes.value.assign(text.begin(),text.end());
    return liveprogReadSource(env,reinterpret_cast<jbyteArray>(&bytes),output);
}
}
int main() {
    JNINativeInterface table{};
    table.GetArrayLength=length;table.GetByteArrayRegion=region;
    table.ExceptionCheck=exception;table.NewString=newString;
    JNIEnv env{&table};
    std::string output="previous";
    CHECK(liveprogReadSource(&env,nullptr,output)==LiveprogTextStatus::NullInput);
    CHECK(output.empty());
    const std::string exact="@init\r\n// \xf0\x9f\x98\x80\n@sample\nspl0=.5;\n";
    Bytes bytes;bytes.value.assign(exact.begin(),exact.end());
    CHECK(liveprogReadSource(&env,reinterpret_cast<jbyteArray>(&bytes),output)==LiveprogTextStatus::Ok);
    bytes.value.assign(bytes.value.size(),0);
    CHECK(output==exact);
    CHECK(read(&env,"",output)==LiveprogTextStatus::Ok && output.empty());
    CHECK(read(&env,std::string("a\0b",3),output)==LiveprogTextStatus::EmbeddedNul && output.empty());
    for(const auto& invalid:std::vector<std::string>{
        "\x80","\xc0\x80","\xc1\xbf","\xc2","\xc2\xff","\xe2\x82",
        "\xe0\x80\xaf","\xed\xa0\x80","\xed\xbf\xbf","\xf0\x80\x80\xaf",
        "\xf0\x9f\x92","\xf4\x90\x80\x80","\xf5\x80\x80\x80","\xff"
    }) {
        output="previous";
        CHECK(read(&env,invalid,output)==LiveprogTextStatus::InvalidUtf8 && output.empty());
        const int before=stringCalls;
        CHECK(!liveprogNewString(&env,invalid));CHECK(stringCalls==before);
    }
    const std::string boundaries="\x7f\xc2\x80\xdf\xbf\xe0\xa0\x80\xed\x9f\xbf\xee\x80\x80\xef\xbf\xbf\xf0\x90\x80\x80\xf4\x8f\xbf\xbf";
    CHECK(read(&env,boundaries,output)==LiveprogTextStatus::Ok && output==boundaries);
    CHECK(liveprogNewString(&env,"A\xc3\xa9\xf0\x9f\x98\x80"));
    CHECK(received==u"A\u00e9\U0001f600");
    CHECK(liveprogNewString(&env,boundaries));
    CHECK(received==u"\x7f\u0080\u07ff\u0800\ud7ff\ue000\uffff\U00010000\U0010ffff");
    CHECK(liveprogNewString(&env,std::string("a\0b",3)));
    CHECK(received==std::u16string(u"a\0b",3));
    pending=true;const int before=regionCalls;
    CHECK(read(&env,exact,output)==LiveprogTextStatus::JniException && output.empty());
    CHECK(regionCalls==before);
    pending=false;failRegion=true;
    CHECK(read(&env,exact,output)==LiveprogTextStatus::JniException && output.empty());
    CHECK(pending);pending=false;
    std::puts("JNI owned exact bytes, strict UTF-8/NUL and UTF-16 Unicode conversion PASS");
}
