#include <jni.h>
#include <stdlib.h>
#include <errno.h>

/*
 * Configure the environment inherited by the in-process Lorie X server.
 * The service runs in its own Android process so terminating the native X
 * server cannot terminate the UI process.
 */
JNIEXPORT jboolean JNICALL
Java_com_termux_x11_LorieServerStarter_setServerEnvironment(
        JNIEnv *env, jclass clazz, jstring tmp_dir, jstring xkb_root) {
    (void) clazz;
    if (tmp_dir == NULL || xkb_root == NULL)
        return JNI_FALSE;

    const char *tmp = (*env)->GetStringUTFChars(env, tmp_dir, NULL);
    if (tmp == NULL)
        return JNI_FALSE;
    const char *xkb = (*env)->GetStringUTFChars(env, xkb_root, NULL);
    if (xkb == NULL) {
        (*env)->ReleaseStringUTFChars(env, tmp_dir, tmp);
        return JNI_FALSE;
    }

    int tmp_result = setenv("TMPDIR", tmp, 1);
    int xkb_result = setenv("XKB_CONFIG_ROOT", xkb, 1);

    (*env)->ReleaseStringUTFChars(env, xkb_root, xkb);
    (*env)->ReleaseStringUTFChars(env, tmp_dir, tmp);
    return tmp_result == 0 && xkb_result == 0 ? JNI_TRUE : JNI_FALSE;
}
