#include "engine.h"
#include "common.h"
#include "sampling.h"
#include <algorithm>
#include <chrono>

static const int BATCH = 256;

Engine::~Engine() {
    if (ctx) llama_free(ctx);
    if (model) llama_model_free(model);
}

std::string Engine::load(const std::string & path, int threads, int n_ctx) {
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) return "This model file can't be opened by the app.";
    vocab = llama_model_get_vocab(model);
    if (!llama_model_has_decoder(model) || llama_vocab_type(vocab) == LLAMA_VOCAB_TYPE_NONE)
        return "This isn't a chat model.";
    if (!llama_model_chat_template(model, nullptr)) return "This model has no chat format, so it can't hold a conversation.";
    auto cp = llama_context_default_params();
    cp.n_ctx = std::min(n_ctx, std::max(512, llama_model_n_ctx_train(model)));
    cp.n_batch = BATCH;
    cp.n_ubatch = BATCH;
    cp.n_threads = threads;
    cp.n_threads_batch = threads;
    cp.swa_full = true; // lets us step back past a reply without rereading everything
    ctx = llama_init_from_model(model, cp);
    if (!ctx) return "There isn't enough free memory for this model.";
    rewinds = !llama_model_is_recurrent(model) && !llama_model_is_hybrid(model);
    try {
        tmpl = common_chat_templates_init(model, "");
        thinks = common_chat_templates_support_enable_thinking(tmpl.get());
        auto caps = common_chat_templates_get_caps(tmpl.get());
        tools_ok = caps.contains("supports_tool_calls") && caps["supports_tool_calls"].get<bool>();
    } catch (const std::exception & e) { return std::string("This model's chat format isn't supported: ") + e.what(); }
    return "";
}

common_chat_templates_inputs Engine::inputs(const std::string & messages, const std::string & tools, bool think, bool reply) const {
    common_chat_templates_inputs in;
    in.messages = common_chat_msgs_parse_oaicompat(common_json::parse(messages));
    if (!tools.empty()) in.tools = common_chat_tools_parse_oaicompat(common_json::parse(tools));
    in.add_generation_prompt = reply;
    in.enable_thinking = think;
    in.reasoning_format = COMMON_REASONING_FORMAT_DEEPSEEK;
    return in;
}

common_chat_session Engine::open(common_chat_templates_inputs & in) const {
    try {
        return common_chat_session(tmpl.get(), vocab, in);
    } catch (const std::exception &) {
        // Some models know no system role: say it at the start of the first message instead.
        if (in.messages.size() < 2 || in.messages[0].role != "system" || in.messages[1].role != "user") throw;
        in.messages[1].content = in.messages[0].content + "\n\n" + in.messages[1].content;
        in.messages.erase(in.messages.begin());
        return common_chat_session(tmpl.get(), vocab, in);
    }
}

std::vector<llama_token> Engine::tokens(const common_chat_prompt & p) const {
    std::vector<llama_token> out;
    if (llama_vocab_get_add_bos(vocab)) out.push_back(llama_vocab_bos(vocab));
    for (const auto & part : p.parts) { // people's words and web pages are never read as control tokens
        auto t = common_tokenize(vocab, part.text, false, !part.is_input());
        out.insert(out.end(), t.begin(), t.end());
    }
    return out;
}

bool Engine::eval(const llama_token * t, size_t n) {
    for (size_t i = 0; i < n; i += BATCH) {
        int k = (int) std::min<size_t>(BATCH, n - i);
        if (llama_decode(ctx, llama_batch_get_one(const_cast<llama_token *>(t + i), k)) != 0) {
            llama_memory_clear(llama_get_memory(ctx), true);
            seen.clear(); save.clear();
            return false;
        }
        seen.insert(seen.end(), t + i, t + i + k);
    }
    return true;
}

// Brings the cache in line with `want`. `stable` is how much of it will still be true next time.
bool Engine::read(const std::vector<llama_token> & want, size_t stable) {
    size_t same = 0;
    while (same < seen.size() && same < want.size() && seen[same] == want[same]) same++;
    if (same == want.size() && same > 0) same--; // the last token must run again to give an answer
    auto * mem = llama_get_memory(ctx);
    if (same < seen.size()) {
        if (rewinds && llama_memory_seq_rm(mem, 0, (llama_pos) same, -1)) {
            seen.resize(same);
        } else if (!save.empty() && save_at <= same && save_at <= seen.size() &&
                   llama_state_seq_set_data_ext(ctx, save.data(), save.size(), 0, 0) == save.size()) {
            seen.resize(save_at);
        } else {
            llama_memory_clear(mem, true);
            seen.clear();
        }
    }
    if (!rewinds) {
        size_t to = std::min(stable, want.size() - 1);
        if (to > seen.size() && !eval(want.data() + seen.size(), to - seen.size())) return false;
        if (to == seen.size() && to != save_at) {
            save.resize(llama_state_seq_get_size_ext(ctx, 0, 0));
            save.resize(llama_state_seq_get_data_ext(ctx, save.data(), save.size(), 0, 0));
            save_at = to;
        }
    }
    return eval(want.data() + seen.size(), want.size() - seen.size());
}

// Reads everything up to where the next message will start, so the first answer comes quickly.
Engine::Reply Engine::prime(const std::string & messages, const std::string & tools, bool think) {
    Reply r;
    try {
        auto with = [&](const char * next) {
            auto in = inputs(messages, tools, think, true);
            common_chat_msg m;
            m.role = "user"; m.content = next;
            in.messages.push_back(m);
            return tokens(open(in).prompt());
        };
        auto a = with("Hi"), b = with("So");
        size_t same = 0;
        while (same < a.size() && same < b.size() && a[same] == b[same]) same++;
        a.resize(same);
        if (a.size() + 256 > llama_n_ctx(ctx)) r.full = true;
        else if (!a.empty() && !read(a, a.size())) r.error = "The model stopped working.";
    } catch (const std::exception & e) { r.error = e.what(); }
    return r;
}

static size_t complete_utf8(const std::string & s) {
    size_t i = s.size(), back = 0;
    while (i > 0 && back < 4) {
        unsigned char c = s[--i];
        ++back;
        if ((c & 0xC0) == 0x80) continue;
        size_t need = c < 0x80 ? 1 : (c >> 5) == 6 ? 2 : (c >> 4) == 14 ? 3 : (c >> 3) == 30 ? 4 : 1;
        return back >= need ? s.size() : i;
    }
    return s.size();
}

Engine::Reply Engine::chat(const std::string & messages, const std::string & tools, bool think,
                           int max_tokens, int max_thoughts, float temp, const OnText & on_text) {
    Reply r;
    try {
        auto in = inputs(messages, tools, think, true);
        auto session = open(in);
        auto want = tokens(session.prompt());
        if (want.size() + 128 > llama_n_ctx(ctx)) { r.full = true; return r; }

        in.add_generation_prompt = false;
        auto before = tokens(open(in).prompt());
        size_t stable = 0;
        while (stable < before.size() && stable < want.size() && before[stable] == want[stable]) stable++;
        if (!read(want, stable)) { r.error = "The model stopped working."; return r; }

        common_params_sampling sp;
        sp.temp = temp; sp.top_k = 64; sp.top_p = 0.95f; sp.min_p = 0.05f;
        session.apply_sampling(sp);
        if (!session.thinking_start_tag().empty() && !session.thinking_end_tags().empty()) {
            // A long think would keep the person waiting, so it is brought to a natural close.
            sp.reasoning_budget_tokens = max_thoughts;
            sp.reasoning_budget_start = common_tokenize(vocab, session.thinking_start_tag(), false, true);
            for (const auto & e : session.thinking_end_tags()) sp.reasoning_budget_end.push_back(common_tokenize(vocab, e, false, true));
            sp.reasoning_budget_forced = common_tokenize(vocab, "\nOkay, time to answer.\n" + session.thinking_end_tags()[0], false, true);
        }
        common_sampler_ptr smpl(common_sampler_init(model, sp));
        if (!smpl) { r.error = "The model's sampler could not start."; return r; }

        size_t sent = 0, sent_thoughts = 0;
        auto flush = [&](const common_chat_msg & m) {
            size_t t = complete_utf8(m.reasoning_content), c = complete_utf8(m.content);
            if (t > sent_thoughts) { on_text(1, m.reasoning_content.substr(sent_thoughts, t - sent_thoughts)); sent_thoughts = t; }
            if (c > sent) { on_text(0, m.content.substr(sent, c - sent)); sent = c; }
        };
        auto t0 = std::chrono::steady_clock::now();
        std::string raw;
        int n = 0;
        bool stopped = false;
        while (n < max_tokens + (int) (sent_thoughts ? max_thoughts : 0) && !cancel && seen.size() + 8 < llama_n_ctx(ctx)) {
            llama_token id = common_sampler_sample(smpl.get(), ctx, -1);
            common_sampler_accept(smpl.get(), id, true);
            if (llama_vocab_is_eog(vocab, id)) { stopped = true; break; }
            auto piece = common_token_to_piece(vocab, id, true);
            raw += piece;
            for (const auto & s : session.additional_stops())
                if (!s.empty() && raw.size() >= s.size() && raw.compare(raw.size() - s.size(), s.size(), s) == 0) stopped = true;
            if (stopped) break;
            common_chat_input chunk;
            chunk.append(piece, id);
            flush(session.feed(chunk));
            if (!eval(&id, 1)) { r.error = "The model stopped working."; return r; }
            if (++n % 4 == 0) on_text(2, "");
        }
        float s = std::chrono::duration<float>(std::chrono::steady_clock::now() - t0).count();
        if (n > 3 && s > 0) tok_s = n / s;
        common_chat_msg m = session.msg();
        if (stopped) try { m = session.finish(); } catch (const std::exception &) {}
        flush(m);
        r.content = m.content.substr(0, complete_utf8(m.content));
        r.thoughts = m.reasoning_content.substr(0, complete_utf8(m.reasoning_content));
        if (stopped && !m.tool_calls.empty()) {
            common_json a = common_json::array();
            int k = 0;
            for (const auto & c : m.tool_calls)
                a.push_back({{"type", "function"}, {"id", c.id.empty() ? "call0000" + std::to_string(k++) : c.id},
                             {"function", {{"name", c.name}, {"arguments", c.arguments}}}});
            r.tool_calls = a.dump();
        }
    } catch (const std::exception & e) { r.error = e.what(); }
    return r;
}
