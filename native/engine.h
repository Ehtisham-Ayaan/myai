#pragma once
#include "chat.h"
#include "llama.h"
#include <atomic>
#include <functional>
#include <string>
#include <vector>

// Runs any chat model that carries its own chat template. Each call gets the whole
// conversation, and only the part the model has not read yet is computed.
class Engine {
public:
    struct Reply {
        std::string content, thoughts, tool_calls, error; // tool_calls is a JSON array, or empty
        bool full = false;                                // the conversation no longer fits
    };
    // kind: 0 = spoken text, 1 = thoughts, 2 = progress only
    using OnText = std::function<void(int kind, const std::string &)>;

    ~Engine();
    std::string load(const std::string & path, int threads, int n_ctx); // empty when it worked
    Reply prime(const std::string & messages, const std::string & tools, bool think);
    Reply chat(const std::string & messages, const std::string & tools, bool think,
               int max_tokens, int max_thoughts, float temp, const OnText & on_text);
    void stop() { cancel = true; }
    void arm() { cancel = false; }
    int used() const { return (int) seen.size(); }
    int limit() const { return ctx ? (int) llama_n_ctx(ctx) : 0; }
    bool can_think() const { return thinks; }
    bool can_use_tools() const { return tools_ok; }
    float speed() const { return tok_s; }
private:
    common_chat_templates_inputs inputs(const std::string & messages, const std::string & tools, bool think, bool reply) const;
    std::vector<llama_token> tokens(const common_chat_prompt & p) const;
    common_chat_session open(common_chat_templates_inputs & in) const;
    bool eval(const llama_token * t, size_t n);
    bool read(const std::vector<llama_token> & want, size_t stable);

    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    common_chat_templates_ptr tmpl;
    std::vector<llama_token> seen;    // what the model's cache holds
    bool rewinds = true;              // false for recurrent models, which can only go back to a saved point
    std::vector<uint8_t> save;
    size_t save_at = 0;
    bool thinks = false, tools_ok = false;
    float tok_s = 0;
    std::atomic<bool> cancel{false};
};
