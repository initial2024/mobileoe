#define _DEFAULT_SOURCE
#include "mobilemoe-prefetch.c"
#include <stdio.h>
int main(void){const char*keys[]={"MOBILEMOE_IQ2_FUSED","MOBILEMOE_FLAT_EXPERTS","MOBILEMOE_EXPERT_PREFETCH","MOBILEMOE_EXPERT_HOT_FIRST","MOBILEMOE_EXPERT_DOWN_PREFETCH","MOBILEMOE_IQ2_MR4"};unsigned checked=0;
 for(unsigned m=0;m<64;m++){int n=0,k=-1;for(int i=0;i<6;i++){assert(!setenv(keys[i],m&(1u<<i)?"1":"0",1));if(m&(1u<<i)){n++;k=i;}}enum mm_experiment_mode mode=mm_experiment_mode_get(),expect=n==0?MM_EXP_OFF:n==1?(enum mm_experiment_mode)(k+1):MM_EXP_CONFLICT;assert(mode==expect);const char *block=mm_experiment_model_block(mode);assert((block==NULL)==(mode==MM_EXP_OFF||mode==MM_EXP_MR4));if(mode==MM_EXP_HOT||mode==MM_EXP_DOWN||mode==MM_EXP_LEGACY)assert(!strcmp(block,"model_residency_unverified"));if(mode==MM_EXP_CONFLICT)assert(!strcmp(block,"mixed_experiments"));assert(mm_pf_enabled()==(mode==MM_EXP_LEGACY||mode==MM_EXP_HOT||mode==MM_EXP_DOWN));assert(mm_pf_hot_enabled()==(mode==MM_EXP_HOT));assert(mm_pf_down_enabled()==(mode==MM_EXP_DOWN));checked++;}
 for(int i=0;i<6;i++)assert(!unsetenv(keys[i]));
 assert(mm_experiment_mode_get()==MM_EXP_OFF);setenv(keys[5],"false",1);assert(mm_experiment_mode_get()==MM_EXP_OFF);unsetenv(keys[5]);printf("PASS %u reciprocal mode combinations; all 57 multi-bit combinations disable every native prefetch mode\n",checked);return 0;}
