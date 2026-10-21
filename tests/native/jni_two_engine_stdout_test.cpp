#define main legacyFixtureMain
#include "jni_callback_lifetime_test.cpp"
#undef main
int main(int argc,char** argv) {
    const bool crossRoute=argc==2&&!std::strcmp(argv[1],"--cross-route");
    globals=0;locals=0;runtimeMode=true;
    JNINativeInterface table{};
    table.NewGlobalRef=global;table.GetObjectClass=objectClass;table.GetMethodID=methodId;
    table.DeleteLocalRef=deleteLocal;table.DeleteGlobalRef=deleteGlobal;
    JNIEnv env{&table};
    auto first=Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_alloc(&env,nullptr,reinterpret_cast<jobject>(1));
    auto second=Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_alloc(&env,nullptr,reinterpret_cast<jobject>(2));
    CHECK(first>0&&second>first&&globals==2&&locals==0);
    std::atomic<int> preparedCount{0};
    auto run=[&](jlong identity,const char* name) {
        auto wrapper=wrapperRegistry.acquire(identity,false);CHECK(wrapper);
        auto wrongOwner=crossRoute&&identity==second?wrapperRegistry.acquire(first,false):SessionHandles<JamesDspWrapper>::Lease{};
        {
            StdoutScope outputScope(wrongOwner?wrongOwner.get():wrapper.get());
            const std::string source=std::string("@init\nprintf(\"")+name+"-init\");count=0;\n@sample\ncount==0?printf(\""+name+"-audio\");count+=1;spl0*=.5;spl1*=.5;";
            CHECK(wrapper->session->withControl([&](dspsys* dsp,LiveProgRuntime* runtime) {
                JLimiterSetEnabled(dsp,0);
                LiveProgCandidate* candidate=nullptr;LiveProgDiagnostic diagnostic{};
                CHECK(LiveProgRuntimePrepareWithDiagnostic(runtime,0,source.c_str(),&candidate,&diagnostic)==LIVEPROG_RUNTIME_OK);
                CHECK(LiveProgRuntimePublish(runtime,&candidate)==LIVEPROG_RUNTIME_OK);
                CHECK(LiveProgRuntimeSetEnabled(runtime,0,1)==LIVEPROG_RUNTIME_OK);
            }));
            ++preparedCount;
            const auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(5);
            while(preparedCount.load()!=2){CHECK(std::chrono::steady_clock::now()<deadline);std::this_thread::yield();}
            float input[128],output[130];for(float& sample:input)sample=.5f;output[128]=123;output[129]=456;
            CHECK(wrapper->session->tryProcess(PcmFormat::F32,input,output,64));
            for(size_t i=0;i<128;++i)CHECK(std::fabs(output[i]-.25f)<.00001f);
            CHECK(output[128]==123&&output[129]==456);
        }
        CHECK(!isStdOutHandlerSet());
    };
    std::thread a(run,first,"first"),b(run,second,"second");a.join();b.join();
    {
        auto one=wrapperRegistry.acquire(first,false),two=wrapperRegistry.acquire(second,false);
        auto firstBatch=one->output.take(),secondBatch=two->output.take();
        CHECK(firstBatch.count==2&&secondBatch.count==2);
        CHECK(!std::strcmp(firstBatch.messages[0].text,"first-init")&&!std::strcmp(firstBatch.messages[1].text,"first-audio"));
        CHECK(!std::strcmp(secondBatch.messages[0].text,"second-init")&&!std::strcmp(secondBatch.messages[1].text,"second-audio"));
    }
    Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(&env,nullptr,first);
    CHECK(globals==1&&!wrapperRegistry.acquire(first,false));
    {
        auto surviving=wrapperRegistry.acquire(second,false);CHECK(surviving);
        StdoutScope outputScope(surviving.get());
        CHECK(surviving->session->withControl([](dspsys*,LiveProgRuntime* runtime) {
            LiveProgRuntimeInfo info{};CHECK(LiveProgRuntimeGetInfo(runtime,&info)==LIVEPROG_RUNTIME_OK);
            CHECK(LiveProgRuntimeConfigure(runtime,&info.format,1)==LIVEPROG_RUNTIME_OK);
        }));
        float input[128],output[128];for(float& sample:input)sample=.5f;
        CHECK(surviving->session->tryProcess(PcmFormat::F32,input,output,64));
        for(float sample:output)CHECK(std::fabs(sample-.25f)<.00001f);
        auto batch=surviving->output.take();CHECK(batch.count==2);
        CHECK(!std::strcmp(batch.messages[0].text,"second-init")&&!std::strcmp(batch.messages[1].text,"second-audio"));
    }
    CHECK(!isStdOutHandlerSet());
    Java_me_timschneeberger_rootlessjamesdsp_interop_JamesDspWrapper_free(&env,nullptr,second);
    CHECK(globals==0&&locals==0);
    std::puts("two live JNI engines: concurrent init/audio stdout, measured gain, TLS restore and survivor refresh PASS");
}
