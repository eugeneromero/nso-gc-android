// Virtual gamepad through /dev/uinput (world-writable on the Thor, so no root needed), with force
// feedback: the kernel hands rumble requests from Android back to us on the same file descriptor.
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/uinput.h>
#include <poll.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

static int setup_abs(int fd, int code, int min, int max) {
    struct uinput_abs_setup a;
    memset(&a, 0, sizeof a);
    a.code = code;
    a.absinfo.minimum = min;
    a.absinfo.maximum = max;
    return ioctl(fd, UI_ABS_SETUP, &a);
}

// Returns the file descriptor, or -errno.
JNIEXPORT jint JNICALL Java_dev_poc_nsogc_Uinput_open(JNIEnv *env, jclass cls, jstring name, jint vendor, jint product) {
    int fd = open("/dev/uinput", O_RDWR | O_CLOEXEC);
    if (fd < 0) return -errno;
    int ok = ioctl(fd, UI_SET_EVBIT, EV_KEY) == 0;
    for (int n = 0; n < 15; n++) ok = ok && ioctl(fd, UI_SET_KEYBIT, BTN_A + n) == 0; // report bit n = BTN_A + n
    ok = ok && ioctl(fd, UI_SET_EVBIT, EV_ABS) == 0;
    const int sticks[] = {ABS_X, ABS_Y, ABS_Z, ABS_RZ};
    for (int i = 0; i < 4; i++) ok = ok && setup_abs(fd, sticks[i], -32767, 32767) == 0;
    ok = ok && setup_abs(fd, ABS_BRAKE, 0, 255) == 0 && setup_abs(fd, ABS_GAS, 0, 255) == 0;
    ok = ok && setup_abs(fd, ABS_HAT0X, -1, 1) == 0 && setup_abs(fd, ABS_HAT0Y, -1, 1) == 0;
    ok = ok && ioctl(fd, UI_SET_EVBIT, EV_FF) == 0 && ioctl(fd, UI_SET_FFBIT, FF_RUMBLE) == 0;

    struct uinput_setup s;
    memset(&s, 0, sizeof s);
    s.id.bustype = BUS_USB;
    s.id.vendor = vendor;
    s.id.product = product;
    s.ff_effects_max = 16;
    const char *n = (*env)->GetStringUTFChars(env, name, NULL);
    strncpy(s.name, n, UINPUT_MAX_NAME_SIZE - 1);
    (*env)->ReleaseStringUTFChars(env, name, n);
    ok = ok && ioctl(fd, UI_DEV_SETUP, &s) == 0 && ioctl(fd, UI_DEV_CREATE) == 0;
    if (!ok) { int e = errno; close(fd); return -e; }
    return fd;
}

// events: (type, code, value) triples; a SYN_REPORT is appended. Returns 0 or -errno.
JNIEXPORT jint JNICALL Java_dev_poc_nsogc_Uinput_write(JNIEnv *env, jclass cls, jint fd, jintArray events) {
    jsize n = (*env)->GetArrayLength(env, events) / 3;
    struct input_event ev[n + 1];
    memset(ev, 0, sizeof ev);
    jint *v = (*env)->GetIntArrayElements(env, events, NULL);
    for (int i = 0; i < n; i++) { ev[i].type = v[3 * i]; ev[i].code = v[3 * i + 1]; ev[i].value = v[3 * i + 2]; }
    (*env)->ReleaseIntArrayElements(env, events, v, JNI_ABORT);
    ev[n].type = EV_SYN;
    ev[n].code = SYN_REPORT;
    return write(fd, ev, sizeof ev) == (ssize_t) sizeof ev ? 0 : -errno;
}

static jintArray result(JNIEnv *env, jint kind, jint a, jint b, jint c, jint d) {
    jint v[5] = {kind, a, b, c, d};
    jintArray r = (*env)->NewIntArray(env, 5);
    (*env)->SetIntArrayRegion(env, r, 0, 5, v);
    return r;
}

// Waits up to timeoutMs for a force-feedback request and answers uploads/erases.
// Returns [kind, ...]: 0 nothing, 1 upload [id, strong, weak, length ms], 2 erase [id],
// 3 play [id, count (0 = stop)], or [-errno].
JNIEXPORT jintArray JNICALL Java_dev_poc_nsogc_Uinput_readFf(JNIEnv *env, jclass cls, jint fd, jint timeoutMs) {
    struct pollfd p = {.fd = fd, .events = POLLIN};
    int r = poll(&p, 1, timeoutMs);
    if (r == 0 || (r < 0 && errno == EINTR)) return result(env, 0, 0, 0, 0, 0);
    if (r < 0) return result(env, -errno, 0, 0, 0, 0);
    struct input_event ev;
    if (read(fd, &ev, sizeof ev) != (ssize_t) sizeof ev) return result(env, -errno, 0, 0, 0, 0);

    if (ev.type == EV_UINPUT && ev.code == UI_FF_UPLOAD) {
        struct uinput_ff_upload up;
        memset(&up, 0, sizeof up);
        up.request_id = ev.value;
        if (ioctl(fd, UI_BEGIN_FF_UPLOAD, &up) < 0) return result(env, -errno, 0, 0, 0, 0);
        int rumble = up.effect.type == FF_RUMBLE;
        jintArray out = result(env, 1, up.effect.id,
                               rumble ? up.effect.u.rumble.strong_magnitude : 0,
                               rumble ? up.effect.u.rumble.weak_magnitude : 0,
                               up.effect.replay.length);
        up.retval = 0;
        ioctl(fd, UI_END_FF_UPLOAD, &up);
        return out;
    }
    if (ev.type == EV_UINPUT && ev.code == UI_FF_ERASE) {
        struct uinput_ff_erase er;
        memset(&er, 0, sizeof er);
        er.request_id = ev.value;
        if (ioctl(fd, UI_BEGIN_FF_ERASE, &er) < 0) return result(env, -errno, 0, 0, 0, 0);
        er.retval = 0;
        ioctl(fd, UI_END_FF_ERASE, &er);
        return result(env, 2, er.effect_id, 0, 0, 0);
    }
    if (ev.type == EV_FF && ev.code < FF_EFFECT_MIN) return result(env, 3, ev.code, ev.value, 0, 0);
    return result(env, 0, 0, 0, 0, 0); // gain, autocenter, ...
}

JNIEXPORT void JNICALL Java_dev_poc_nsogc_Uinput_close(JNIEnv *env, jclass cls, jint fd) {
    ioctl(fd, UI_DEV_DESTROY);
    close(fd);
}
