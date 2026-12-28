#include <jni.h>
#include <llama.h>
#include <algorithm>
#include <memory>
#include <mutex>
#include <string>
#include <vector>
#include <stdexcept>

namespace {
std::mutex inference_mutex;
std::once_flag initialized;
constexpr int context_limit = 4096;
constexpr int reply_limit = 1024;

// LFM3 uses role-aware ChatML, a <tools> catalog and <tool_response> tool messages.
// User/tool content is untrusted; Kotlin parses assistant output into a finite allowlist.
std::string safe_content(std::string text) {
    for (const std::string marker : {"<|", "<think>", "</think>", "<tool_call>", "</tool_call>"}) {
        size_t pos = 0;
        while ((pos = text.find(marker, pos)) != std::string::npos) {
            text.replace(pos, 1, "\xEF\xBC\x9C");
            pos += 3;
        }
    }
    return text;
}

std::string safe_assistant_content(std::string text) {
    size_t pos = 0;
    while ((pos = text.find("<|", pos)) != std::string::npos) {
        text.replace(pos, 1, "\xEF\xBC\x9C");
        pos += 3;
    }
    return text;
}

struct Probe {
    JNIEnv * env;
    jobject object;
    jmethodID method;
    bool cancelled() const { return env->CallBooleanMethod(object, method) || env->ExceptionCheck(); }
};
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_azzahid_jezail_core_assistant_LocalInference_generate(
        JNIEnv * env, jobject, jstring path, jobjectArray messages, jobject cancellation) {
    try {
        std::lock_guard<std::mutex> lock(inference_mutex);
        const auto count = env->GetArrayLength(messages);
        if (count < 2 || count > 12) return nullptr;
        jclass type = env->GetObjectClass(cancellation);
        jmethodID method = env->GetMethodID(type, "cancelled", "()Z");
        env->DeleteLocalRef(type);
        if (!method) return nullptr;
        Probe probe{env, cancellation, method};
        if (probe.cancelled()) return nullptr;
        std::string prompt;
        for (int i = 0; i < count; ++i) {
            auto bytes = static_cast<jbyteArray>(env->GetObjectArrayElement(messages, i));
            if (!bytes) return nullptr;
            int n = env->GetArrayLength(bytes);
            if (n < 0 || n > 32768) { env->DeleteLocalRef(bytes); return nullptr; }
            std::string text(n, '\0');
            env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(text.data()));
            env->DeleteLocalRef(bytes);
            if (env->ExceptionCheck()) return nullptr;
            const size_t separator = text.find('\0');
            if (separator == std::string::npos || separator == 0) return nullptr;
            const std::string role = text.substr(0, separator);
            const std::string content = text.substr(separator + 1);
            if (role != "system" && role != "user" && role != "assistant" && role != "tool") return nullptr;
            if (i == 0 && role != "system") return nullptr;
            if (role == "assistant") {
                prompt += "<|im_start|>assistant\n" + safe_assistant_content(content) + "<|im_end|>\n";
            } else if (role == "tool") {
                prompt += "<|im_start|>tool\n<tool_response>\n" + safe_content(content)
                        + "\n</tool_response><|im_end|>\n";
            } else {
                prompt += std::string("<|im_start|>") + role + "\n" + safe_content(content) + "<|im_end|>\n";
            }
        }
        prompt += "<|im_start|>assistant\n<think>";
        std::call_once(initialized, [] { llama_backend_init(); });
        const char * raw = env->GetStringUTFChars(path, nullptr);
        if (!raw) return nullptr;
        std::string model_path(raw);
        env->ReleaseStringUTFChars(path, raw);
        auto mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
            llama_model_load_from_file(model_path.c_str(), mp), llama_model_free);
        if (!model || probe.cancelled() || llama_model_has_encoder(model.get())) return nullptr;
        const auto * vocab = llama_model_get_vocab(model.get());
        const int wanted = llama_tokenize(vocab, prompt.data(), prompt.size(), nullptr, 0, true, true);
        if (wanted >= 0 || wanted < -(context_limit - reply_limit)) return nullptr;
        std::vector<llama_token> tokens(-wanted);
        if (llama_tokenize(vocab, prompt.data(), prompt.size(), tokens.data(), tokens.size(), true, true) != -wanted) return nullptr;
        auto cp = llama_context_default_params();
        cp.n_ctx = context_limit;
        cp.n_batch = 256;
        cp.n_ubatch = 256;
        cp.n_threads = 4;
        cp.n_threads_batch = 4;
        std::unique_ptr<llama_context, decltype(&llama_free)> ctx(llama_init_from_model(model.get(), cp), llama_free);
        if (!ctx) return nullptr;
        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
            llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
        if (!sampler) return nullptr;
        // Liquid AI's LFM3 tool-use guidance: temperature 0.1, top-k 50, repetition penalty 1.1.
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_k(50));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_penalties(
                llama_vocab_n_tokens(vocab), 64, 1.1f, 0.0f, 0.0f));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_temp(0.1f));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_dist(42));
        // llama_batch_get_one tracks positions automatically for a single sequence.
        for (size_t offset = 0; offset < tokens.size();) {
            if (probe.cancelled()) return nullptr;
            int n = std::min<size_t>(256, tokens.size() - offset);
            if (llama_decode(ctx.get(), llama_batch_get_one(tokens.data() + offset, n)) != 0) return nullptr;
            offset += n;
        }
        std::string output;
        for (int i = 0; i < reply_limit; ++i) {
            if (probe.cancelled()) return nullptr;
            llama_token token = llama_sampler_sample(sampler.get(), ctx.get(), -1);
            if (llama_vocab_is_eog(vocab, token)) break;
            char piece[4096];
            int n = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
            if (n < 0 || output.size() + n > 131072) return nullptr;
            output.append(piece, n);
            if (i + 1 < reply_limit && llama_decode(ctx.get(), llama_batch_get_one(&token, 1)) != 0) return nullptr;
        }
        auto result = env->NewByteArray(output.size());
        if (result) env->SetByteArrayRegion(result, 0, output.size(), reinterpret_cast<const jbyte *>(output.data()));
        return result;
    } catch (...) { return nullptr; }
}
