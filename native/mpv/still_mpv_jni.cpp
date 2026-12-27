#include <jni.h>
#include <android/log.h>
#include <mpv/client.h>

extern "C" {
#include <libavcodec/jni.h>
}

#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

#define LOG_TAG "StillMpvJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

JavaVM* g_jvm = nullptr;

struct CallbackMethodIds {
    jmethodID onPropertyFlag = nullptr;
    jmethodID onPropertyDouble = nullptr;
    jmethodID onPropertyLong = nullptr;
    jmethodID onPropertyString = nullptr;
    jmethodID onTrackListJson = nullptr;
    jmethodID onMpvEvent = nullptr;
};

struct StillMpvInstance {
    mpv_handle* ctx = nullptr;
    jobject callbackRef = nullptr;
    jobject surfaceRef = nullptr;
    CallbackMethodIds methods{};
    std::mutex surfaceMutex;
    std::mutex apiMutex;
    std::atomic<bool> shuttingDown{false};
    std::thread eventThread;
};

void appendJsonEscaped(std::ostringstream& out, const char* str) {
    out << '"';
    if (str != nullptr) {
        for (const unsigned char* p = reinterpret_cast<const unsigned char*>(str); *p != '\0'; ++p) {
            unsigned char c = *p;
            switch (c) {
                case '"': out << "\\\""; break;
                case '\\': out << "\\\\"; break;
                case '\b': out << "\\b"; break;
                case '\f': out << "\\f"; break;
                case '\n': out << "\\n"; break;
                case '\r': out << "\\r"; break;
                case '\t': out << "\\t"; break;
                default:
                    if (c < 0x20) {
                        char buf[8];
                        std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned int>(c));
                        out << buf;
                    } else {
                        out << static_cast<char>(c);
                    }
                    break;
            }
        }
    }
    out << '"';
}

std::string serializeTrackListNode(const mpv_node& root) {
    if (root.format != MPV_FORMAT_NODE_ARRAY || root.u.list == nullptr) {
        return "[]";
    }
    std::ostringstream out;
    out << '[';
    bool firstTrack = true;
    for (int i = 0; i < root.u.list->num; ++i) {
        const mpv_node& item = root.u.list->values[i];
        if (item.format != MPV_FORMAT_NODE_MAP || item.u.list == nullptr) {
            continue;
        }
        int64_t id = 0;
        std::string type;
        std::string title;
        std::string lang;
        std::string codec;
        bool selected = false;
        bool isDefault = false;
        bool forced = false;
        bool external = false;

        for (int j = 0; j < item.u.list->num; ++j) {
            const char* key = item.u.list->keys ? item.u.list->keys[j] : nullptr;
            const mpv_node& val = item.u.list->values[j];
            if (key == nullptr) continue;
            if (std::strcmp(key, "id") == 0 && val.format == MPV_FORMAT_INT64) {
                id = val.u.int64;
            } else if (std::strcmp(key, "type") == 0 && val.format == MPV_FORMAT_STRING && val.u.string) {
                type = val.u.string;
            } else if (std::strcmp(key, "title") == 0 && val.format == MPV_FORMAT_STRING && val.u.string) {
                title = val.u.string;
            } else if (std::strcmp(key, "lang") == 0 && val.format == MPV_FORMAT_STRING && val.u.string) {
                lang = val.u.string;
            } else if (std::strcmp(key, "codec") == 0 && val.format == MPV_FORMAT_STRING && val.u.string) {
                codec = val.u.string;
            } else if (std::strcmp(key, "selected") == 0 && val.format == MPV_FORMAT_FLAG) {
                selected = val.u.flag != 0;
            } else if (std::strcmp(key, "default") == 0 && val.format == MPV_FORMAT_FLAG) {
                isDefault = val.u.flag != 0;
            } else if (std::strcmp(key, "forced") == 0 && val.format == MPV_FORMAT_FLAG) {
                forced = val.u.flag != 0;
            } else if (std::strcmp(key, "external") == 0 && val.format == MPV_FORMAT_FLAG) {
                external = val.u.flag != 0;
            }
        }
        if (type != "audio" && type != "sub") {
            continue;
        }
        if (!firstTrack) out << ',';
        firstTrack = false;
        out << '{'
            << "\"id\":" << id << ','
            << "\"type\":"; appendJsonEscaped(out, type.c_str()); out << ','
            << "\"title\":"; appendJsonEscaped(out, title.c_str()); out << ','
            << "\"lang\":"; appendJsonEscaped(out, lang.c_str()); out << ','
            << "\"codec\":"; appendJsonEscaped(out, codec.c_str()); out << ','
            << "\"selected\":" << (selected ? "true" : "false") << ','
            << "\"default\":" << (isDefault ? "true" : "false") << ','
            << "\"forced\":" << (forced ? "true" : "false") << ','
            << "\"external\":" << (external ? "true" : "false")
            << '}';
    }
    out << ']';
    return out.str();
}

void eventLoop(StillMpvInstance* instance) {
    if (g_jvm == nullptr || instance == nullptr || instance->ctx == nullptr) {
        return;
    }
    JNIEnv* env = nullptr;
    bool attached = false;
    jint envRes = g_jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (envRes == JNI_EDETACHED) {
        if (g_jvm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
            LOGE("Failed to attach mpv event thread to JVM");
            return;
        }
        attached = true;
    } else if (envRes != JNI_OK || env == nullptr) {
        return;
    }

    while (!instance->shuttingDown.load(std::memory_order_acquire)) {
        mpv_event* ev = mpv_wait_event(instance->ctx, -1.0);
        if (ev == nullptr) break;
        if (ev->event_id == MPV_EVENT_NONE) continue;
        if (ev->event_id == MPV_EVENT_SHUTDOWN) break;
        if (instance->shuttingDown.load(std::memory_order_acquire)) break;

        switch (ev->event_id) {
            case MPV_EVENT_PROPERTY_CHANGE: {
                auto* prop = static_cast<mpv_event_property*>(ev->data);
                if (prop == nullptr || prop->name == nullptr) break;

                if (std::strcmp(prop->name, "track-list") == 0) {
                    mpv_node node{};
                    if (mpv_get_property(instance->ctx, "track-list", MPV_FORMAT_NODE, &node) >= 0) {
                        std::string json = serializeTrackListNode(node);
                        mpv_free_node_contents(&node);
                        jstring jJson = env->NewStringUTF(json.c_str());
                        if (jJson != nullptr) {
                            env->CallVoidMethod(
                                instance->callbackRef,
                                instance->methods.onTrackListJson,
                                jJson
                            );
                            env->DeleteLocalRef(jJson);
                        }
                    }
                    break;
                }

                jstring jName = env->NewStringUTF(prop->name);
                if (jName == nullptr) break;
                switch (prop->format) {
                    case MPV_FORMAT_FLAG: {
                        int flag = prop->data ? *static_cast<int*>(prop->data) : 0;
                        env->CallVoidMethod(
                            instance->callbackRef,
                            instance->methods.onPropertyFlag,
                            jName,
                            flag ? JNI_TRUE : JNI_FALSE
                        );
                        break;
                    }
                    case MPV_FORMAT_DOUBLE: {
                        double val = prop->data ? *static_cast<double*>(prop->data) : 0.0;
                        env->CallVoidMethod(
                            instance->callbackRef,
                            instance->methods.onPropertyDouble,
                            jName,
                            static_cast<jdouble>(val)
                        );
                        break;
                    }
                    case MPV_FORMAT_INT64: {
                        int64_t val = prop->data ? *static_cast<int64_t*>(prop->data) : 0;
                        env->CallVoidMethod(
                            instance->callbackRef,
                            instance->methods.onPropertyLong,
                            jName,
                            static_cast<jlong>(val)
                        );
                        break;
                    }
                    case MPV_FORMAT_STRING: {
                        const char* raw = prop->data ? *static_cast<const char**>(prop->data) : "";
                        jstring jVal = env->NewStringUTF(raw ? raw : "");
                        if (jVal != nullptr) {
                            env->CallVoidMethod(
                                instance->callbackRef,
                                instance->methods.onPropertyString,
                                jName,
                                jVal
                            );
                            env->DeleteLocalRef(jVal);
                        }
                        break;
                    }
                    default:
                        break;
                }
                env->DeleteLocalRef(jName);
                break;
            }
            case MPV_EVENT_END_FILE: {
                auto* ef = static_cast<mpv_event_end_file*>(ev->data);
                if (ef == nullptr || (ef->reason != MPV_END_FILE_REASON_EOF &&
                                      ef->reason != MPV_END_FILE_REASON_ERROR)) {
                    break;
                }
                int errorCode = 0;
                const char* errText = "";
                if (ef->reason == MPV_END_FILE_REASON_ERROR) {
                    errorCode = ef->error != 0 ? ef->error : -1;
                    errText = mpv_error_string(ef->error);
                }
                jstring jErr = env->NewStringUTF(errText ? errText : "");
                if (jErr != nullptr) {
                    env->CallVoidMethod(
                        instance->callbackRef,
                        instance->methods.onMpvEvent,
                        static_cast<jint>(ev->event_id),
                        static_cast<jint>(errorCode),
                        jErr
                    );
                    env->DeleteLocalRef(jErr);
                }
                break;
            }
            case MPV_EVENT_START_FILE:
            case MPV_EVENT_FILE_LOADED:
            case MPV_EVENT_SEEK:
            case MPV_EVENT_PLAYBACK_RESTART:
            case MPV_EVENT_VIDEO_RECONFIG: {
                jstring jEmpty = env->NewStringUTF("");
                if (jEmpty != nullptr) {
                    env->CallVoidMethod(
                        instance->callbackRef,
                        instance->methods.onMpvEvent,
                        static_cast<jint>(ev->event_id),
                        static_cast<jint>(0),
                        jEmpty
                    );
                    env->DeleteLocalRef(jEmpty);
                }
                break;
            }
            case MPV_EVENT_LOG_MESSAGE: {
                auto* msg = static_cast<mpv_event_log_message*>(ev->data);
                if (msg != nullptr && msg->log_level <= MPV_LOG_LEVEL_ERROR && msg->text != nullptr) {
                    std::string line = std::string(msg->prefix ? msg->prefix : "mpv") + ": " + msg->text;
                    jstring jLine = env->NewStringUTF(line.c_str());
                    if (jLine != nullptr) {
                        env->CallVoidMethod(
                            instance->callbackRef,
                            instance->methods.onMpvEvent,
                            static_cast<jint>(ev->event_id),
                            static_cast<jint>(msg->log_level),
                            jLine
                        );
                        env->DeleteLocalRef(jLine);
                    }
                }
                break;
            }
            default:
                break;
        }
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    }

    if (attached) {
        g_jvm->DetachCurrentThread();
    }
}

StillMpvInstance* fromHandle(jlong handle) {
    return reinterpret_cast<StillMpvInstance*>(static_cast<intptr_t>(handle));
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    g_jvm = vm;
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nativeanime_alpha_MpvEngineBridge_nativeProtocolVersion(JNIEnv* /*env*/, jclass /*clazz*/) {
    return 1;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_nativeanime_alpha_MpvEngineBridge_nativeHasPlaybackSymbols(JNIEnv* /*env*/, jclass /*clazz*/) {
    bool ok = (mpv_client_api_version() > 0)
        && (reinterpret_cast<void*>(&mpv_create) != nullptr)
        && (reinterpret_cast<void*>(&mpv_initialize) != nullptr)
        && (reinterpret_cast<void*>(&mpv_command) != nullptr)
        && (reinterpret_cast<void*>(&mpv_set_property_string) != nullptr)
        && (reinterpret_cast<void*>(&mpv_wait_event) != nullptr)
        && (reinterpret_cast<void*>(&mpv_terminate_destroy) != nullptr);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_nativeanime_alpha_MpvNative_nativeCreate(JNIEnv* env, jclass /*clazz*/, jobject callbackTarget,
                                                   jstring configDir) {
    if (callbackTarget == nullptr) return 0;

    if (g_jvm == nullptr) {
        env->GetJavaVM(&g_jvm);
    }
    if (g_jvm != nullptr) {
        av_jni_set_java_vm(g_jvm, nullptr);
    }

    jclass cbClass = env->GetObjectClass(callbackTarget);
    if (cbClass == nullptr) return 0;

    CallbackMethodIds methods{};
    methods.onPropertyFlag = env->GetMethodID(cbClass, "onPropertyFlag", "(Ljava/lang/String;Z)V");
    methods.onPropertyDouble = env->GetMethodID(cbClass, "onPropertyDouble", "(Ljava/lang/String;D)V");
    methods.onPropertyLong = env->GetMethodID(cbClass, "onPropertyLong", "(Ljava/lang/String;J)V");
    methods.onPropertyString = env->GetMethodID(cbClass, "onPropertyString", "(Ljava/lang/String;Ljava/lang/String;)V");
    methods.onTrackListJson = env->GetMethodID(cbClass, "onTrackListJson", "(Ljava/lang/String;)V");
    methods.onMpvEvent = env->GetMethodID(cbClass, "onMpvEvent", "(IILjava/lang/String;)V");
    env->DeleteLocalRef(cbClass);

    if (!methods.onPropertyFlag || !methods.onPropertyDouble || !methods.onPropertyLong ||
        !methods.onPropertyString || !methods.onTrackListJson || !methods.onMpvEvent) {
        LOGE("Missing required callback method IDs on MpvNativeCallback");
        return 0;
    }

    mpv_handle* ctx = mpv_create();
    if (ctx == nullptr) {
        LOGE("mpv_create() returned null");
        return 0;
    }

    if (configDir != nullptr) {
        const char* path = env->GetStringUTFChars(configDir, nullptr);
        if (path != nullptr) {
            mpv_set_option_string(ctx, "sub-fonts-dir", path);
            env->ReleaseStringUTFChars(configDir, path);
        }
    }
    mpv_set_option_string(ctx, "vo", "null");
    mpv_set_option_string(ctx, "gpu-context", "android");
    mpv_set_option_string(ctx, "opengl-es", "yes");
    mpv_set_option_string(ctx, "hwdec", "mediacodec");
    mpv_set_option_string(ctx, "video-sync", "audio");
    mpv_set_option_string(ctx, "ao", "audiotrack,opensles");
    mpv_set_option_string(ctx, "keep-open", "yes");
    mpv_set_option_string(ctx, "ytdl", "no");
    mpv_set_option_string(ctx, "force-window", "no");
    mpv_set_option_string(ctx, "config", "no");
    mpv_set_option_string(ctx, "load-scripts", "no");
    mpv_set_option_string(ctx, "sub-auto", "no");
    mpv_set_option_string(ctx, "sub-use-margins", "yes");
    mpv_set_option_string(ctx, "vd-lavc-film-grain", "cpu");
    mpv_set_option_string(ctx, "demuxer-lavf-o", "protocol_whitelist=[file,crypto,data,http,https,tcp,tls]");
    mpv_set_option_string(ctx, "tls-verify", "yes");
    mpv_set_option_string(ctx, "demuxer-max-bytes", "33554432");
    mpv_set_option_string(ctx, "demuxer-max-back-bytes", "16777216");
    mpv_set_option_string(ctx, "msg-level", "all=warn");

    if (mpv_initialize(ctx) < 0) {
        LOGE("mpv_initialize() failed");
        mpv_terminate_destroy(ctx);
        return 0;
    }

    const char* fastProfile[] = {"apply-profile", "fast", nullptr};
    mpv_command(ctx, fastProfile);
    mpv_request_log_messages(ctx, "error");
    mpv_observe_property(ctx, 1, "pause", MPV_FORMAT_FLAG);
    mpv_observe_property(ctx, 2, "paused-for-cache", MPV_FORMAT_FLAG);
    mpv_observe_property(ctx, 3, "eof-reached", MPV_FORMAT_FLAG);
    mpv_observe_property(ctx, 4, "seeking", MPV_FORMAT_FLAG);
    mpv_observe_property(ctx, 5, "duration", MPV_FORMAT_DOUBLE);
    mpv_observe_property(ctx, 6, "time-pos", MPV_FORMAT_DOUBLE);
    mpv_observe_property(ctx, 7, "demuxer-cache-time", MPV_FORMAT_DOUBLE);
    mpv_observe_property(ctx, 8, "speed", MPV_FORMAT_DOUBLE);
    mpv_observe_property(ctx, 9, "track-list", MPV_FORMAT_NONE);
    mpv_observe_property(ctx, 10, "video-params/w", MPV_FORMAT_INT64);
    mpv_observe_property(ctx, 11, "hwdec-current", MPV_FORMAT_STRING);
    mpv_observe_property(ctx, 12, "aid", MPV_FORMAT_STRING);
    mpv_observe_property(ctx, 13, "sid", MPV_FORMAT_STRING);
    mpv_observe_property(ctx, 14, "sub-text", MPV_FORMAT_STRING);
    mpv_observe_property(ctx, 15, "container-fps", MPV_FORMAT_DOUBLE);

    auto* instance = new StillMpvInstance();
    instance->ctx = ctx;
    instance->callbackRef = env->NewGlobalRef(callbackTarget);
    instance->methods = methods;
    instance->eventThread = std::thread(eventLoop, instance);

    return static_cast<jlong>(reinterpret_cast<intptr_t>(instance));
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nativeanime_alpha_MpvNative_nativeAttachSurface(JNIEnv* env, jclass /*clazz*/, jlong handle, jobject surface) {
    StillMpvInstance* instance = fromHandle(handle);
    if (instance == nullptr || surface == nullptr) return;

    std::lock_guard<std::mutex> apiLock(instance->apiMutex);
    std::lock_guard<std::mutex> surfaceLock(instance->surfaceMutex);
    if (instance->shuttingDown.load(std::memory_order_acquire) || instance->ctx == nullptr) return;

    jobject newRef = env->NewGlobalRef(surface);
    if (newRef == nullptr) return;

    jobject oldRef = instance->surfaceRef;
    instance->surfaceRef = newRef;

    int64_t wid = static_cast<int64_t>(reinterpret_cast<intptr_t>(newRef));
    mpv_set_property(instance->ctx, "wid", MPV_FORMAT_INT64, &wid);
    mpv_set_property_string(instance->ctx, "force-window", "yes");
    mpv_set_property_string(instance->ctx, "vo", "gpu-next");

    if (oldRef != nullptr) {
        env->DeleteGlobalRef(oldRef);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nativeanime_alpha_MpvNative_nativeDetachSurface(JNIEnv* env, jclass /*clazz*/, jlong handle) {
    StillMpvInstance* instance = fromHandle(handle);
    if (instance == nullptr) return;

    std::lock_guard<std::mutex> apiLock(instance->apiMutex);
    std::lock_guard<std::mutex> surfaceLock(instance->surfaceMutex);
    if (instance->ctx != nullptr) {
        mpv_set_property_string(instance->ctx, "vo", "null");
        mpv_set_property_string(instance->ctx, "force-window", "no");
        int64_t wid = 0;
        mpv_set_property(instance->ctx, "wid", MPV_FORMAT_INT64, &wid);
    }
    if (instance->surfaceRef != nullptr) {
        env->DeleteGlobalRef(instance->surfaceRef);
        instance->surfaceRef = nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nativeanime_alpha_MpvNative_nativeSetSurfaceSize(JNIEnv* /*env*/, jclass /*clazz*/, jlong handle, jint width, jint height) {
    StillMpvInstance* instance = fromHandle(handle);
    if (instance == nullptr || width <= 0 || height <= 0) return;

    std::lock_guard<std::mutex> lock(instance->apiMutex);
    if (instance->shuttingDown.load(std::memory_order_acquire) || instance->ctx == nullptr) return;

    char sizeBuf[48];
    std::snprintf(sizeBuf, sizeof(sizeBuf), "%dx%d", static_cast<int>(width), static_cast<int>(height));
    mpv_set_property_string(instance->ctx, "android-surface-size", sizeBuf);
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nativeanime_alpha_MpvNative_nativeCommand(JNIEnv* env, jclass /*clazz*/, jlong handle, jobjectArray args) {
    StillMpvInstance* instance = fromHandle(handle);
    if (instance == nullptr || args == nullptr) return -1;

    std::lock_guard<std::mutex> lock(instance->apiMutex);
    if (instance->shuttingDown.load(std::memory_order_acquire) || instance->ctx == nullptr) return -1;

    jsize len = env->GetArrayLength(args);
    std::vector<jstring> jStrings;
    std::vector<const char*> cStrings;
    jStrings.reserve(len);
    cStrings.reserve(len + 1);

    for (jsize i = 0; i < len; ++i) {
        auto jStr = static_cast<jstring>(env->GetObjectArrayElement(args, i));
        if (jStr == nullptr) continue;
        const char* utf = env->GetStringUTFChars(jStr, nullptr);
        jStrings.push_back(jStr);
        cStrings.push_back(utf ? utf : "");
    }
    cStrings.push_back(nullptr);

    int rc = mpv_command(instance->ctx, cStrings.data());

    for (size_t i = 0; i < jStrings.size(); ++i) {
        if (cStrings[i] != nullptr) {
            env->ReleaseStringUTFChars(jStrings[i], cStrings[i]);
        }
        env->DeleteLocalRef(jStrings[i]);
    }
    return rc;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nativeanime_alpha_MpvNative_nativeSetPropertyString(JNIEnv* env, jclass /*clazz*/, jlong handle, jstring name, jstring value) {
    StillMpvInstance* instance = fromHandle(handle);
    if (instance == nullptr || name == nullptr || value == nullptr) return -1;

    std::lock_guard<std::mutex> lock(instance->apiMutex);
    if (instance->shuttingDown.load(std::memory_order_acquire) || instance->ctx == nullptr) return -1;

    const char* cName = env->GetStringUTFChars(name, nullptr);
    const char* cValue = env->GetStringUTFChars(value, nullptr);
    int rc = (cName && cValue) ? mpv_set_property_string(instance->ctx, cName, cValue) : -1;
    if (cName) env->ReleaseStringUTFChars(name, cName);
    if (cValue) env->ReleaseStringUTFChars(value, cValue);
    return rc;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nativeanime_alpha_MpvNative_nativeSetPropertyDouble(JNIEnv* env, jclass /*clazz*/, jlong handle, jstring name, jdouble value) {
    StillMpvInstance* instance = fromHandle(handle);
    if (instance == nullptr || name == nullptr) return -1;

    std::lock_guard<std::mutex> lock(instance->apiMutex);
    if (instance->shuttingDown.load(std::memory_order_acquire) || instance->ctx == nullptr) return -1;

    const char* cName = env->GetStringUTFChars(name, nullptr);
    double val = static_cast<double>(value);
    int rc = cName ? mpv_set_property(instance->ctx, cName, MPV_FORMAT_DOUBLE, &val) : -1;
    if (cName) env->ReleaseStringUTFChars(name, cName);
    return rc;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_nativeanime_alpha_MpvNative_nativeSetPropertyFlag(JNIEnv* env, jclass /*clazz*/, jlong handle, jstring name, jboolean value) {
    StillMpvInstance* instance = fromHandle(handle);
    if (instance == nullptr || name == nullptr) return -1;

    std::lock_guard<std::mutex> lock(instance->apiMutex);
    if (instance->shuttingDown.load(std::memory_order_acquire) || instance->ctx == nullptr) return -1;

    const char* cName = env->GetStringUTFChars(name, nullptr);
    int flag = value ? 1 : 0;
    int rc = cName ? mpv_set_property(instance->ctx, cName, MPV_FORMAT_FLAG, &flag) : -1;
    if (cName) env->ReleaseStringUTFChars(name, cName);
    return rc;
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_nativeanime_alpha_MpvNative_nativeGetPropertyString(JNIEnv* env, jclass /*clazz*/, jlong handle, jstring name) {
    StillMpvInstance* instance = fromHandle(handle);
    if (instance == nullptr || name == nullptr) return nullptr;

    std::lock_guard<std::mutex> lock(instance->apiMutex);
    if (instance->shuttingDown.load(std::memory_order_acquire) || instance->ctx == nullptr) return nullptr;

    const char* cName = env->GetStringUTFChars(name, nullptr);
    if (!cName) return nullptr;
    char* val = mpv_get_property_string(instance->ctx, cName);
    env->ReleaseStringUTFChars(name, cName);
    if (val == nullptr) return nullptr;
    jstring result = env->NewStringUTF(val);
    mpv_free(val);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_nativeanime_alpha_MpvNative_nativeDestroy(JNIEnv* env, jclass /*clazz*/, jlong handle) {
    StillMpvInstance* instance = fromHandle(handle);
    if (instance == nullptr) return;

    instance->shuttingDown.store(true, std::memory_order_release);
    {
        std::lock_guard<std::mutex> apiLock(instance->apiMutex);
        std::lock_guard<std::mutex> surfaceLock(instance->surfaceMutex);
        if (instance->ctx != nullptr) {
            mpv_set_property_string(instance->ctx, "vo", "null");
            mpv_set_property_string(instance->ctx, "force-window", "no");
            int64_t wid = 0;
            mpv_set_property(instance->ctx, "wid", MPV_FORMAT_INT64, &wid);
        }
        if (instance->surfaceRef != nullptr) {
            env->DeleteGlobalRef(instance->surfaceRef);
            instance->surfaceRef = nullptr;
        }
    }

    if (instance->ctx != nullptr) {
        const char* quitCmd[] = {"quit", nullptr};
        mpv_command_async(instance->ctx, 0, quitCmd);
        mpv_wakeup(instance->ctx);
    }

    if (instance->eventThread.joinable()) {
        instance->eventThread.join();
    }

    if (instance->ctx != nullptr) {
        mpv_terminate_destroy(instance->ctx);
        instance->ctx = nullptr;
    }

    if (instance->callbackRef != nullptr) {
        env->DeleteGlobalRef(instance->callbackRef);
        instance->callbackRef = nullptr;
    }

    delete instance;
}
