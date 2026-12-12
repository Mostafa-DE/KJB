// Red stub (S1): every call fails, so the host tests fail on their assertions.
#include <jni.h>

extern "C" {

JNIEXPORT jlong JNICALL Java_app_lyrify_llama_Nuqta_nativeCreate(JNIEnv *, jclass) { return 0; }

JNIEXPORT jboolean JNICALL Java_app_lyrify_llama_Nuqta_nativeLoad(JNIEnv *, jclass, jlong, jstring, jstring, jint) { return JNI_FALSE; }

JNIEXPORT void JNICALL Java_app_lyrify_llama_Nuqta_nativeStop(JNIEnv *, jclass, jlong) {}

JNIEXPORT jlong JNICALL Java_app_lyrify_llama_Nuqta_nativeProgress(JNIEnv *, jclass, jlong) { return 0; }

JNIEXPORT jboolean JNICALL Java_app_lyrify_llama_Nuqta_nativeLoading(JNIEnv *, jclass, jlong) { return JNI_FALSE; }

JNIEXPORT void JNICALL Java_app_lyrify_llama_Nuqta_nativeFree(JNIEnv *, jclass, jlong) {}

JNIEXPORT jstring JNICALL Java_app_lyrify_llama_Nuqta_nativeLastError(JNIEnv * env, jclass) { return env->NewStringUTF(""); }

JNIEXPORT jlongArray JNICALL Java_app_lyrify_llama_Nuqta_nativeCounts(JNIEnv * env, jclass, jlong) { return env->NewLongArray(5); }

}
