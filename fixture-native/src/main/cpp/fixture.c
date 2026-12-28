/*
 * Deliberately plain, never-obfuscated native fixture: a known exported symbol set and behavior for a collector
 * test to assert against exactly (ELF needs/imports/exports inventory, P3.2-style). Every exported name is part
 * of the fixture's contract; renaming one is a breaking change to whatever test reads it by name.
 */
#include <jni.h>

JNIEXPORT jint JNICALL
Java_com_hereliesaz_rifling_fixturenative_FixtureNative_add(JNIEnv *env, jclass clazz, jint a, jint b) {
    (void) env;
    (void) clazz;
    return a + b;
}

JNIEXPORT jint JNICALL
Java_com_hereliesaz_rifling_fixturenative_FixtureNative_version(JNIEnv *env, jclass clazz) {
    (void) env;
    (void) clazz;
    return 1;
}
