#include "LiveprogJni.h"
#include <cstdint>
#include <limits>
#include <vector>
#include <utility>
namespace {
LiveprogTextStatus decode(std::string_view text, std::vector<jchar>* utf16, bool source) {
    for(size_t i=0;i<text.size();) {
        const auto lead=static_cast<unsigned char>(text[i]);
        uint32_t code=0,minimum=0;
        size_t width=0;
        if(lead<=0x7f){code=lead;width=1;}
        else if(lead>=0xc2 && lead<=0xdf){code=lead&0x1f;width=2;minimum=0x80;}
        else if(lead>=0xe0 && lead<=0xef){code=lead&0x0f;width=3;minimum=0x800;}
        else if(lead>=0xf0 && lead<=0xf4){code=lead&0x07;width=4;minimum=0x10000;}
        else return LiveprogTextStatus::InvalidUtf8;
        if(width>text.size()-i)return LiveprogTextStatus::InvalidUtf8;
        for(size_t j=1;j<width;++j) {
            const auto continuation=static_cast<unsigned char>(text[i+j]);
            if((continuation&0xc0)!=0x80)return LiveprogTextStatus::InvalidUtf8;
            code=(code<<6)|(continuation&0x3f);
        }
        if(code<minimum || code>0x10ffff || (code>=0xd800 && code<=0xdfff))
            return LiveprogTextStatus::InvalidUtf8;
        if(source && code==0)return LiveprogTextStatus::EmbeddedNul;
        if(utf16) {
            if(code<=0xffff)utf16->push_back(static_cast<jchar>(code));
            else {
                code-=0x10000;
                utf16->push_back(static_cast<jchar>(0xd800|(code>>10)));
                utf16->push_back(static_cast<jchar>(0xdc00|(code&0x3ff)));
            }
        }
        i+=width;
    }
    return LiveprogTextStatus::Ok;
}
}
LiveprogTextStatus liveprogReadSource(JNIEnv* env,jbyteArray source,std::string& output) {
    output.clear();
    if(env->ExceptionCheck())return LiveprogTextStatus::JniException;
    if(!source)return LiveprogTextStatus::NullInput;
    const jsize size=env->GetArrayLength(source);
    if(env->ExceptionCheck() || size<0)return LiveprogTextStatus::JniException;
    std::string owned(static_cast<size_t>(size),'\0');
    if(size)env->GetByteArrayRegion(source,0,size,reinterpret_cast<jbyte*>(owned.data()));
    if(env->ExceptionCheck())return LiveprogTextStatus::JniException;
    const auto status=decode(owned,nullptr,true);
    if(status==LiveprogTextStatus::Ok)output=std::move(owned);
    return status;
}
jstring liveprogNewString(JNIEnv* env,std::string_view text) {
    if(env->ExceptionCheck() || text.size()>static_cast<size_t>(std::numeric_limits<jsize>::max()))return nullptr;
    std::vector<jchar> utf16;
    if(decode(text,&utf16,false)!=LiveprogTextStatus::Ok)return nullptr;
    static constexpr jchar empty=0;
    return env->NewString(utf16.empty()?&empty:utf16.data(),static_cast<jsize>(utf16.size()));
}
