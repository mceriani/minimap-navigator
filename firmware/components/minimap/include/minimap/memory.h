#pragma once

#include <cstddef>
#include <cstdint>

namespace minimap {

/**
 * Dove sta un pezzo grosso di memoria. Sulla scheda ce ne sono due: quella dentro il chip, veloce ma di 400 KB in tutto, da dividere con le pile dei compiti e con
 * la radio, e quella esterna, di 32 MB e più lenta. Chi chiede lo dice, pezzo per pezzo: nessuna regola generale decide per lui. Il conto è in LEGGIMI.md.
 */
enum class Memory : uint8_t { Fast, Big };

/** [bytes] byte a zero, allineati a 64. Se non ci sono il programma si ferma qui: mai nell'altra memoria di nascosto. */
void* takeMemory(Memory where, size_t bytes);
void giveMemory(void* p);

/** Un pezzo di memoria lungo sempre uguale. [T] è un numero. */
template <typename T>
class Block {
public:
    Block(Memory where, size_t count) : p_(static_cast<T*>(takeMemory(where, count * sizeof(T)))), count_(count) {}
    ~Block() { giveMemory(p_); }
    Block(const Block&) = delete;
    Block& operator=(const Block&) = delete;
    T& operator[](size_t i) { return p_[i]; }
    const T& operator[](size_t i) const { return p_[i]; }
    T* begin() { return p_; }
    T* end() { return p_ + count_; }

private:
    T* p_;
    size_t count_;
};

}  // namespace minimap
