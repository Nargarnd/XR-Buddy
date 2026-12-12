// Isochronous UVC capture over usbfs on a file descriptor from Android's UsbDeviceConnection.
// The stream is negotiated in Kotlin (UvcCapture); this only moves packets: it keeps a ring of
// iso URBs in flight, strips the UVC payload headers and hands each complete frame (an MJPEG
// image) to UvcCapture.onNativeFrame. No third-party or proprietary code.
#include <jni.h>
#include <android/log.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>
#include <poll.h>
#include <errno.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <atomic>
#include <vector>

#define TAG "XrBuddyUvc"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

JavaVM* g_vm = nullptr;
jclass g_class = nullptr;
jmethodID g_onFrame = nullptr;

struct Capture {
    int fd = -1;
    unsigned char endpoint = 0;
    int packetSize = 0;
    int packetsPerUrb = 0;
    std::vector<usbdevfs_urb*> urbs;
    std::atomic<bool> running{false};
    pthread_t thread{};
    std::vector<unsigned char> frame;
    int lastFid = -1;
    /** The camera marked the frame as broken (the UVC header's error bit): never delivered. */
    bool frameError = false;
    /**
     * Data was lost on USB while the frame was put together: an iso packet with an error status,
     * or a whole URB that failed. Delivered with the flag, for the stats line: half of such frames
     * are whole (the packet that failed carried nothing), so JpegCheck still decides.
     */
    bool frameLost = false;
    /**
     * Bytes of the frame collected when its first packet failed: all bytes before it are whole,
     * and what follows is from after the gap. -1: no packet failed while the frame was open.
     */
    long lossAt = -1;
    long frames = 0, dropped = 0, lost = 0;
    /** URB errors since the last log line, and when that was (ms, CLOCK_MONOTONIC). */
    long urbErrors = 0;
    /**
     * Iso packets since the last log line: all, those with data, and those that failed, with the
     * last error status and the bytes the failed ones still carried. Logged once a second while
     * packets fail.
     */
    long packets = 0, packetsWithData = 0, packetErrors = 0, packetErrorBytes = 0;
    int packetErrorStatus = 0;
    long packetsLogged = 0;
    long urbErrorLogged = 0;
};

long nowMs() {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000L + t.tv_nsec / 1000000L;
}

usbdevfs_urb* newUrb(Capture* c) {
    size_t size = sizeof(usbdevfs_urb) + sizeof(usbdevfs_iso_packet_desc) * c->packetsPerUrb;
    auto* u = static_cast<usbdevfs_urb*>(calloc(1, size));
    u->type = USBDEVFS_URB_TYPE_ISO;
    u->endpoint = c->endpoint;
    u->flags = USBDEVFS_URB_ISO_ASAP;
    u->buffer_length = c->packetSize * c->packetsPerUrb;
    u->buffer = malloc(u->buffer_length);
    u->number_of_packets = c->packetsPerUrb;
    u->usercontext = c;
    return u;
}

bool submit(Capture* c, usbdevfs_urb* u) {
    u->status = 0;
    u->actual_length = 0;
    u->error_count = 0;
    for (int i = 0; i < c->packetsPerUrb; i++) {
        u->iso_frame_desc[i].length = c->packetSize;
        u->iso_frame_desc[i].actual_length = 0;
        u->iso_frame_desc[i].status = 0;
    }
    if (ioctl(c->fd, USBDEVFS_SUBMITURB, u) < 0) {
        LOGE("submit failed: %s", strerror(errno));
        return false;
    }
    return true;
}

void deliver(JNIEnv* env, Capture* c, jlong handle) {
    bool jpeg = c->frame.size() > 4 && c->frame[0] == 0xFF && c->frame[1] == 0xD8;
    if (jpeg && !c->frameError) {
        jbyteArray arr = env->NewByteArray((jsize) c->frame.size());
        env->SetByteArrayRegion(arr, 0, (jsize) c->frame.size(), reinterpret_cast<const jbyte*>(c->frame.data()));
        env->CallStaticVoidMethod(g_class, g_onFrame, handle, arr, (jboolean) c->frameLost, (jint) c->dropped, (jint) c->lossAt);
        env->DeleteLocalRef(arr);
        c->frames++;
        if (c->frameLost) c->lost++;
    } else if (!c->frame.empty()) {
        c->dropped++;
    }
    c->frame.clear();
    c->frameError = false;
    c->frameLost = false;
    c->lossAt = -1;
}

void onPacket(JNIEnv* env, Capture* c, jlong handle, const unsigned char* d, int len) {
    if (len < 2) return;
    int hlen = d[0];
    if (hlen < 2 || hlen > len) return;
    int info = d[1];
    int fid = info & 0x01;
    bool eof = info & 0x02;
    if (info & 0x40) c->frameError = true;
    // A new frame id without an end-of-frame: the previous frame ended (or was cut short).
    if (c->lastFid >= 0 && fid != c->lastFid && !c->frame.empty()) deliver(env, c, handle);
    c->lastFid = fid;
    if (len > hlen) c->frame.insert(c->frame.end(), d + hlen, d + len);
    if (eof) deliver(env, c, handle);
}

void* loop(void* arg) {
    auto* c = static_cast<Capture*>(arg);
    auto handle = reinterpret_cast<jlong>(c);
    JNIEnv* env = nullptr;
    // Named, so its CPU shows on its own in `top -H` and /proc/<pid>/task. Attaching names the
    // thread ("Thread-N" without a name), so the name goes in there.
    char name[] = "uvc-capture";
    JavaVMAttachArgs attach{JNI_VERSION_1_6, name, nullptr};
    g_vm->AttachCurrentThread(&env, &attach);
    c->frame.reserve(1 << 20);
    for (auto* u : c->urbs) if (!submit(c, u)) c->running = false;
    while (c->running) {
        pollfd p{c->fd, POLLOUT, 0};
        if (poll(&p, 1, 100) <= 0) continue;
        while (c->running) {
            usbdevfs_urb* u = nullptr;
            if (ioctl(c->fd, USBDEVFS_REAPURBNDELAY, &u) < 0) {
                if (errno != EAGAIN) { LOGE("reap failed: %s", strerror(errno)); c->running = false; }
                break;
            }
            if (u->status == 0) {
                auto* base = static_cast<unsigned char*>(u->buffer);
                for (int i = 0; i < u->number_of_packets; i++) {
                    auto& pk = u->iso_frame_desc[i];
                    // A packet that failed may have lost data of the frame being put together.
                    c->packets++;
                    if (pk.actual_length > 0) c->packetsWithData++;
                    if (pk.status != 0) {
                        c->packetErrors++;
                        c->packetErrorStatus = pk.status;
                        c->packetErrorBytes += pk.actual_length;
                    }
                    if (pk.status != 0) {
                        c->frameLost = true;
                        if (c->lossAt < 0 && !c->frame.empty()) c->lossAt = (long) c->frame.size();
                    }
                    else if (pk.actual_length > 0)
                        onPacket(env, c, handle, base + i * c->packetSize, (int) pk.actual_length);
                }
                long nowPk = nowMs();
                if (nowPk - c->packetsLogged >= 1000) {
                    if (c->packetErrors > 0) {
                        LOGI("iso packets in the last second: %ld, %ld with data, %ld failed (last status %d, %ld bytes in them)",
                             c->packets, c->packetsWithData, c->packetErrors, c->packetErrorStatus, c->packetErrorBytes);
                    }
                    c->packets = c->packetsWithData = c->packetErrors = c->packetErrorBytes = 0;
                    c->packetsLogged = nowPk;
                }
            } else if (u->status != -ENOENT && u->status != -ECONNRESET) {
                c->frameLost = true;
                // One line a second at most: a failing stream gives about a thousand of these a second.
                c->urbErrors++;
                long now = nowMs();
                if (now - c->urbErrorLogged >= 1000) {
                    LOGE("urb status %d (%ld URB errors since the last line)", u->status, c->urbErrors);
                    c->urbErrors = 0;
                    c->urbErrorLogged = now;
                }
                if (u->status == -ENODEV || u->status == -ESHUTDOWN) { c->running = false; break; }
            }
            if (c->running && !submit(c, u)) c->running = false;
        }
    }
    // Cancel everything still in flight and collect it before the buffers are freed.
    for (auto* u : c->urbs) ioctl(c->fd, USBDEVFS_DISCARDURB, u);
    for (size_t left = c->urbs.size(), tries = 0; left > 0 && tries < 50; tries++) {
        usbdevfs_urb* u = nullptr;
        if (ioctl(c->fd, USBDEVFS_REAPURBNDELAY, &u) == 0) { left--; continue; }
        pollfd p{c->fd, POLLOUT, 0};
        poll(&p, 1, 20);
    }
    LOGI("capture stopped: %ld frames (%ld with data lost on USB), %ld dropped", c->frames, c->lost, c->dropped);
    g_vm->DetachCurrentThread();
    return nullptr;
}

}  // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    g_vm = vm;
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass cls = env->FindClass("dev/nargarnd/xrbuddy/glasses/UvcCapture");
    if (!cls) return JNI_ERR;
    g_class = static_cast<jclass>(env->NewGlobalRef(cls));
    g_onFrame = env->GetStaticMethodID(g_class, "onNativeFrame", "(J[BZII)V");
    return g_onFrame ? JNI_VERSION_1_6 : JNI_ERR;
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nargarnd_xrbuddy_glasses_UvcCapture_nativeStart(JNIEnv*, jclass, jint fd, jint endpoint,
                                                        jint packetSize, jint packetsPerUrb, jint urbCount) {
    auto* c = new Capture();
    c->fd = fd;
    c->endpoint = (unsigned char) endpoint;
    c->packetSize = packetSize;
    c->packetsPerUrb = packetsPerUrb;
    for (int i = 0; i < urbCount; i++) c->urbs.push_back(newUrb(c));
    c->running = true;
    if (pthread_create(&c->thread, nullptr, loop, c) != 0) {
        c->running = false;
        for (auto* u : c->urbs) { free(u->buffer); free(u); }
        delete c;
        return 0;
    }
    LOGI("capture started: ep 0x%02x, %d x %d-byte packets x %d urbs", endpoint, packetsPerUrb, packetSize, urbCount);
    return reinterpret_cast<jlong>(c);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nargarnd_xrbuddy_glasses_UvcCapture_nativeStop(JNIEnv*, jclass, jlong handle) {
    auto* c = reinterpret_cast<Capture*>(handle);
    if (!c) return;
    c->running = false;
    pthread_join(c->thread, nullptr);
    for (auto* u : c->urbs) { free(u->buffer); free(u); }
    delete c;
}
