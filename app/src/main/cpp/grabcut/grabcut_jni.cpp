#include <jni.h>
#include <opencv2/core.hpp>
#include <opencv2/imgproc.hpp>
#include <vector>

static void fail(JNIEnv* env, const char* kind, const char* message) {
    env->ThrowNew(env->FindClass(kind), message);
}
extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_mybooks_data_NativeGrabCut_segment(JNIEnv* env, jclass, jint width, jint height,
                                            jintArray argb, jbyteArray labels, jint iterations) {
    if (!argb || !labels || width < 2 || height < 2 || width > 4096 || height > 4096 ||
        static_cast<int64_t>(width) * height > 8388608 || iterations < 1 || iterations > 20 ||
        env->GetArrayLength(argb) != width * height || env->GetArrayLength(labels) != width * height) {
        fail(env, "java/lang/IllegalArgumentException", "Invalid image, mask, or iteration count");
        return nullptr;
    }
    try {
        const int count = width * height;
        std::vector<jint> pixels(count);
        std::vector<jbyte> maskBytes(count);
        env->GetIntArrayRegion(argb, 0, count, pixels.data());
        if (env->ExceptionCheck()) return nullptr;
        env->GetByteArrayRegion(labels, 0, count, maskBytes.data());
        if (env->ExceptionCheck()) return nullptr;
        bool background = false, foreground = false;
        for (jbyte value : maskBytes) {
            if (value < 0 || value > 3) {
                fail(env, "java/lang/IllegalArgumentException", "Mask labels must be 0, 1, 2, or 3");
                return nullptr;
            }
            background |= value == cv::GC_BGD || value == cv::GC_PR_BGD;
            foreground |= value == cv::GC_FGD || value == cv::GC_PR_FGD;
        }
        if (!background || !foreground) {
            fail(env, "java/lang/IllegalArgumentException", "Mask needs foreground and background samples");
            return nullptr;
        }
        cv::Mat image(height, width, CV_8UC3);
        for (int y = 0; y < height; ++y) {
            auto* row = image.ptr<cv::Vec3b>(y);
            for (int x = 0; x < width; ++x) {
                auto pixel = static_cast<uint32_t>(pixels[y * width + x]);
                row[x] = cv::Vec3b(pixel & 255, (pixel >> 8) & 255, (pixel >> 16) & 255);
            }
        }
        cv::Mat mask(height, width, CV_8UC1, maskBytes.data());
        cv::Mat backgroundModel, foregroundModel;
        cv::grabCut(image, mask, cv::Rect(), backgroundModel, foregroundModel,
                    iterations, cv::GC_INIT_WITH_MASK);
        auto result = env->NewByteArray(count);
        if (result) env->SetByteArrayRegion(result, 0, count, maskBytes.data());
        return result;
    } catch (const cv::Exception& ex) {
        fail(env, "java/lang/IllegalStateException", ex.what());
    } catch (const std::exception& ex) {
        fail(env, "java/lang/IllegalStateException", ex.what());
    }
    return nullptr;
}
