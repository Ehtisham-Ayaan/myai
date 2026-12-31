// Host check of the engine the app uses: pettest model.gguf system.txt turns.txt [think 0/1] [ctx] [threads]
#include "engine.h"
#include "ggml-backend.h"
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <sstream>
static std::string file(const char * p) { std::ifstream f(p); std::stringstream s; s << f.rdbuf(); return s.str(); }
static const char * TOOLS = R"([{"type":"function","function":{"name":"web_search","description":"Search the internet for news, current facts, prices, weather, or anything you are not sure about.","parameters":{"type":"object","properties":{"query":{"type":"string","description":"What to search for"}},"required":["query"]}}}])";
int main(int c, char ** v) {
    setvbuf(stdout, nullptr, _IONBF, 0);
    llama_log_set([](ggml_log_level l, const char * t, void *) { if (l == GGML_LOG_LEVEL_ERROR) fputs(t, stderr); }, nullptr);
    ggml_backend_load_all();
    bool think = c > 4 && atoi(v[4]);
    Engine e;
    auto err = e.load(v[1], c > 6 ? atoi(v[6]) : 4, c > 5 ? atoi(v[5]) : 4096);
    if (!err.empty()) return printf("load failed: %s\n", err.c_str()), 1;
    std::string tools = e.can_use_tools() ? TOOLS : "";
    common_json msgs = common_json::array();
    msgs.push_back({{"role", "system"}, {"content", file(v[2])}});
    auto p = e.prime(msgs.dump(), tools, think);
    printf("thinks %d tools %d primed %d/%d %s\n", e.can_think(), e.can_use_tools(), e.used(), e.limit(), p.error.c_str());
    std::ifstream f(v[3]);
    for (std::string l; std::getline(f, l);) {
        bool cut = l.rfind("CUT ", 0) == 0;
        if (cut) l = l.substr(4);
        msgs.push_back({{"role", "user"}, {"content", l}});
        size_t base = msgs.size();
        printf("> %s\n", l.c_str());
        for (int round = 0; round < 2; round++) {
            auto t0 = std::chrono::steady_clock::now();
            float first = 0; int n = 0;
            std::string streamed;
            e.arm();
            auto r = e.chat(msgs.dump(), tools, think, 200, 250, 0.9f, [&](int k, const std::string & s) {
                if (k == 2) return;
                if (!first) first = std::chrono::duration<float>(std::chrono::steady_clock::now() - t0).count();
                if (k == 0) streamed += s;
                if (cut && ++n == 5) e.stop();
            });
            if (!r.thoughts.empty()) printf("  (thinks: %s)\n", r.thoughts.c_str());
            printf("  %s%s%s\n  [first %.2fs, %.1f tok/s, used %d/%d%s]\n", r.content.c_str(), r.error.empty() ? "" : " ERROR ", r.error.c_str(),
                   first, e.speed(), e.used(), e.limit(), streamed == r.content ? "" : ", STREAM DIFFERS");
            if (r.tool_calls.empty() || round == 1) { 
                while (msgs.size() > base) msgs.erase(msgs.size() - 1);
                msgs.push_back({{"role", "assistant"}, {"content", r.content}}); break; }
            printf("  CALLS %s\n", r.tool_calls.c_str());
            auto calls = common_json::parse(r.tool_calls);
            msgs.push_back({{"role", "assistant"}, {"content", r.content}, {"tool_calls", calls}});
            msgs.push_back({{"role", "tool"}, {"name", "web_search"}, {"tool_call_id", calls[0]["id"]}, {"content", "1. Lahore weather: 14 degrees C, dense fog this morning, clearing by noon. Source: weather site\n2. Smog alert in Punjab lifted on 27 December 2026."}});
        }
    }
}
