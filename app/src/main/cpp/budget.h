#pragma once
#include <algorithm>
#include <cstdint>
namespace mmoe {
using I = int64_t;
constexpr I MiB = 1024*1024;
constexpr I GiB = 1024*MiB;
struct Decision { I cap, reserve, extra; int threads, reason; };
// Status: -1 unknown, 0 none, 1 light, 2 moderate, >=3 severe.
// Reason: 0 ready, 1 unknown thermal, 2 moderate, 3 severe, 4 low memory, 5 cap reached, 6 invalid telemetry.
inline Decision decide(I available, I total, I threshold, I current, int thermal, bool low, int cores) {
  I cap=6*GiB;
  I reserve=1536*MiB;
  int threads=std::min(4,std::max(1,cores));
  if(available<0 || total<=0 || available>total || current<0 || threshold<0 || threshold>total || threshold>INT64_MAX-768*MiB)
    return {cap,reserve,0,0,6};
  reserve=std::max<I>(reserve,threshold+768*MiB);
  // Avoid overflows and impossible allocations.
  cap=std::min(cap,std::max<I>(0,total-reserve));
  if(thermal>=3) return {cap,reserve,0,0,3};
  if(low || available<=reserve) return {cap,reserve,0,0,4};
  int reason=0;
  if(thermal==2 || thermal<0) {
    cap=std::min(cap, 4*GiB+512*MiB);
    threads=std::min(2,threads);
    reason=thermal==2 ? 2 : 1;
  }
  if(current>=cap) return {cap,reserve,0,0,5};
  I extra=std::min(cap-current,available-reserve);
  return {cap,reserve,std::max<I>(0,extra),threads,reason};
}
}
