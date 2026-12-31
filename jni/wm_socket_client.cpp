// Copyright (C) 2026 Mainline Linux Android Bridge Project
// SPDX-License-Identifier: Apache-2.0

#include "wm_socket_client.h"

#include <android/log.h>
#include <poll.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#include <cerrno>
#include <chrono>
#include <cinttypes>
#include <cstring>

#include "json_min.h"
#include "linux_wm_proto.h"

#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define ALOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace linuxhost {

WmSocketClient::WmSocketClient(JavaVM* jvm, jobject callbackGlobalRef, jmethodID onEventMethod,
                               jmethodID onConnChangedMethod)
    : jvm_(jvm),
      callbackRef_(callbackGlobalRef),
      onEventMethod_(onEventMethod),
      onConnChangedMethod_(onConnChangedMethod) {}

WmSocketClient::~WmSocketClient() {
    stop();
    if (registry_) {
        registry_->clearAll();
    }
    if (jvm_ && callbackRef_) {
        JNIEnv* env = nullptr;
        bool attached = false;
        if (jvm_->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_EDETACHED) {
            if (jvm_->AttachCurrentThread(&env, nullptr) == JNI_OK) {
                attached = true;
            }
        }
        if (env) {
            env->DeleteGlobalRef(callbackRef_);
            callbackRef_ = nullptr;
        }
        if (attached) {
            jvm_->DetachCurrentThread();
        }
    }
}

void WmSocketClient::initRegistry() {
    registry_ = std::make_shared<SwapchainRegistry>(weak_from_this());
}

bool WmSocketClient::start(const std::string& socketPath) {
    if (running_.exchange(true)) {
        return true;
    }
    socketPath_ = socketPath.empty() ? LINUX_WM_DEFAULT_SOCKET_PATH : socketPath;
    readerThread_ = std::thread(&WmSocketClient::ioLoop, this);
    return true;
}

void WmSocketClient::stop() {
    if (!running_.exchange(false)) {
        return;
    }
    closeSocket();
    if (readerThread_.joinable()) {
        readerThread_.join();
    }
}

void WmSocketClient::closeSocket() {
    int fdToClose = -1;
    {
        std::lock_guard<std::mutex> lock(sockMutex_);
        fdToClose = sockFd_;
        sockFd_ = -1;
    }
    connected_.store(false, std::memory_order_release);
    if (fdToClose >= 0) {
        ::shutdown(fdToClose, SHUT_RDWR);
        ::close(fdToClose);
    }
}

bool WmSocketClient::connectOnce() {
    UniqueFd fd(::socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0));
    if (!fd.valid()) {
        ALOGE("socket(AF_UNIX) failed: %s", std::strerror(errno));
        return false;
    }

    struct sockaddr_un addr{};
    addr.sun_family = AF_UNIX;
    if (socketPath_.size() >= sizeof(addr.sun_path)) {
        ALOGE("Socket path too long: %s", socketPath_.c_str());
        return false;
    }
    std::memcpy(addr.sun_path, socketPath_.data(), socketPath_.size());

    if (::connect(fd.get(), reinterpret_cast<struct sockaddr*>(&addr), sizeof(addr)) != 0) {
        return false;
    }

    {
        std::lock_guard<std::mutex> lock(sockMutex_);
        if (!running_.load(std::memory_order_acquire)) {
            return false;
        }
        sockFd_ = fd.release();
    }
    connectionSeq_.fetch_add(1, std::memory_order_acq_rel);
    connected_.store(true, std::memory_order_release);
    ALOGI("Connected to %s (seq=%" PRIu64 ")", socketPath_.c_str(), connectionSeq_.load());
    return true;
}

bool WmSocketClient::sendFrame(const std::string& json, const int* fds, size_t fdCount) {
    if (json.empty() || json.size() > LINUX_WM_MAX_PAYLOAD || fdCount > LINUX_WM_MAX_FDS) {
        ALOGE("sendFrame invalid args: len=%zu fdCount=%zu", json.size(), fdCount);
        return false;
    }

    std::lock_guard<std::mutex> sendLock(sendMutex_);
    int fd = -1;
    {
        std::lock_guard<std::mutex> sockLock(sockMutex_);
        fd = sockFd_;
    }
    if (fd < 0) {
        return false;
    }

    uint8_t header[LINUX_WM_FRAME_HEADER_SIZE];
    linux_wm_put_le32(header, static_cast<uint32_t>(json.size()));

    // First sendmsg carries header + payload + optional SCM_RIGHTS atomically.
    struct iovec iov[2];
    iov[0].iov_base = header;
    iov[0].iov_len = sizeof(header);
    iov[1].iov_base = const_cast<char*>(json.data());
    iov[1].iov_len = json.size();

    alignas(struct cmsghdr) char cmsgBuf[CMSG_SPACE(sizeof(int) * LINUX_WM_MAX_FDS)] = {};
    struct msghdr msg{};
    msg.msg_iov = iov;
    msg.msg_iovlen = 2;

    if (fdCount > 0 && fds != nullptr) {
        msg.msg_control = cmsgBuf;
        msg.msg_controllen = CMSG_SPACE(sizeof(int) * fdCount);
        struct cmsghdr* cmsg = CMSG_FIRSTHDR(&msg);
        cmsg->cmsg_level = SOL_SOCKET;
        cmsg->cmsg_type = SCM_RIGHTS;
        cmsg->cmsg_len = CMSG_LEN(sizeof(int) * fdCount);
        std::memcpy(CMSG_DATA(cmsg), fds, sizeof(int) * fdCount);
    }

    const size_t totalBytes = sizeof(header) + json.size();
    ssize_t sent = -1;
    do {
        sent = ::sendmsg(fd, &msg, MSG_NOSIGNAL);
    } while (sent < 0 && errno == EINTR);

    if (sent <= 0) {
        ALOGW("sendmsg failed (%s), closing connection", std::strerror(errno));
        closeSocket();
        return false;
    }

    size_t offset = static_cast<size_t>(sent);
    while (offset < totalBytes) {
        const uint8_t* ptr = nullptr;
        size_t chunkLen = 0;
        if (offset < sizeof(header)) {
            ptr = header + offset;
            chunkLen = sizeof(header) - offset;
        } else {
            size_t payloadOff = offset - sizeof(header);
            ptr = reinterpret_cast<const uint8_t*>(json.data()) + payloadOff;
            chunkLen = json.size() - payloadOff;
        }
        ssize_t n = -1;
        do {
            n = ::send(fd, ptr, chunkLen, MSG_NOSIGNAL);
        } while (n < 0 && errno == EINTR);
        if (n <= 0) {
            ALOGW("send continuation failed (%s), closing connection", std::strerror(errno));
            closeSocket();
            return false;
        }
        offset += static_cast<size_t>(n);
    }
    return true;
}

void WmSocketClient::notifyConnectionChanged(JNIEnv* env, bool connected) {
    if (!env || !callbackRef_ || !onConnChangedMethod_) return;
    env->CallVoidMethod(callbackRef_, onConnChangedMethod_, connected ? JNI_TRUE : JNI_FALSE);
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
}

void WmSocketClient::dispatchJsonEvent(JNIEnv* env, const std::string& json) {
    if (!env || !callbackRef_ || !onEventMethod_) return;
    // Pass raw UTF-8 bytes rather than NewStringUTF (Modified UTF-8), so 4-byte
    // UTF-8 codepoints (emoji in window titles, clipboard, IME) never abort ART.
    const jsize len = static_cast<jsize>(json.size());
    jbyteArray jbytes = env->NewByteArray(len);
    if (!jbytes) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return;
    }
    if (len > 0) {
        env->SetByteArrayRegion(jbytes, 0, len, reinterpret_cast<const jbyte*>(json.data()));
    }
    env->CallVoidMethod(callbackRef_, onEventMethod_, jbytes);
    env->DeleteLocalRef(jbytes);
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
}

bool WmSocketClient::processRxBuffer(JNIEnv* env, std::vector<uint8_t>& rxBuf,
                                     std::deque<UniqueFd>& rxFds) {
    while (rxBuf.size() >= LINUX_WM_FRAME_HEADER_SIZE) {
        const uint32_t payloadLen = linux_wm_get_le32(rxBuf.data());
        if (payloadLen == 0 || payloadLen > LINUX_WM_MAX_PAYLOAD) {
            ALOGE("Protocol error: invalid payload_len=%u", payloadLen);
            return false;
        }
        const size_t frameSize = LINUX_WM_FRAME_HEADER_SIZE + static_cast<size_t>(payloadLen);
        if (rxBuf.size() < frameSize) {
            break;
        }

        std::string json(reinterpret_cast<const char*>(rxBuf.data() + LINUX_WM_FRAME_HEADER_SIZE),
                         payloadLen);
        rxBuf.erase(rxBuf.begin(), rxBuf.begin() + static_cast<std::ptrdiff_t>(frameSize));

        uint64_t fdCount64 = 0;
        if (!json_min::getUint64(json, "fd_count", fdCount64)) {
            fdCount64 = 0;
        }
        if (fdCount64 > LINUX_WM_MAX_FDS) {
            ALOGE("Protocol error: fd_count=%" PRIu64 " exceeds max", fdCount64);
            return false;
        }
        const size_t fdCount = static_cast<size_t>(fdCount64);
        if (rxFds.size() < fdCount) {
            ALOGE("Protocol error: expected %zu FDs, only %zu in FIFO", fdCount, rxFds.size());
            return false;
        }

        std::vector<UniqueFd> msgFds;
        msgFds.reserve(fdCount);
        for (size_t i = 0; i < fdCount; ++i) {
            msgFds.push_back(std::move(rxFds.front()));
            rxFds.pop_front();
        }

        std::string msgType;
        if (!json_min::getString(json, "type", msgType)) {
            ALOGW("Ignoring message without type field");
            continue;
        }

        if (msgType == LINUX_WM_MSG_FRAME_READY) {
            uint64_t winId = 0;
            uint64_t popupId = 0;
            uint64_t generation = 0;
            uint64_t slot = 0;
            uint64_t width = 0;
            uint64_t height = 0;
            bool hasFence = false;
            json_min::getUint64(json, "win_id", winId);
            json_min::getUint64(json, "popup_id", popupId);
            json_min::getUint64(json, "generation", generation);
            json_min::getUint64(json, "slot", slot);
            json_min::getUint64(json, "width", width);
            json_min::getUint64(json, "height", height);
            json_min::getBool(json, "has_fence", hasFence);

            UniqueFd acquireFence;
            if (hasFence && !msgFds.empty()) {
                acquireFence = std::move(msgFds[0]);
            }
            if (registry_) {
                const bool firstFrame = registry_->presentFrame(
                        static_cast<uint32_t>(winId),
                        static_cast<uint32_t>(popupId),
                        static_cast<uint32_t>(generation),
                        static_cast<uint32_t>(slot),
                        static_cast<uint32_t>(width),
                        static_cast<uint32_t>(height),
                        std::move(acquireFence));
                if (firstFrame) {
                    char evt[96];
                    std::snprintf(evt, sizeof(evt),
                                  "{\"type\":\"first_frame_presented\",\"win_id\":%" PRIu64 "}",
                                  winId);
                    dispatchJsonEvent(env, evt);
                }
            }
        } else {
            // Any unexpected FDs in msgFds are closed automatically by UniqueFd destructor.
            dispatchJsonEvent(env, json);
        }
    }
    return true;
}

void WmSocketClient::ioLoop() {
    JNIEnv* env = nullptr;
    if (jvm_->AttachCurrentThread(&env, nullptr) != JNI_OK || !env) {
        ALOGE("Failed to attach WmSocketClient thread to JVM");
        return;
    }

    int backoffMs = 200;
    std::vector<uint8_t> rxBuf;
    rxBuf.reserve(8192);
    std::deque<UniqueFd> rxFds;

    while (running_.load(std::memory_order_acquire)) {
        if (!connectOnce()) {
            // Sleep in short slices so stop() wakes promptly.
            int slept = 0;
            while (slept < backoffMs && running_.load(std::memory_order_acquire)) {
                std::this_thread::sleep_for(std::chrono::milliseconds(50));
                slept += 50;
            }
            backoffMs = std::min(backoffMs * 2, 2000);
            continue;
        }

        backoffMs = 200;
        rxBuf.clear();
        rxFds.clear();
        notifyConnectionChanged(env, true);

        uint8_t chunk[8192];
        alignas(struct cmsghdr) char cmsgBuf[CMSG_SPACE(sizeof(int) * 32)];

        while (running_.load(std::memory_order_acquire)) {
            int fd = -1;
            {
                std::lock_guard<std::mutex> lock(sockMutex_);
                fd = sockFd_;
            }
            if (fd < 0) break;

            struct iovec iov{};
            iov.iov_base = chunk;
            iov.iov_len = sizeof(chunk);

            struct msghdr msg{};
            msg.msg_iov = &iov;
            msg.msg_iovlen = 1;
            msg.msg_control = cmsgBuf;
            msg.msg_controllen = sizeof(cmsgBuf);

            ssize_t n = ::recvmsg(fd, &msg, MSG_CMSG_CLOEXEC);
            if (n < 0) {
                if (errno == EINTR) continue;
                ALOGW("recvmsg error: %s", std::strerror(errno));
                break;
            }
            if (n == 0) {
                ALOGI("Peer closed linux-wm.sock");
                break;
            }

            if (msg.msg_flags & MSG_CTRUNC) {
                ALOGE("Control message truncated (MSG_CTRUNC), dropping connection");
                break;
            }

            for (struct cmsghdr* cmsg = CMSG_FIRSTHDR(&msg); cmsg != nullptr;
                 cmsg = CMSG_NXTHDR(&msg, cmsg)) {
                if (cmsg->cmsg_level == SOL_SOCKET && cmsg->cmsg_type == SCM_RIGHTS) {
                    const size_t dataLen = cmsg->cmsg_len - CMSG_LEN(0);
                    const size_t count = dataLen / sizeof(int);
                    const int* fds = reinterpret_cast<const int*>(CMSG_DATA(cmsg));
                    for (size_t i = 0; i < count; ++i) {
                        rxFds.emplace_back(fds[i]);
                    }
                }
            }

            rxBuf.insert(rxBuf.end(), chunk, chunk + n);
            if (!processRxBuffer(env, rxBuf, rxFds)) {
                break;
            }
        }

        // Clean up any remaining buffered FDs to guarantee zero FD leaks.
        rxFds.clear();
        rxBuf.clear();
        closeSocket();
        if (registry_) {
            registry_->onSocketDisconnected();
        }
        notifyConnectionChanged(env, false);
    }

    jvm_->DetachCurrentThread();
}

}  // namespace linuxhost
