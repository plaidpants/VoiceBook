// Small wrapper around llama.cpp for VoiceBook's "scene reader": load a GGUF model once, then run
// short one-shot completions (a prompt in, a few dozen tokens out). Plain C++ so it can be tested
// off-device; llm_jni.cpp exposes it to Kotlin.
#pragma once
#include <atomic>
#include <string>

struct llama_model;

struct LlmModel {
    llama_model * model = nullptr;
    int threads = 4;
    int n_ctx = 4096;
};

// Returns nullptr on failure (err says why).
LlmModel * llm_load(const std::string & path, int threads, int n_ctx, std::string & err);

// Completes [prompt] (already formatted with the model's chat template, special tokens as text).
// Greedy-ish sampling (low temperature), stops at end-of-generation or [max_tokens].
// [cancel] is checked between tokens. On failure returns "" and sets err.
std::string llm_generate(LlmModel * m, const std::string & prompt, int max_tokens, float temperature,
                         const std::atomic<bool> * cancel, std::string & err);

void llm_free(LlmModel * m);
