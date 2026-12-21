#pragma once
// Lock-free hand-off of immutable objects from the control (UI) thread to the
// real-time audio thread.
//
// The control thread publishes a new object; the audio thread picks it up at
// the start of its next block. Objects the audio thread stops using are handed
// back through a single-producer/single-consumer ring so that they are always
// freed on the control thread: the audio thread never allocates or frees.

#include <array>
#include <atomic>
#include <cstddef>

namespace pl8 {

template <typename T, size_t N>
class SpscRing {
public:
    bool push(T v) {
        const size_t w = write_.load(std::memory_order_relaxed);
        const size_t next = (w + 1) % N;
        if (next == read_.load(std::memory_order_acquire)) return false;
        items_[w] = v;
        write_.store(next, std::memory_order_release);
        return true;
    }
    bool pop(T& out) {
        const size_t r = read_.load(std::memory_order_relaxed);
        if (r == write_.load(std::memory_order_acquire)) return false;
        out = items_[r];
        read_.store((r + 1) % N, std::memory_order_release);
        return true;
    }

private:
    std::array<T, N> items_{};
    std::atomic<size_t> write_{0};
    std::atomic<size_t> read_{0};
};

template <typename T>
class Mailbox {
public:
    Mailbox() = default;
    Mailbox(const Mailbox&) = delete;
    Mailbox& operator=(const Mailbox&) = delete;

    ~Mailbox() {
        collect();
        delete pending_.exchange(nullptr);
        delete current_;
    }

    // Control thread. Takes ownership of `obj`, which must not be nullptr.
    void publish(T* obj) {
        collect();
        T* old = pending_.exchange(obj, std::memory_order_acq_rel);
        delete old;  // never seen by the audio thread
    }

    // Control thread: frees objects the audio thread has finished with.
    void collect() {
        T* p = nullptr;
        while (retired_.pop(p)) delete p;
    }

    // Audio thread. Returns the newest object (nullptr until the first publish);
    // valid until the next acquire(). `changed` is set when a new object was
    // picked up during this call.
    T* acquire(bool* changed = nullptr) {
        if (changed) *changed = false;
        if (pending_.load(std::memory_order_relaxed) == nullptr) return current_;
        T* p = pending_.exchange(nullptr, std::memory_order_acq_rel);
        if (p == nullptr) return current_;
        if (current_ != nullptr && !retired_.push(current_)) {
            // Ring full: extremely unlikely; leak rather than free on this thread.
        }
        current_ = p;
        if (changed) *changed = true;
        return current_;
    }

private:
    std::atomic<T*> pending_{nullptr};
    SpscRing<T*, 256> retired_;
    T* current_ = nullptr;  // audio thread only
};

}  // namespace pl8
