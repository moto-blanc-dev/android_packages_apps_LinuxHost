// Copyright (C) 2026 Mainline Linux Android Bridge Project
// SPDX-License-Identifier: Apache-2.0

#pragma once

#include <android/hardware_buffer.h>
#include <android/surface_control.h>

#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

#include "fd_utils.h"
#include "linux_wm_proto.h"

namespace linuxhost {

class WmSocketClient;

struct SwapchainSet {
    uint32_t generation = 0;
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t slotCount = 0;
    AHardwareBuffer* buffers[LINUX_WM_MAX_SWAPCHAIN_SLOTS] = {};

    ~SwapchainSet();
};

class SwapchainRegistry {
public:
    explicit SwapchainRegistry(std::weak_ptr<WmSocketClient> client);
    ~SwapchainRegistry();

    // Attaches (or re-attaches) a SurfaceControl for (winId, popupId) and
    // allocates & registers a triple-buffered zero-copy DMA-BUF swapchain.
    // Takes ownership of nothing from parentSc (creates a child ASurfaceControl).
    bool attachOrResize(uint32_t winId, uint32_t popupId, ASurfaceControl* parentSc,
                        uint32_t width, uint32_t height, bool opaque, const char* debugName,
                        uint64_t connectionSeq);

    // Resizes an already-attached surface without changing parent SurfaceControl.
    bool resize(uint32_t winId, uint32_t popupId, uint32_t width, uint32_t height,
                uint64_t connectionSeq);

    // Presents a zero-copy frame from host into SurfaceFlinger using API 36
    // ASurfaceTransaction_setBufferWithRelease.
    // Returns true if this was the first presented frame for a top-level window (popupId == 0).
    bool presentFrame(uint32_t winId, uint32_t popupId, uint32_t generation, uint32_t slot,
                      uint32_t width, uint32_t height, UniqueFd acquireFence);

    // Tears down child ASurfaceControl and optionally unregisters swapchain on host.
    void detach(uint32_t winId, uint32_t popupId, bool sendUnregister);

    // Marks all swapchains unregistered on socket disconnect so reconnect re-registers them.
    void onSocketDisconnected();

    // Detaches every surface (service shutdown).
    void clearAll();

private:
    struct SurfaceEntry {
        uint32_t winId = 0;
        uint32_t popupId = 0;
        ASurfaceControl* childSc = nullptr;
        bool opaque = false;
        uint32_t generation = 0;
        uint64_t registeredConnSeq = 0;
        bool firstFramePresented = false;
        std::shared_ptr<SwapchainSet> swapchain;
    };

    static uint64_t makeKey(uint32_t winId, uint32_t popupId) {
        if (popupId > 0) {
            return (1ULL << 32) | static_cast<uint64_t>(popupId);
        }
        return static_cast<uint64_t>(winId);
    }

    bool allocateAndRegisterLocked(SurfaceEntry& entry, uint32_t width, uint32_t height,
                                   uint64_t connectionSeq, std::string& outJson,
                                   std::vector<UniqueFd>& outSendFds);
    static void hideAndReleaseControl(ASurfaceControl* sc);
    static void onBufferReleaseCallback(void* context, int releaseFenceFd);

    std::weak_ptr<WmSocketClient> client_;
    std::mutex mutex_;
    std::unordered_map<uint64_t, SurfaceEntry> surfaces_;
    uint32_t nextGeneration_ = 0;
};

}  // namespace linuxhost
