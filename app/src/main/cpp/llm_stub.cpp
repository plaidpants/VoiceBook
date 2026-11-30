// 32-bit ARM: llama.cpp isn't built for this ABI, so the scene reader reports itself unavailable.
#include <jni.h>
extern "C" {
JNIEXPORT jboolean JNICALL Java_com_voicebook_reader_tts_LlamaEngine_nativeAvailable(JNIEnv *, jclass) { return JNI_FALSE; }
JNIEXPORT jlong JNICALL Java_com_voicebook_reader_tts_LlamaEngine_nativeLoad(JNIEnv *, jclass, jstring, jint, jint) { return 0; }
JNIEXPORT jstring JNICALL Java_com_voicebook_reader_tts_LlamaEngine_nativeLoadError(JNIEnv * env, jclass) { return env->NewStringUTF("not supported on this device (32-bit)"); }
JNIEXPORT jstring JNICALL Java_com_voicebook_reader_tts_LlamaEngine_nativeGenerate(JNIEnv *, jclass, jlong, jstring, jint, jfloat) { return nullptr; }
JNIEXPORT jstring JNICALL Java_com_voicebook_reader_tts_LlamaEngine_nativeLastError(JNIEnv * env, jclass, jlong) { return env->NewStringUTF("not supported"); }
JNIEXPORT void JNICALL Java_com_voicebook_reader_tts_LlamaEngine_nativeCancel(JNIEnv *, jclass, jlong) {}
JNIEXPORT void JNICALL Java_com_voicebook_reader_tts_LlamaEngine_nativeFree(JNIEnv *, jclass, jlong) {}
}
