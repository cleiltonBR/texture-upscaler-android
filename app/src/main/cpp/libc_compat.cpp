// Compatibilidade de libc++: o NCNN 20261020 pré-compilado foi construído
// com o NDK r30, cuja libc++ exporta std::__ndk1::__hash_memory; a libc++
// do NDK 27 não tem esse símbolo, e o link falha com:
//   undefined symbol: std::__ndk1::__hash_memory(void const*, unsigned long)
//   (referenciado por libglslang.a)
//
// O símbolo é a função de hash interna usada por std::hash<std::string>
// no glslang (tabelas de símbolos de shader). Qualquer hash
// determinístico serve: a correção das tabelas depende só de que entradas
// iguais gerem o mesmo valor dentro do processo, não do algoritmo exato.
// Implementação: MurmurHash64A com seed 0, truncado para 32 bits —
// mesma família do hash usado pela libc++ mais recente.

#include <cstddef>
#include <cstdint>

namespace std {
inline namespace __ndk1 {

unsigned __hash_memory(const void* __p, size_t __n) {
    const uint64_t m = 0xc6a4a7935bd1e995ULL;
    const int r = 47;
    const uint8_t* data = static_cast<const uint8_t*>(__p);
    size_t n = __n;

    uint64_t h = n * m;

    while (n >= 8) {
        uint64_t k;
        // Leitura sem exigir alinhamento (o buffer pode não ser alinhado).
        k = static_cast<uint64_t>(data[0]) |
            (static_cast<uint64_t>(data[1]) << 8) |
            (static_cast<uint64_t>(data[2]) << 16) |
            (static_cast<uint64_t>(data[3]) << 24) |
            (static_cast<uint64_t>(data[4]) << 32) |
            (static_cast<uint64_t>(data[5]) << 40) |
            (static_cast<uint64_t>(data[6]) << 48) |
            (static_cast<uint64_t>(data[7]) << 56);
        data += 8;
        n -= 8;

        k *= m;
        k ^= k >> r;
        k *= m;
        h ^= k;
        h *= m;
    }

    switch (n) {
        case 7: h ^= static_cast<uint64_t>(data[6]) << 48; [[fallthrough]];
        case 6: h ^= static_cast<uint64_t>(data[5]) << 40; [[fallthrough]];
        case 5: h ^= static_cast<uint64_t>(data[4]) << 32; [[fallthrough]];
        case 4: h ^= static_cast<uint64_t>(data[3]) << 24; [[fallthrough]];
        case 3: h ^= static_cast<uint64_t>(data[2]) << 16; [[fallthrough]];
        case 2: h ^= static_cast<uint64_t>(data[1]) << 8;  [[fallthrough]];
        case 1:
            h ^= static_cast<uint64_t>(data[0]);
            h *= m;
            break;
        default:
            break;
    }

    h ^= h >> r;
    h *= m;
    h ^= h >> r;
    return static_cast<unsigned>(h);
}

}  // namespace __ndk1
}  // namespace std
