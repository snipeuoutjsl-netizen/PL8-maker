#include "OboePlayer.h"

#include <android/log.h>

#include <cstdio>

#define LOG_TAG "PL8"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace pl8 {

bool OboePlayer::start() {
    std::lock_guard<std::mutex> lock(mu_);
    wanted_ = true;
    if (stream_) return true;
    return openLocked();
}

void OboePlayer::stop() {
    std::lock_guard<std::mutex> lock(mu_);
    wanted_ = false;
    if (stream_) {
        stream_->stop();
        stream_->close();
        stream_.reset();
    }
}

bool OboePlayer::openLocked() {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        // The engine always runs at 48 kHz; if the device runs at another
        // rate, Oboe converts with good quality.
        ->setSampleRate(kEngineSampleRate)
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->setDataCallback(this)
        ->setErrorCallback(this);

    oboe::Result r = builder.openStream(stream_);
    if (r != oboe::Result::OK) {
        LOGE("openStream failed: %s", oboe::convertToText(r));
        stream_.reset();
        return false;
    }
    // Two bursts of buffering: low latency without crackles on busy phones.
    stream_->setBufferSizeInFrames(stream_->getFramesPerBurst() * 2);
    r = stream_->requestStart();
    if (r != oboe::Result::OK) {
        LOGE("requestStart failed: %s", oboe::convertToText(r));
        stream_->close();
        stream_.reset();
        return false;
    }
    LOGI("audio started: %d Hz, burst %d frames", stream_->getSampleRate(), stream_->getFramesPerBurst());
    return true;
}

oboe::DataCallbackResult OboePlayer::onAudioReady(oboe::AudioStream* stream, void* audioData,
                                                  int32_t numFrames) {
    (void)stream;
    engine_.process(static_cast<float*>(audioData), numFrames);
    return oboe::DataCallbackResult::Continue;
}

void OboePlayer::onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) {
    // Usually ErrorDisconnected: headphones plugged/unplugged, Bluetooth
    // connected, etc. Reopen on whatever the output is now.
    LOGI("audio stream closed (%s), reopening", oboe::convertToText(error));
    std::lock_guard<std::mutex> lock(mu_);
    if (stream_.get() != stream) return;  // an old stream we already replaced
    stream_.reset();
    if (wanted_) openLocked();
}

std::string OboePlayer::describe() {
    std::lock_guard<std::mutex> lock(mu_);
    if (!stream_) return "Audio output off";
    char buf[160];
    auto latency = stream_->calculateLatencyMillis();
    if (latency) {
        std::snprintf(buf, sizeof(buf), "%d kHz · %.0f ms output latency",
                      stream_->getSampleRate() / 1000, latency.value());
    } else {
        std::snprintf(buf, sizeof(buf), "%d kHz · %d-frame buffer", stream_->getSampleRate() / 1000,
                      stream_->getBufferSizeInFrames());
    }
    return buf;
}

}  // namespace pl8
