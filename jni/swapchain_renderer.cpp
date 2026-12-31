// Copyright (C) 2026 Mainline Linux Android Bridge Project
// SPDX-License-Identifier: Apache-2.0

#include "swapchain_renderer.h"

#include <android/data_space.h>
#include <android/log.h>
#include <cros_gralloc/cros_gralloc_handle.h>
#include <fcntl.h>
#include <vndk/hardware_buffer.h>

#include <algorithm>
#include <cinttypes>
#include <cstdio>
#include <cstring>

#include "wm_socket_client.h"

#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define ALOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace linuxhost {

namespace {

constexpr uint32_t kDefaultTripleBufferSlots = 3u;

struct ReleaseContext {
    std::weak_ptr<WmSocketClient> client;
    uint32_t winId = 0;
    uint32_t popupId = 0;
    uint32_t generation = 0;
    uint32_t slot = 0;
    AHardwareBuffer* buffer = nullptr;
};

bool validateCrosGrallocHandle(const native_handle_t* nh, cros_gralloc_handle_t& outHandle) {
    if (!nh) {
        ALOGE("AHardwareBuffer_getNativeHandle returned null");
        return false;
    }
    const size_t expectedSize = sizeof(struct cros_gralloc_handle);
    const size_t actualSize =
            sizeof(native_handle_t) +
            sizeof(int) * static_cast<size_t>(nh->numFds + nh->numInts);
    if (actualSize != expectedSize) {
        ALOGE("Unexpected gralloc handle layout: actual=%zu expected=%zu (numFds=%d numInts=%d)",
              actualSize, expectedSize, nh->numFds, nh->numInts);
        return false;
    }
    auto ch = reinterpret_cast<cros_gralloc_handle_t>(nh);
    if (nh->numFds < 1 || ch->fds[0] < 0 || ::fcntl(ch->fds[0], F_GETFD) == -1) {
        ALOGE("Invalid cros_gralloc dmabuf fd=%d numFds=%d", ch->fds[0], nh->numFds);
        return false;
    }
    outHandle = ch;
    return true;
}

AHardwareBuffer* allocateSwapchainBuffer(uint32_t width, uint32_t height) {
    AHardwareBuffer_Desc desc{};
    desc.width = width;
    desc.height = height;
    desc.layers = 1;
    desc.format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
    desc.usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                 AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT |
                 AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY;

    AHardwareBuffer* buf = nullptr;
    int rc = AHardwareBuffer_allocate(&desc, &buf);
    if (rc != 0 || !buf) {
        ALOGW("AHardwareBuffer_allocate with COMPOSER_OVERLAY failed (%d) for %ux%u, retrying without overlay",
              rc, width, height);
        desc.usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                     AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT;
        rc = AHardwareBuffer_allocate(&desc, &buf);
        if (rc != 0 || !buf) {
            ALOGE("AHardwareBuffer_allocate failed (%d) for %ux%u", rc, width, height);
            return nullptr;
        }
    }
    return buf;
}

}  // namespace

SwapchainSet::~SwapchainSet() {
    for (uint32_t i = 0; i < LINUX_WM_MAX_SWAPCHAIN_SLOTS; ++i) {
        if (buffers[i]) {
            AHardwareBuffer_release(buffers[i]);
            buffers[i] = nullptr;
        }
    }
}

SwapchainRegistry::SwapchainRegistry(std::weak_ptr<WmSocketClient> client)
    : client_(std::move(client)) {}

SwapchainRegistry::~SwapchainRegistry() {
    clearAll();
}

void SwapchainRegistry::hideAndReleaseControl(ASurfaceControl* sc) {
    if (!sc) return;
    ASurfaceTransaction* tx = ASurfaceTransaction_create();
    ASurfaceTransaction_setVisibility(tx, sc, ASURFACE_TRANSACTION_VISIBILITY_HIDE);
    ASurfaceTransaction_reparent(tx, sc, nullptr);
    ASurfaceTransaction_apply(tx);
    ASurfaceTransaction_delete(tx);
    ASurfaceControl_release(sc);
}

bool SwapchainRegistry::attachOrResize(uint32_t winId, uint32_t popupId, ASurfaceControl* parentSc,
                                       uint32_t width, uint32_t height, bool opaque,
                                       const char* debugName, uint64_t connectionSeq) {
    if (!parentSc) {
        ALOGE("attachOrResize: null parent ASurfaceControl for win=%u popup=%u", winId, popupId);
        return false;
    }

    ASurfaceControl* newChild = ASurfaceControl_create(parentSc, debugName ? debugName : "LinuxHost");
    if (!newChild) {
        ALOGE("ASurfaceControl_create failed for win=%u popup=%u", winId, popupId);
        return false;
    }

    ASurfaceControl* oldChild = nullptr;
    ASurfaceControl* initRef = nullptr;
    std::string registerJson;
    std::vector<UniqueFd> sendFds;
    bool needSend = false;

    {
        std::unique_lock<std::mutex> lock(mutex_);
        const uint64_t key = makeKey(winId, popupId);
        auto& entry = surfaces_[key];
        oldChild = entry.childSc;
        entry.winId = winId;
        entry.popupId = popupId;
        entry.childSc = newChild;
        entry.opaque = opaque;

        if (width > 0 && height > 0) {
            if (!allocateAndRegisterLocked(entry, width, height, connectionSeq, registerJson,
                                           sendFds)) {
                entry.childSc = nullptr;
                surfaces_.erase(key);
                lock.unlock();
                hideAndReleaseControl(newChild);
                hideAndReleaseControl(oldChild);
                return false;
            }
            needSend = true;
        }
        initRef = newChild;
        ASurfaceControl_acquire(initRef);
    }

    if (oldChild) {
        hideAndReleaseControl(oldChild);
    }

    // Configure initial surface control properties using acquired local ref.
    ASurfaceTransaction* tx = ASurfaceTransaction_create();
    ASurfaceTransaction_setPosition(tx, initRef, 0, 0);
    ASurfaceTransaction_setScale(tx, initRef, 1.0f, 1.0f);
    ASurfaceTransaction_setZOrder(tx, initRef, 0);
    ASurfaceTransaction_setBufferDataSpace(tx, initRef, ADATASPACE_SRGB);
    ASurfaceTransaction_setBufferTransparency(
            tx, initRef,
            opaque ? ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE
                   : ASURFACE_TRANSACTION_TRANSPARENCY_TRANSLUCENT);
    if (width > 0 && height > 0) {
        ARect crop{0, 0, static_cast<int32_t>(width), static_cast<int32_t>(height)};
        ASurfaceTransaction_setCrop(tx, initRef, crop);
    }
    ASurfaceTransaction_setVisibility(tx, initRef, ASURFACE_TRANSACTION_VISIBILITY_SHOW);
    ASurfaceTransaction_apply(tx);
    ASurfaceTransaction_delete(tx);
    ASurfaceControl_release(initRef);

    if (needSend) {
        if (auto client = client_.lock()) {
            std::vector<int> rawFds;
            rawFds.reserve(sendFds.size());
            for (const auto& fd : sendFds) {
                rawFds.push_back(fd.get());
            }
            if (!client->sendFrame(registerJson, rawFds.data(), rawFds.size())) {
                ALOGW("Failed to send register_swapchain for win=%u popup=%u", winId, popupId);
                std::lock_guard<std::mutex> lock(mutex_);
                auto it = surfaces_.find(makeKey(winId, popupId));
                if (it != surfaces_.end()) it->second.registeredConnSeq = 0;
                return false;
            }
        }
    }
    return true;
}

bool SwapchainRegistry::resize(uint32_t winId, uint32_t popupId, uint32_t width, uint32_t height,
                               uint64_t connectionSeq) {
    if (width == 0 || height == 0) return false;

    std::string registerJson;
    std::vector<UniqueFd> sendFds;
    ASurfaceControl* childRef = nullptr;

    {
        std::lock_guard<std::mutex> lock(mutex_);
        const uint64_t key = makeKey(winId, popupId);
        auto it = surfaces_.find(key);
        if (it == surfaces_.end() || !it->second.childSc) {
            return false;
        }
        auto& entry = it->second;
        if (entry.swapchain && entry.swapchain->width == width &&
            entry.swapchain->height == height && entry.registeredConnSeq == connectionSeq &&
            connectionSeq != 0) {
            return true;
        }
        if (!allocateAndRegisterLocked(entry, width, height, connectionSeq, registerJson,
                                       sendFds)) {
            return false;
        }
        childRef = entry.childSc;
        ASurfaceControl_acquire(childRef);
    }

    if (childRef) {
        ASurfaceTransaction* tx = ASurfaceTransaction_create();
        ARect crop{0, 0, static_cast<int32_t>(width), static_cast<int32_t>(height)};
        ASurfaceTransaction_setCrop(tx, childRef, crop);
        ASurfaceTransaction_apply(tx);
        ASurfaceTransaction_delete(tx);
        ASurfaceControl_release(childRef);
    }

    if (auto client = client_.lock()) {
        std::vector<int> rawFds;
        rawFds.reserve(sendFds.size());
        for (const auto& fd : sendFds) {
            rawFds.push_back(fd.get());
        }
        if (!client->sendFrame(registerJson, rawFds.data(), rawFds.size())) {
            ALOGW("Failed to send resized register_swapchain for win=%u popup=%u", winId, popupId);
            std::lock_guard<std::mutex> lock(mutex_);
            auto it = surfaces_.find(makeKey(winId, popupId));
            if (it != surfaces_.end()) it->second.registeredConnSeq = 0;
            return false;
        }
    }
    return true;
}

bool SwapchainRegistry::allocateAndRegisterLocked(SurfaceEntry& entry, uint32_t width,
                                                  uint32_t height, uint64_t connectionSeq,
                                                  std::string& outJson,
                                                  std::vector<UniqueFd>& outSendFds) {
    auto newSet = std::make_shared<SwapchainSet>();
    newSet->width = width;
    newSet->height = height;

    // Allocate slot 0 first to inspect num_planes and respect LINUX_WM_MAX_FDS (8).
    AHardwareBuffer* firstBuf = allocateSwapchainBuffer(width, height);
    if (!firstBuf) return false;

    cros_gralloc_handle_t firstCh = nullptr;
    if (!validateCrosGrallocHandle(AHardwareBuffer_getNativeHandle(firstBuf), firstCh)) {
        AHardwareBuffer_release(firstBuf);
        return false;
    }

    const uint32_t firstPlanes =
            std::clamp<uint32_t>(firstCh->num_planes, 1u, LINUX_WM_MAX_DMABUF_PLANES);
    uint32_t slotCount = kDefaultTripleBufferSlots;
    while (slotCount > 1 && slotCount * firstPlanes > LINUX_WM_MAX_FDS) {
        --slotCount;
    }

    newSet->buffers[0] = firstBuf;
    newSet->slotCount = 1;

    for (uint32_t i = 1; i < slotCount; ++i) {
        AHardwareBuffer* buf = allocateSwapchainBuffer(width, height);
        if (!buf) {
            return false;
        }
        newSet->buffers[i] = buf;
        newSet->slotCount = i + 1;
    }

    const uint32_t gen = ++nextGeneration_;
    newSet->generation = gen;

    outSendFds.clear();
    outSendFds.reserve(slotCount * firstPlanes);

    std::string slotsJson;
    slotsJson.reserve(512);

    for (uint32_t i = 0; i < slotCount; ++i) {
        cros_gralloc_handle_t ch = nullptr;
        if (!validateCrosGrallocHandle(AHardwareBuffer_getNativeHandle(newSet->buffers[i]), ch)) {
            outSendFds.clear();
            return false;
        }
        const uint32_t planes =
                std::clamp<uint32_t>(ch->num_planes, 1u, LINUX_WM_MAX_DMABUF_PLANES);
        if (outSendFds.size() + planes > LINUX_WM_MAX_FDS) {
            ALOGE("Total DMA-BUF FDs exceed LINUX_WM_MAX_FDS (%u)", LINUX_WM_MAX_FDS);
            outSendFds.clear();
            return false;
        }

        if (i > 0) slotsJson.push_back(',');
        char slotBuf[320];
        std::snprintf(slotBuf, sizeof(slotBuf),
                      "{\"slot\":%u,\"drm_fourcc\":%u,\"stride\":%u,\"offset\":%u,\"modifier\":%" PRIu64,
                      i, ch->format, ch->strides[0], ch->offsets[0],
                      static_cast<uint64_t>(ch->format_modifier));
        slotsJson.append(slotBuf);

        if (planes > 1) {
            slotsJson.append(",\"planes\":[");
            for (uint32_t p = 0; p < planes; ++p) {
                if (p > 0) slotsJson.push_back(',');
                char pbuf[96];
                std::snprintf(pbuf, sizeof(pbuf), "{\"stride\":%u,\"offset\":%u}",
                              ch->strides[p], ch->offsets[p]);
                slotsJson.append(pbuf);
                int srcFd = (p < static_cast<uint32_t>(ch->numFds) && ch->fds[p] >= 0)
                                    ? ch->fds[p]
                                    : ch->fds[0];
                UniqueFd dupFd(::fcntl(srcFd, F_DUPFD_CLOEXEC, 0));
                if (!dupFd.valid()) {
                    ALOGE("Failed to dup DMA-BUF plane fd %d", srcFd);
                    outSendFds.clear();
                    return false;
                }
                outSendFds.push_back(std::move(dupFd));
            }
            slotsJson.push_back(']');
        } else {
            UniqueFd dupFd(::fcntl(ch->fds[0], F_DUPFD_CLOEXEC, 0));
            if (!dupFd.valid()) {
                ALOGE("Failed to dup DMA-BUF fd %d", ch->fds[0]);
                outSendFds.clear();
                return false;
            }
            outSendFds.push_back(std::move(dupFd));
        }
        slotsJson.push_back('}');
    }

    char headBuf[256];
    std::snprintf(headBuf, sizeof(headBuf),
                  "{\"type\":\"%s\",\"win_id\":%u,\"popup_id\":%u,\"generation\":%u,"
                  "\"width\":%u,\"height\":%u,\"buffer_type\":\"%s\",\"slots\":[",
                  LINUX_WM_MSG_REGISTER_SWAPCHAIN, entry.winId, entry.popupId, gen, width, height,
                  LINUX_WM_BUF_TYPE_DMABUF);

    char tailBuf[64];
    std::snprintf(tailBuf, sizeof(tailBuf), "],\"fd_count\":%zu}", outSendFds.size());

    outJson.clear();
    outJson.reserve(std::strlen(headBuf) + slotsJson.size() + std::strlen(tailBuf));
    outJson.append(headBuf);
    outJson.append(slotsJson);
    outJson.append(tailBuf);

    entry.generation = gen;
    entry.registeredConnSeq = connectionSeq;
    entry.swapchain = std::move(newSet);

    ALOGI("Allocated swapchain win=%u popup=%u gen=%u %ux%u slots=%u fds=%zu",
          entry.winId, entry.popupId, gen, width, height, slotCount, outSendFds.size());
    return true;
}

bool SwapchainRegistry::presentFrame(uint32_t winId, uint32_t popupId, uint32_t generation,
                                     uint32_t slot, uint32_t width, uint32_t height,
                                     UniqueFd acquireFence) {
    ASurfaceControl* childSc = nullptr;
    AHardwareBuffer* buf = nullptr;
    uint32_t bufW = 0;
    uint32_t bufH = 0;
    bool opaque = false;
    bool releaseImmediately = false;
    bool isFirstTopLevelFrame = false;

    {
        std::lock_guard<std::mutex> lock(mutex_);
        const uint64_t key = makeKey(winId, popupId);
        auto it = surfaces_.find(key);
        if (it == surfaces_.end()) {
            return false;
        }
        auto& entry = it->second;
        if (!entry.swapchain || entry.generation != generation) {
            // Stale frame from an older generation — acquireFence closes automatically.
            return false;
        }
        if (slot >= entry.swapchain->slotCount || !entry.swapchain->buffers[slot]) {
            ALOGW("Invalid frame_ready slot=%u (slotCount=%u) win=%u popup=%u",
                  slot, entry.swapchain->slotCount, winId, popupId);
            return false;
        }
        if (!entry.childSc) {
            releaseImmediately = true;
        } else {
            childSc = entry.childSc;
            ASurfaceControl_acquire(childSc);
            buf = entry.swapchain->buffers[slot];
            AHardwareBuffer_acquire(buf);
            bufW = entry.swapchain->width;
            bufH = entry.swapchain->height;
            opaque = entry.opaque;
            if (popupId == 0 && !entry.firstFramePresented) {
                entry.firstFramePresented = true;
                isFirstTopLevelFrame = true;
            }
        }
    }

    if (releaseImmediately) {
        if (auto client = client_.lock()) {
            char msg[192];
            std::snprintf(msg, sizeof(msg),
                          "{\"type\":\"%s\",\"win_id\":%u,\"popup_id\":%u,\"generation\":%u,"
                          "\"slot\":%u,\"has_fence\":false,\"fd_count\":0}",
                          LINUX_WM_MSG_BUFFER_RELEASE, winId, popupId, generation, slot);
            client->sendFrame(msg, nullptr, 0);
        }
        return false;
    }

    auto* rc = new ReleaseContext();
    rc->client = client_;
    rc->winId = winId;
    rc->popupId = popupId;
    rc->generation = generation;
    rc->slot = slot;
    rc->buffer = buf;

    const uint32_t cropW = (width > 0 && width <= bufW) ? width : bufW;
    const uint32_t cropH = (height > 0 && height <= bufH) ? height : bufH;
    ARect crop{0, 0, static_cast<int32_t>(cropW), static_cast<int32_t>(cropH)};

    ASurfaceTransaction* tx = ASurfaceTransaction_create();
    ASurfaceTransaction_setCrop(tx, childSc, crop);
    ASurfaceTransaction_setVisibility(tx, childSc, ASURFACE_TRANSACTION_VISIBILITY_SHOW);
    ASurfaceTransaction_setBufferDataSpace(tx, childSc, ADATASPACE_SRGB);
    ASurfaceTransaction_setBufferTransparency(
            tx, childSc,
            opaque ? ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE
                   : ASURFACE_TRANSACTION_TRANSPARENCY_TRANSLUCENT);
    // API 36: ASurfaceTransaction_setBufferWithRelease takes ownership of acquireFence fd.
    ASurfaceTransaction_setBufferWithRelease(tx, childSc, buf, acquireFence.release(), rc,
                                             &SwapchainRegistry::onBufferReleaseCallback);
    ASurfaceTransaction_apply(tx);
    ASurfaceTransaction_delete(tx);
    ASurfaceControl_release(childSc);
    return isFirstTopLevelFrame;
}

void SwapchainRegistry::onBufferReleaseCallback(void* context, int releaseFenceFd) {
    UniqueFd releaseFence(releaseFenceFd);
    std::unique_ptr<ReleaseContext> rc(static_cast<ReleaseContext*>(context));
    if (!rc) return;

    if (rc->buffer) {
        AHardwareBuffer_release(rc->buffer);
        rc->buffer = nullptr;
    }

    if (auto client = rc->client.lock()) {
        const bool hasFence = releaseFence.valid();
        char msg[208];
        std::snprintf(msg, sizeof(msg),
                      "{\"type\":\"%s\",\"win_id\":%u,\"popup_id\":%u,\"generation\":%u,"
                      "\"slot\":%u,\"has_fence\":%s,\"fd_count\":%d}",
                      LINUX_WM_MSG_BUFFER_RELEASE, rc->winId, rc->popupId, rc->generation,
                      rc->slot, hasFence ? "true" : "false", hasFence ? 1 : 0);
        if (hasFence) {
            int rawFd = releaseFence.get();
            client->sendFrame(msg, &rawFd, 1);
        } else {
            client->sendFrame(msg, nullptr, 0);
        }
    }
}

void SwapchainRegistry::detach(uint32_t winId, uint32_t popupId, bool sendUnregister) {
    ASurfaceControl* scToRelease = nullptr;
    uint32_t unregGen = 0;

    {
        std::lock_guard<std::mutex> lock(mutex_);
        const uint64_t key = makeKey(winId, popupId);
        auto it = surfaces_.find(key);
        if (it == surfaces_.end()) {
            return;
        }
        scToRelease = it->second.childSc;
        unregGen = ++nextGeneration_;
        surfaces_.erase(it);
    }

    if (scToRelease) {
        hideAndReleaseControl(scToRelease);
    }

    if (sendUnregister) {
        if (auto client = client_.lock()) {
            char msg[224];
            std::snprintf(msg, sizeof(msg),
                          "{\"type\":\"%s\",\"win_id\":%u,\"popup_id\":%u,\"generation\":%u,"
                          "\"width\":0,\"height\":0,\"buffer_type\":\"%s\",\"slots\":[],"
                          "\"fd_count\":0}",
                          LINUX_WM_MSG_REGISTER_SWAPCHAIN, winId, popupId, unregGen,
                          LINUX_WM_BUF_TYPE_DMABUF);
            client->sendFrame(msg, nullptr, 0);
        }
    }
}

void SwapchainRegistry::onSocketDisconnected() {
    std::lock_guard<std::mutex> lock(mutex_);
    for (auto& [key, entry] : surfaces_) {
        entry.registeredConnSeq = 0;
    }
}

void SwapchainRegistry::clearAll() {
    std::vector<ASurfaceControl*> toRelease;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        toRelease.reserve(surfaces_.size());
        for (auto& [key, entry] : surfaces_) {
            if (entry.childSc) {
                toRelease.push_back(entry.childSc);
            }
        }
        surfaces_.clear();
    }
    for (ASurfaceControl* sc : toRelease) {
        hideAndReleaseControl(sc);
    }
}

}  // namespace linuxhost
