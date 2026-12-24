#include "../app/src/main/cpp/budget.h"
#include <cassert>
#include <iostream>
using namespace mmoe;
int main(){
 auto d=decide(3*GiB,11*GiB,512*MiB,100*MiB,0,false,8);
 assert(d.cap==6*GiB);assert(d.reserve==1536*MiB);assert(d.extra==1536*MiB);assert(d.threads==4);
 d=decide(9*GiB,11*GiB,512*MiB,GiB,0,false,8);assert(d.extra==5*GiB);
 d=decide(8*GiB,11*GiB,GiB,GiB,2,false,8);assert(d.cap==4608*MiB&&d.threads==2&&d.extra==3584*MiB);
 d=decide(7*GiB,11*GiB,512*MiB,0,3,false,8);assert(d.extra==0&&d.threads==0&&d.reason==3);
 d=decide(7*GiB,11*GiB,512*MiB,0,-1,false,8);assert(d.cap==4608*MiB&&d.threads==2&&d.reason==1);
 d=decide(GiB,11*GiB,512*MiB,0,0,false,8);assert(d.extra==0&&d.reason==4);
 d=decide(7*GiB,11*GiB,512*MiB,0,0,true,8);assert(d.extra==0&&d.reason==4);
 d=decide(7*GiB,11*GiB,512*MiB,6*GiB,0,false,8);assert(d.extra==0&&d.reason==5);
 d=decide(12*GiB,11*GiB,512*MiB,0,0,false,8);assert(d.extra==0&&d.reason==6);
 d=decide(3*GiB,4*GiB,512*MiB,0,0,false,2);assert(d.cap==2560*MiB&&d.extra==1536*MiB&&d.threads==2);
 long count=0;
 for(int a=0;a<=11*1024;a+=16)for(int t=-1;t<=6;t++)for(int p=0;p<=6*1024;p+=64){
  count++;
  auto x=decide(a*MiB,11*GiB,512*MiB,p*MiB,t,false,8);
  assert(x.cap<=6*GiB&&x.extra>=0);
  assert(x.extra<=std::max<I>(0,a*MiB-x.reserve));
  assert(x.extra<=std::max<I>(0,x.cap-p*MiB));
  if(t>=3)assert(x.extra==0&&x.threads==0);
 }
 std::cout<<"PASS: 10 targeted cases + "<<count<<" property-grid cases\n";
}
