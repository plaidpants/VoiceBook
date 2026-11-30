// JNI bridge for com.voicebook.reader.tts.LlamaEngine (see llm_core.h).
#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <string>

#include "llm_core.h"

namespace {
struct Handle {
    LlmModel * model = nullptr;
    std::atomic<bool> cancel{false};
    std::string last_error;
};
std::string g_load_error;

std::string str(JNIEnv * env, jstring s) {
    const char * c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_voicebook_reader_tts_LlamaEngine_nativeAvailable(JNIEnv *, jclass) { return JNI_TRUE; }

JNIEXPORT jlong JNICALL
Java_com_voicebook_reader_tts_LlamaEngine_nativeLoad(JNIEnv * env, jclass, jstring path, jint threads, jint n_ctx) {
    std::string err;
    LlmModel * m = llm_load(str(env, path), threads, n_ctx, err);
    if (!m) { g_load_error = err; __android_log_print(ANDROID_LOG_WARN, "VoiceBookLlm", "load failed: %s", err.c_str()); return 0; }
    auto * h = new Handle();
    h->model = m;
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT jstring JNICALL
Java_com_voicebook_reader_tts_LlamaEngine_nativeLoadError(JNIEnv * env, jclass) {
    return env->NewStringUTF(g_load_error.c_str());
}

// Returns null on failure (see nativeLastError).
JNIEXPORT jstring JNICALL
Java_com_voicebook_reader_tts_LlamaEngine_nativeGenerate(JNIEnv * env, jclass, jlong handle, jstring prompt, jint max_tokens, jfloat temperature) {
    auto * h = reinterpret_cast<Handle *>(handle);
    if (!h) return nullptr;
    h->cancel = false;
    std::string err;
    std::string out = llm_generate(h->model, str(env, prompt), max_tokens, temperature, &h->cancel, err);
    h->last_error = err;
    if (out.empty() && !err.empty()) return nullptr;
    // the model's text is UTF-8; NewStringUTF wants "modified UTF-8", so go through a byte array
    jbyteArray bytes = env->NewByteArray((jsize) out.size());
    env->SetByteArrayRegion(bytes, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
    jclass string_class = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(string_class, "<init>", "([BLjava/lang/String;)V");
    jstring charset = env->NewStringUTF("UTF-8");
    auto result = (jstring) env->NewObject(string_class, ctor, bytes, charset);
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(charset);
    return result;
}

JNIEXPORT jstring JNICALL
Java_com_voicebook_reader_tts_LlamaEngine_nativeLastError(JNIEnv * env, jclass, jlong handle) {
    auto * h = reinterpret_cast<Handle *>(handle);
    return env->NewStringUTF(h ? h->last_error.c_str() : "");
}

JNIEXPORT void JNICALL
Java_com_voicebook_reader_tts_LlamaEngine_nativeCancel(JNIEnv *, jclass, jlong handle) {
    auto * h = reinterpret_cast<Handle *>(handle);
    if (h) h->cancel = true;
}

JNIEXPORT void JNICALL
Java_com_voicebook_reader_tts_LlamaEngine_nativeFree(JNIEnv *, jclass, jlong handle) {
    auto * h = reinterpret_cast<Handle *>(handle);
    if (!h) return;
    llm_free(h->model);
    delete h;
}

}
