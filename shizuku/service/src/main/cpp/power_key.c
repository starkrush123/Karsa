/*
 * Copyright 2026 Karsa contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

#include <errno.h>
#include <jni.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <stdbool.h>
#include <stdint.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>

#define JNI_NAME(name) Java_com_google_android_accessibility_talkback_shizuku_PowerKeyDevice_##name
#define BITS_PER_WORD (8 * sizeof(unsigned long))
#define BIT_WORDS(count) (((count) + BITS_PER_WORD - 1) / BITS_PER_WORD)
#define MAX_SUPPORTED_KEYS 64

static bool has_bit(const unsigned long *bits, int bit) {
    return (bits[bit / BITS_PER_WORD] & (1UL << (bit % BITS_PER_WORD))) != 0;
}

JNIEXPORT jintArray JNICALL JNI_NAME(supportedKeys)(JNIEnv *env, jobject self, jint fd) {
    (void)self;
    struct input_id id;
    unsigned long types[BIT_WORDS(EV_CNT)] = {0};
    unsigned long keys[BIT_WORDS(KEY_CNT)] = {0};
    if (ioctl(fd, EVIOCGID, &id) < 0 || (id.bustype != BUS_HOST && id.bustype != 0) ||
        ioctl(fd, EVIOCGBIT(0, sizeof(types)), types) < 0 ||
        !has_bit(types, EV_KEY) || has_bit(types, EV_REL) || has_bit(types, EV_ABS) ||
        has_bit(types, EV_SW) || ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(keys)), keys) < 0) {
        return NULL;
    }
    if (!has_bit(keys, KEY_POWER)) {
        return NULL;
    }
    jint found[MAX_SUPPORTED_KEYS];
    jsize count = 0;
    for (int key = 0; key < KEY_CNT; key++) {
        if (!has_bit(keys, key)) continue;
        // Skip full keyboards so the virtual fallback is never classified as an external keyboard.
        if (count >= MAX_SUPPORTED_KEYS) return NULL;
        found[count++] = key;
    }
    int clock = CLOCK_MONOTONIC;
    if (ioctl(fd, EVIOCSCLOCKID, &clock) < 0) {
        return NULL;
    }
    jintArray result = (*env)->NewIntArray(env, count);
    if (result == NULL) {
        return NULL;
    }
    (*env)->SetIntArrayRegion(env, result, 0, count, found);
    return result;
}

JNIEXPORT jint JNICALL JNI_NAME(anyKeyDown)(JNIEnv *env, jobject self, jint fd) {
    (void)env;
    (void)self;
    unsigned long keys[BIT_WORDS(KEY_CNT)] = {0};
    if (ioctl(fd, EVIOCGKEY(sizeof(keys)), keys) < 0) {
        return -1;
    }
    for (size_t i = 0; i < BIT_WORDS(KEY_CNT); i++) {
        if (keys[i] != 0) return 1;
    }
    return 0;
}

JNIEXPORT jboolean JNICALL JNI_NAME(grab)(JNIEnv *env, jobject self, jint fd) {
    (void)env;
    (void)self;
    return ioctl(fd, EVIOCGRAB, 1) == 0;
}

JNIEXPORT jint JNICALL JNI_NAME(readKeyEdge)(JNIEnv *env, jobject self, jint fd, jlongArray out) {
    (void)self;
    if (out == NULL || (*env)->GetArrayLength(env, out) < 3) {
        return -1;
    }
    struct input_event event;
    ssize_t size;
    do {
        size = read(fd, &event, sizeof(event));
    } while (size < 0 && errno == EINTR);
    if (size != (ssize_t)sizeof(event) || (event.type == EV_SYN && event.code == SYN_DROPPED)) {
        return -1;
    }
    if (event.type != EV_KEY || (event.value != 0 && event.value != 1)) {
        return 0;
    }
    jlong time_ms = (jlong)event.input_event_sec * 1000 + event.input_event_usec / 1000;
    jlong values[3] = {time_ms, (jlong)event.code, (jlong)event.value};
    (*env)->SetLongArrayRegion(env, out, 0, 3, values);
    return 1;
}

JNIEXPORT jboolean JNICALL JNI_NAME(createOutput)(JNIEnv *env, jobject self, jint fd,
                                                  jintArray key_codes) {
    (void)self;
    if (key_codes == NULL) {
        return JNI_FALSE;
    }
    jsize count = (*env)->GetArrayLength(env, key_codes);
    if (count <= 0 || count > MAX_SUPPORTED_KEYS) {
        return JNI_FALSE;
    }
    jint codes[MAX_SUPPORTED_KEYS];
    (*env)->GetIntArrayRegion(env, key_codes, 0, count, codes);
    if (ioctl(fd, UI_SET_EVBIT, EV_KEY) != 0) {
        return JNI_FALSE;
    }
    for (jsize i = 0; i < count; i++) {
        if (codes[i] < 0 || codes[i] >= KEY_CNT) return JNI_FALSE;
        if (ioctl(fd, UI_SET_KEYBIT, codes[i]) != 0) return JNI_FALSE;
    }
    const struct uinput_setup setup = {
        .id = {.bustype = BUS_USB, .vendor = 0x18d2, .product = 0x7d7f, .version = 1},
        .name = "Karsa Power Key",
    };
    return (ioctl(fd, UI_DEV_SETUP, &setup) == 0 && ioctl(fd, UI_DEV_CREATE) == 0)
        ? JNI_TRUE
        : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI_NAME(emit)(JNIEnv *env, jobject self, jint fd, jint key_code,
                                          jboolean pressed) {
    (void)env;
    (void)self;
    if (key_code < 0 || key_code >= KEY_CNT) {
        return JNI_FALSE;
    }
    const struct input_event events[] = {
        {.type = EV_KEY, .code = (uint16_t)key_code, .value = pressed ? 1 : 0},
        {.type = EV_SYN, .code = SYN_REPORT, .value = 0},
    };
    ssize_t size;
    do {
        size = write(fd, events, sizeof(events));
    } while (size < 0 && errno == EINTR);
    return size == (ssize_t)sizeof(events) ? JNI_TRUE : JNI_FALSE;
}
