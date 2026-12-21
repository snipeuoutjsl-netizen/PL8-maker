#pragma once

#include <oboe/Oboe.h>

#include <atomic>
#include <memory>
#include <mutex>
#include <string>

#include "pl8/Engine.h"

namespace pl8 {

// Plays the engine through the phone's current audio output (speaker, wired
// or USB headphones, Bluetooth such as AirPods). When the output changes the
// stream is closed by the system and reopened here on the new device.
class OboePlayer : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    explicit OboePlayer(Engine& engine) : engine_(engine) {}
    ~OboePlayer() override { stop(); }

    bool start();
    void stop();
    std::string describe();

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData,
                                          int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    bool openLocked();

    Engine& engine_;
    std::mutex mu_;
    std::shared_ptr<oboe::AudioStream> stream_;
    bool wanted_ = false;
};

}  // namespace pl8
