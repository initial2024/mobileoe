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
int mm_pf_hot_enabled(void);
int mm_pf_down_enabled(void);
// Both tensor spans must be original immutable registered file-map ranges of one owner.
int mm_pf_down_register(const void *gate,size_t gate_stride,const void *down,size_t down_stride);
// Exact post-router counts, known same-layer gate key; at most one bounded hint.
int mm_pf_down_hint(const void *gate,size_t gate_stride,const int64_t routes[128]);
void mm_pf_down_stats(uint64_t out[5]); // valid gate checks, slab scans, hints, intended bytes, errors

struct mm_pf_pair { int first, second; int swapped; };
static inline int mm_pf_ordered_expert(int pos,const struct mm_pf_pair *p){
 if(p->swapped){if(pos==p->first)return p->second;if(pos==p->second)return p->first;}
 return pos;
}
// Exactly 8 unique, already selected experts; return 0 on ambiguous/invalid range.
int mm_pf_pair_prepare(const int64_t counts[128], const void *base, size_t stride, struct mm_pf_pair *out);
void mm_pf_pair_stats(uint64_t out[2]); // valid residency scans, swaps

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
