#ifndef MOBILEMOE_EXPERIMENT_H
#define MOBILEMOE_EXPERIMENT_H
#include <stdlib.h>
#include <string.h>
// The combined isolated diagnostic refuses multiple explicit experiment settings.
// All consumers use the same exact selector; never infer execution from config.
enum mm_experiment_mode {MM_EXP_OFF=0,MM_EXP_FUSED,MM_EXP_FLAT,MM_EXP_LEGACY,MM_EXP_HOT,MM_EXP_DOWN,MM_EXP_MR4,MM_EXP_CONFLICT};
static inline enum mm_experiment_mode mm_experiment_mode_get(void){
 const char *const keys[]={"MOBILEMOE_IQ2_FUSED","MOBILEMOE_FLAT_EXPERTS","MOBILEMOE_EXPERT_PREFETCH","MOBILEMOE_EXPERT_HOT_FIRST","MOBILEMOE_EXPERT_DOWN_PREFETCH","MOBILEMOE_IQ2_MR4"};
 enum mm_experiment_mode mode=MM_EXP_OFF;
 for(int i=0;i<6;i++){const char*v=getenv(keys[i]);if(v&&strcmp(v,"1")==0){if(mode!=MM_EXP_OFF)return MM_EXP_CONFLICT;mode=(enum mm_experiment_mode)(i+1);}}
 return mode;
}
static inline const char * mm_experiment_name(enum mm_experiment_mode mode){
 switch(mode){case MM_EXP_OFF:return "off";case MM_EXP_FUSED:return "fused";case MM_EXP_FLAT:return "flat";case MM_EXP_LEGACY:return "legacy";case MM_EXP_HOT:return "hot";case MM_EXP_DOWN:return "down";case MM_EXP_MR4:return "mr4";default:return "conflict";}
}
// Actual model diagnostics allow only off or MR4. Android shared file residency is
// unresolved; even successful mincore() can synthesize all-one vectors. Do not
// trust an environment opt-in as proof. Independent synthetic operators can
// still select all modes because they never enter the model CLI.
static inline const char * mm_experiment_model_block(enum mm_experiment_mode mode){
 switch(mode){
 case MM_EXP_OFF:case MM_EXP_MR4:return NULL;
 case MM_EXP_CONFLICT:return "mixed_experiments";
 case MM_EXP_HOT:case MM_EXP_DOWN:case MM_EXP_LEGACY:return "model_residency_unverified";
 default:return "model_experiment_not_selected";
 }
}
#endif
