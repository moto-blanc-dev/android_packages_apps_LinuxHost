// Copyright (C) 2026 Mainline Linux Android Bridge Project
// SPDX-License-Identifier: Apache-2.0

#include <android/log.h>
#include <android/native_window_jni.h>
#include <android/surface_control.h>
#include <android/surface_control_jni.h>
#include <jni.h>

#include <memory>
#include <mutex>
#include <string>

#include "wm_socket_client.h"

#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

JavaVM* gJvm = nullptr;
std::mutex gClientMutex;
std::shared_ptr<linuxhost::WmSocketClient> gClient;

std::shared_ptr<linuxhost::WmSocketClient> getClient() {
    std::lock_guard<std::mutex> lock(gClientMutex);
    return gClient;
}

}  // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    gJvm = vm;
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_android_linuxhost_NativeWmBridge_nativeStart(JNIEnv* env, jclass /*clazz*/,
                                                    jstring jSocketPath, jobject callback) {
    if (!gJvm || !callback) {
        ALOGE("nativeStart: invalid JVM or callback");
        return JNI_FALSE;
    }

    jclass cbClass = env->GetObjectClass(callback);
    jmethodID onEventMid = env->GetMethodID(cbClass, "onNativeEvent", "([B)V");
    jmethodID onConnMid = env->GetMethodID(cbClass, "onConnectionChanged", "(Z)V");
    env->DeleteLocalRef(cbClass);

    if (!onEventMid || !onConnMid) {
        ALOGE("nativeStart: callback methods not found");
        return JNI_FALSE;
    }

    std::string sockPath;
    if (jSocketPath) {
        const char* chars = env->GetStringUTFChars(jSocketPath, nullptr);
        if (chars) {
            sockPath.assign(chars);
            env->ReleaseStringUTFChars(jSocketPath, chars);
        }
    }

    jobject globalCb = env->NewGlobalRef(callback);
    if (!globalCb) {
        return JNI_FALSE;
    }

    std::shared_ptr<linuxhost::WmSocketClient> oldClient;
    auto newClient = std::make_shared<linuxhost::WmSocketClient>(gJvm, globalCb, onEventMid, onConnMid);
    newClient->initRegistry();
    newClient->start(sockPath);

    {
        std::lock_guard<std::mutex> lock(gClientMutex);
        oldClient = std::move(gClient);
        gClient = newClient;
    }
    if (oldClient) {
        oldClient->stop();
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_android_linuxhost_NativeWmBridge_nativeStop(JNIEnv* /*env*/, jclass /*clazz*/) {
    std::shared_ptr<linuxhost::WmSocketClient> oldClient;
    {
        std::lock_guard<std::mutex> lock(gClientMutex);
        oldClient = std::move(gClient);
    }
    if (oldClient) {
        oldClient->stop();
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_android_linuxhost_NativeWmBridge_nativeIsConnected(JNIEnv* /*env*/, jclass /*clazz*/) {
    auto client = getClient();
    return (client && client->isConnected()) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_android_linuxhost_NativeWmBridge_nativeSendJsonBytes(JNIEnv* env, jclass /*clazz*/,
                                                            jbyteArray jUtf8Bytes) {
    auto client = getClient();
    if (!client || !jUtf8Bytes) return JNI_FALSE;

    const jsize len = env->GetArrayLength(jUtf8Bytes);
    if (len <= 0 || static_cast<uint32_t>(len) > LINUX_WM_MAX_PAYLOAD) {
        return JNI_FALSE;
    }
    std::string payload(static_cast<size_t>(len), '\0');
    env->GetByteArrayRegion(jUtf8Bytes, 0, len, reinterpret_cast<jbyte*>(payload.data()));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return JNI_FALSE;
    }

    return client->sendFrame(payload, nullptr, 0) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_android_linuxhost_NativeWmBridge_nativeAttachSurface(JNIEnv* env, jclass /*clazz*/,
                                                            jint winId, jint popupId,
                                                            jobject surfaceControlObj,
                                                            jint width, jint height,
                                                            jboolean opaque, jstring jDebugName) {
    auto client = getClient();
    if (!client || !client->registry() || !surfaceControlObj) {
        return JNI_FALSE;
    }

    ASurfaceControl* parentSc = ASurfaceControl_fromJava(env, surfaceControlObj);
    if (!parentSc) {
        ALOGE("ASurfaceControl_fromJava failed for win=%d popup=%d", winId, popupId);
        return JNI_FALSE;
    }

    std::string debugName = "LinuxHost";
    if (jDebugName) {
        const char* chars = env->GetStringUTFChars(jDebugName, nullptr);
        if (chars) {
            debugName.assign(chars);
            env->ReleaseStringUTFChars(jDebugName, chars);
        }
    }

    const bool ok = client->registry()->attachOrResize(
            static_cast<uint32_t>(winId), static_cast<uint32_t>(popupId), parentSc,
            width > 0 ? static_cast<uint32_t>(width) : 0u,
            height > 0 ? static_cast<uint32_t>(height) : 0u, opaque == JNI_TRUE, debugName.c_str(),
            client->connectionSeq());

    ASurfaceControl_release(parentSc);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_android_linuxhost_NativeWmBridge_nativeResizeSurface(JNIEnv* /*env*/, jclass /*clazz*/,
                                                            jint winId, jint popupId,
                                                            jint width, jint height) {
    auto client = getClient();
    if (!client || !client->registry() || width <= 0 || height <= 0) {
        return JNI_FALSE;
    }
    return client->registry()->resize(static_cast<uint32_t>(winId), static_cast<uint32_t>(popupId),
                                      static_cast<uint32_t>(width), static_cast<uint32_t>(height),
                                      client->connectionSeq())
                   ? JNI_TRUE
                   : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_android_linuxhost_NativeWmBridge_nativeDetachSurface(JNIEnv* /*env*/, jclass /*clazz*/,
                                                            jint winId, jint popupId,
                                                            jboolean sendUnregister) {
    auto client = getClient();
    if (!client || !client->registry()) {
        return;
    }
    client->registry()->detach(static_cast<uint32_t>(winId), static_cast<uint32_t>(popupId),
                               sendUnregister == JNI_TRUE);
}
