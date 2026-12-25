#include "mobilemoe_mtp_gate.h"
#include <cassert>
#include <cstring>
#include <iostream>
enum Mode {NONE,MTP,OTHER};
int main(){int n=0;
 auto test=[&](std::vector<Mode> t,bool a,bool b,bool c,bool d,const char* reason,bool ok,std::size_t m,std::size_t active,std::size_t no){auto r=mobilemoe_mtp_gate(t,NONE,MTP,a,b,c,d);assert(r.ready==ok&&!strcmp(r.reason,reason)&&r.mtp_count==m&&r.active_count==active&&r.none_count==no&&r.target_context==a&&r.draft_context==b&&r.speculative==c&&r.linked==d);++n;};
 test({NONE,MTP},1,1,1,1,"ready",1,1,1,1);
 test({MTP},1,1,1,1,"ready",1,1,1,0);
 test({NONE,NONE,MTP},1,1,1,1,"ready",1,1,1,2);
 test({},1,1,1,1,"mtp_type_missing",0,0,0,0);
 test({NONE},1,1,1,1,"mtp_type_missing",0,0,0,1);
 test({MTP,MTP},1,1,1,1,"mtp_type_duplicate",0,2,2,0);
 test({NONE,MTP,OTHER},1,1,1,1,"mtp_other_active_type",0,1,2,1);
 test({OTHER},1,1,1,1,"mtp_type_missing",0,0,1,0);
 test({NONE,MTP},0,1,1,0,"mtp_target_context_missing",0,1,1,1);
 test({NONE,MTP},1,0,0,0,"mtp_draft_context_missing",0,1,1,1);
 test({NONE,MTP},1,1,0,1,"mtp_spec_missing",0,1,1,1);
 test({NONE,MTP},1,1,1,0,"mtp_context_link_mismatch",0,1,1,1);
 std::cout<<"PASS "<<n<<" exact shared MTP gate cases"<<std::endl;
}
