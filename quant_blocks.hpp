#pragma once
#include <cstdint>
#include <cstddef>
#include <stdexcept>
#include <vector>

// Synthetic valid on-disk quant blocks, not original weight values or a quantizer.
// b9590 ggml-common.h: IQ2_XXS 66 bytes/256, IQ4_NL & Q4_0 18/32.
// For these formats all index/sign bit patterns are bounded by dequant code.
// First two bytes always finite positive IEEE binary16 scale, little-endian.
namespace mmoe {
struct QuantShape { int64_t k,m,e; size_t block_bytes,block_values; };
inline size_t weight_bytes(QuantShape z) {
 if(z.k<=0||z.m<=0||z.e<=0||z.k>4096||z.m>4096||z.e!=8||z.block_values==0||z.block_bytes<2||z.k%int64_t(z.block_values))
  throw std::invalid_argument("synthetic shape");
 const uint64_t bytes=uint64_t(z.k/z.block_values)*uint64_t(z.m)*uint64_t(z.e)*z.block_bytes;
 if(bytes>16u*1024u*1024u) throw std::invalid_argument("synthetic weight byte cap");
 return static_cast<size_t>(bytes);
}
inline std::vector<uint8_t> make_quant_blocks(QuantShape z,uint32_t seed){
 if(seed==0) throw std::invalid_argument("seed");
 if(!((z.block_bytes==66&&z.block_values==256)||(z.block_bytes==18&&z.block_values==32)))throw std::invalid_argument("unsupported layout");
 std::vector<uint8_t> b(weight_bytes(z));
 const uint16_t scale[]={0x2000,0x2400,0x2800,0x2c00}; // exact finite positive half scales
 auto next=[&seed](){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;};
 for(size_t i=0;i<b.size();i+=z.block_bytes){
  const uint16_t d=scale[next()&3u];b[i]=uint8_t(d);b[i+1]=uint8_t(d>>8);
  for(size_t j=2;j<z.block_bytes;j++)b[i+j]=uint8_t(next()>>24);
 }
 return b;
}
}
