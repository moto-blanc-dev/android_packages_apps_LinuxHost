// Copyright (C) 2026 Mainline Linux Android Bridge Project
// SPDX-License-Identifier: Apache-2.0

#pragma once

#include <jni.h>

#include <atomic>
#include <cstdint>
#include <deque>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "fd_utils.h"
#include "swapchain_renderer.h"

namespace linuxhost {

class WmSocketClient : public std::enable_shared_from_this<WmSocketClient> {
public:
    WmSocketClient(JavaVM* jvm, jobject callbackGlobalRef, jmethodID onEventMethod,
                   jmethodID onConnChangedMethod);
    ~WmSocketClient();

    void initRegistry();

    bool start(const std::string& socketPath);
    void stop();
    bool isConnected() const { return connected_.load(std::memory_order_acquire); }
    uint64_t connectionSeq() const { return connectionSeq_.load(std::memory_order_acquire); }

    bool sendFrame(const std::string& json, const int* fds, size_t fdCount);

    std::shared_ptr<SwapchainRegistry> registry() const { return registry_; }

private:
    void ioLoop();
    bool connectOnce();
    void closeSocket();
    void notifyConnectionChanged(JNIEnv* env, bool connected);
    void dispatchJsonEvent(JNIEnv* env, const std::string& json);
    bool processRxBuffer(JNIEnv* env, std::vector<uint8_t>& rxBuf, std::deque<UniqueFd>& rxFds);

    JavaVM* jvm_ = nullptr;
    jobject callbackRef_ = nullptr;
    jmethodID onEventMethod_ = nullptr;
    jmethodID onConnChangedMethod_ = nullptr;

    std::string socketPath_;
    std::atomic<bool> running_{false};
    std::atomic<bool> connected_{false};
    std::atomic<uint64_t> connectionSeq_{0};

    std::mutex sockMutex_;
    std::mutex sendMutex_;
    int sockFd_ = -1;

    std::thread readerThread_;
    std::shared_ptr<SwapchainRegistry> registry_;
};

}  // namespace linuxhost
