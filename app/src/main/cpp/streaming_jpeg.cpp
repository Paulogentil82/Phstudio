#include <jni.h>
#include <algorithm>
#include <memory>
#include <new>
#include "jpge/jpge.h"

namespace {
class Sink final : public jpge::output_stream {
public:
    Sink(JNIEnv* env, jobject callbacks, jmethodID write, jbyteArray chunk)
        : env(env), callbacks(callbacks), write(write), chunk(chunk) {}

    bool put_buf(const void* data, int len) override {
        const auto* bytes = static_cast<const jbyte*>(data);
        while (len > 0) {
            int count = std::min(len, 8192);
            env->SetByteArrayRegion(chunk, 0, count, bytes);
            if (env->ExceptionCheck()) return false;
            env->CallVoidMethod(callbacks, write, chunk, count);
            if (env->ExceptionCheck()) return false;
            bytes += count;
            len -= count;
        }
        return true;
    }
private:
    JNIEnv* env;
    jobject callbacks;
    jmethodID write;
    jbyteArray chunk;
};
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_export_StreamingJpegEncoder_encodeRows(JNIEnv* env, jobject callbacks,
                                                        jint width, jint height, jint quality) {
    if (width < 1 || width > 65535 || height < 1 || height > 65535) return false;
    auto type = env->GetObjectClass(callbacks);
    auto fill = env->GetMethodID(type, "fill", "(I[B)V");
    if (!fill) return false;
    auto write = env->GetMethodID(type, "write", "([BI)V");
    if (!write) return false;
    auto row = env->NewByteArray(width * 3);
    if (!row) return false;
    auto chunk = env->NewByteArray(8192);
    if (!chunk) return false;
    std::unique_ptr<jbyte[]> rgb(new(std::nothrow) jbyte[width * 3]);
    if (!rgb) return false;
    Sink sink(env, callbacks, write, chunk);
    jpge::params params;
    params.m_quality = quality;
    jpge::jpeg_encoder encoder;
    if (!encoder.init(&sink, width, height, 3, params)) return false;
    for (int y = 0; y < height; ++y) {
        env->CallVoidMethod(callbacks, fill, y, row);
        if (env->ExceptionCheck()) return false;
        env->GetByteArrayRegion(row, 0, width * 3, rgb.get());
        if (env->ExceptionCheck() || !encoder.process_scanline(rgb.get())) return false;
    }
    return encoder.process_scanline(nullptr);
}
