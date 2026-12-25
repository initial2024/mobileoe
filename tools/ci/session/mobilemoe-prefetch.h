#ifndef MOBILEMOE_PREFETCH_H
#define MOBILEMOE_PREFETCH_H
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
// Owner must be the unique base of a known read-only file-backed map.
// Register only after mmap; subtract/remove immediately BEFORE munmap.
int mm_pf_enabled(void);
int mm_pf_register(void *owner,size_t size);
void mm_pf_subtract(void *owner,void *addr,size_t size);
void mm_pf_remove(void *owner);
// Optional advisory hint: 0 skip, 1 advised, -1 syscall failed.
// Never dereferences weights, allocates weight memory, or discards pages.
int mm_pf_hint(const void *addr,size_t size);
// Only second unique selected expert, current must be first of exactly 8.
int mm_pf_next_selected(const int64_t counts[128],int current);
void mm_pf_stats_reset(void);
void mm_pf_stats(uint64_t out[5]); // attempts, advised calls, intended bytes, all-resident, errors
#ifdef __cplusplus
}
#endif
#endif
