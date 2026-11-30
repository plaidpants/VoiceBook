#include "llm_core.h"

#include "llama.h"

#include <mutex>
#include <vector>

static std::once_flag g_backend_once;

LlmModel * llm_load(const std::string & path, int threads, int n_ctx, std::string & err) {
    std::call_once(g_backend_once, [] { llama_backend_init(); });
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;                      // CPU only
    llama_model * model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) { err = "could not load the model file"; return nullptr; }
    auto * m = new LlmModel();
    m->model = model;
    m->threads = threads > 0 ? threads : 4;
    m->n_ctx = n_ctx > 0 ? n_ctx : 4096;
    return m;
}

std::string llm_generate(LlmModel * m, const std::string & prompt, int max_tokens, float temperature,
                         const std::atomic<bool> * cancel, std::string & err) {
    if (!m || !m->model) { err = "model not loaded"; return ""; }
    const llama_vocab * vocab = llama_model_get_vocab(m->model);

    // tokenize (special tokens such as <|im_start|> are written as text in the prompt)
    int n = -llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), nullptr, 0, true, true);
    if (n <= 0) { err = "could not tokenize the prompt"; return ""; }
    std::vector<llama_token> tokens(n);
    if (llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), tokens.data(), n, true, true) < 0) {
        err = "could not tokenize the prompt"; return "";
    }
    if (n + max_tokens > m->n_ctx) { err = "prompt too long"; return ""; }

    // a fresh context per call: calls are independent and short
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) m->n_ctx;
    cp.n_batch = (uint32_t) m->n_ctx;
    cp.n_threads = m->threads;
    cp.n_threads_batch = m->threads;
    cp.no_perf = true;
    llama_context * ctx = llama_init_from_model(m->model, cp);
    if (!ctx) { err = "could not create a context"; return ""; }

    llama_sampler * smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(20));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(1234));
    }

    llama_batch_ext * batch = llama_batch_ext_init(ctx);
    auto fill = [&](const llama_token * toks, int count, llama_pos pos0) {
        llama_batch_ext_clear(batch);
        for (int i = 0; i < count; ++i) {
            const int32_t idx = llama_batch_ext_add_token(batch, 0, toks[i]);
            const llama_pos pos = pos0 + i;
            llama_batch_ext_set_pos(batch, idx, &pos);
        }
        llama_batch_ext_set_output_logits(batch, count - 1, true);
    };

    std::string out;
    fill(tokens.data(), n, 0);
    llama_pos pos = n;
    for (int i = 0; i < max_tokens; ++i) {
        if (cancel && cancel->load()) { err = "cancelled"; break; }
        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) { err = "decode failed"; break; }
        llama_token id = llama_sampler_sample(smpl, ctx, -1);
        if (llama_vocab_is_eog(vocab, id)) break;
        char buf[256];
        int len = llama_token_to_piece(vocab, id, buf, sizeof(buf), 0, true);
        if (len > 0) out.append(buf, len);
        fill(&id, 1, pos);
        pos += 1;
    }

    llama_batch_ext_free(batch);
    llama_sampler_free(smpl);
    llama_free(ctx);
    return out;
}

void llm_free(LlmModel * m) {
    if (!m) return;
    if (m->model) llama_model_free(m->model);
    delete m;
}
