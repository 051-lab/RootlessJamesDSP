#include "LiveprogOutput.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <thread>
#define CHECK(x) do{if(!(x)){std::fprintf(stderr,"FAIL %d: %s\n",__LINE__,#x);std::abort();}}while(0)
int main(){
    LiveprogOutput first,second;
    CHECK(first.tryPush("one"));CHECK(second.tryPush("two"));
    auto a=first.take();auto b=second.take();
    CHECK(a.count==1 && !std::strcmp(a.messages[0].text,"one"));
    CHECK(b.count==1 && !std::strcmp(b.messages[0].text,"two"));
    CHECK(first.take().count==0);
    for(size_t i=0;i<LiveprogOutput::capacity;++i)CHECK(first.tryPush("full"));
    CHECK(!first.tryPush("overflow"));
    a=first.take();CHECK(a.count==LiveprogOutput::capacity && a.dropped==1);
    CHECK(!first.tryPush(std::string(LiveprogOutput::messageBytes,'x').c_str()));
    a=first.take();CHECK(a.count==0 && a.dropped==1);
    std::thread producer([&]{for(int i=0;i<1000;++i)first.tryPush("concurrent");});
    size_t delivered=0,dropped=0;
    for(int i=0;i<1000;++i){a=first.take();delivered+=a.count;dropped+=a.dropped;}
    producer.join();a=first.take();delivered+=a.count;dropped+=a.dropped;
    CHECK(delivered+dropped==1000);
    std::puts("bounded per-engine output, overflow and concurrent accounting PASS");
}
