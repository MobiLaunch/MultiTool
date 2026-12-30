#include <jni.h>
#include <stdint.h>
#include "wimlib.h"
JNIEXPORT jstring JNICALL
Java_com_mobilaunch_multitool_image_NativeWimlib_nativeSplit(JNIEnv *env, jobject receiver,
        jstring input_path, jstring first_part_path, jlong part_size_bytes) {
    (void)receiver;
    if (input_path == NULL || first_part_path == NULL || part_size_bytes <= 0)
        return (*env)->NewStringUTF(env, "Invalid WIM split arguments.");
    const char *input = (*env)->GetStringUTFChars(env, input_path, NULL);
    if (input == NULL) return NULL;
    const char *output = (*env)->GetStringUTFChars(env, first_part_path, NULL);
    if (output == NULL) {
        (*env)->ReleaseStringUTFChars(env, input_path, input);
        return NULL;
    }
    int result = wimlib_global_init(0);
    WIMStruct *wim = NULL;
    if (result == 0) result = wimlib_open_wim(input, WIMLIB_OPEN_FLAG_CHECK_INTEGRITY, &wim);
    if (result == 0) result = wimlib_split(wim, output, (uint64_t)part_size_bytes,
                                           WIMLIB_WRITE_FLAG_CHECK_INTEGRITY);
    wimlib_free(wim);
    (*env)->ReleaseStringUTFChars(env, first_part_path, output);
    (*env)->ReleaseStringUTFChars(env, input_path, input);
    if (result == 0) return NULL;
    const wimlib_tchar *message = wimlib_get_error_string(result);
    return (*env)->NewStringUTF(env, message != NULL ? message : "Unknown wimlib error.");
}
