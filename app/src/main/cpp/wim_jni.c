#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include "wimlib.h"

JNIEXPORT jstring JNICALL
Java_com_mobilaunch_multitool_image_NativeWimlib_nativeInspectArchitectures(
        JNIEnv *env, jobject receiver, jstring input_path) {
    (void)receiver;
    if (input_path == NULL) return (*env)->NewStringUTF(env, "ERROR:Invalid WIM path.");
    const char *input = (*env)->GetStringUTFChars(env, input_path, NULL);
    if (input == NULL) return NULL;

    int result = wimlib_global_init(0);
    WIMStruct *wim = NULL;
    struct wimlib_wim_info info = {0};
    if (result == 0) result = wimlib_open_wim(input, WIMLIB_OPEN_FLAG_CHECK_INTEGRITY, &wim);
    if (result == 0) result = wimlib_get_wim_info(wim, &info);

    char output[8192];
    size_t used = 0;
    if (result == 0 && info.image_count > 0 && info.image_count <= 1024) {
        int written = snprintf(output, sizeof(output), "%u", info.image_count);
        if (written < 0 || (size_t)written >= sizeof(output)) result = -1;
        else used = (size_t)written;
        for (uint32_t index = 1; result == 0 && index <= info.image_count; index++) {
            const wimlib_tchar *arch = wimlib_get_image_property(wim, (int)index, "WINDOWS/ARCH");
            const char *value = arch != NULL ? arch : "?";
            size_t remaining = sizeof(output) - used;
            written = snprintf(output + used, remaining, "|%s", value);
            if (written < 0 || (size_t)written >= remaining) result = -1;
            else used += (size_t)written;
        }
    } else if (result == 0) {
        result = -1;
    }

    wimlib_free(wim);
    (*env)->ReleaseStringUTFChars(env, input_path, input);
    if (result != 0) {
        const wimlib_tchar *message = wimlib_get_error_string(result);
        char error[512];
        snprintf(error, sizeof(error), "ERROR:%s", message != NULL ? message : "Invalid WIM image metadata.");
        return (*env)->NewStringUTF(env, error);
    }
    return (*env)->NewStringUTF(env, output);
}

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
