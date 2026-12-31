#include "minimap/memory.h"

#include <cstdlib>
#include <cstring>

#ifdef ESP_PLATFORM
#include "esp_heap_caps.h"
#endif

namespace minimap {

namespace {
constexpr size_t kAlign = 64;
}

void* takeMemory(Memory where, size_t bytes) {
    bytes = (bytes + kAlign - 1) / kAlign * kAlign;
#ifdef ESP_PLATFORM
    void* p = heap_caps_aligned_alloc(kAlign, bytes, (where == Memory::Fast ? MALLOC_CAP_INTERNAL : MALLOC_CAP_SPIRAM) | MALLOC_CAP_8BIT);
#else
    (void)where;
    void* p = std::aligned_alloc(kAlign, bytes);
#endif
    if (p == nullptr) std::abort();
    std::memset(p, 0, bytes);
    return p;
}

void giveMemory(void* p) {
#ifdef ESP_PLATFORM
    heap_caps_free(p);
#else
    std::free(p);
#endif
}

}  // namespace minimap
