/* A compact native-feeling capsule transform. No material or DOM clone is created. */
(function(root){
 'use strict';
 const clamp=(v,l,h)=>Math.max(l,Math.min(h,v));
 class ElasticButton {
  constructor(){this.held=false;this.age=0;this.x=0;this.y=0;this.grow=1;this.long=0;this.vx=0;this.vy=0;this.vgrow=0;this.vlong=0;this.tx=0;this.ty=0;this.tgrow=1;this.tlong=0;}
  grab(){this.held=true;this.age=0;this.pull(0,0);}
  pull(dx,dy){
   if(!this.held)return;
   const d=Math.hypot(dx,dy),axis=d>0?(dx*dx-dy*dy)/(d*d):0;
   // A gentle resistant displacement; the actual capsule stretches and narrows.
   this.tx=8*Math.tanh(dx/90);this.ty=8*Math.tanh(dy/90);
   this.tgrow=1.14;this.tlong=axis*.18*Math.tanh(d/66);
  }
  release(vx=0,vy=0){if(!this.held)return;this.held=false;this.age=0;this.tx=this.ty=this.tlong=0;this.tgrow=1;this.vx+=clamp(vx,-600,600)*.014;this.vy+=clamp(vy,-600,600)*.014;}
  step(dt){
   this.age+=dt;
   // A fast pickup, and an underdamped spring on release.
   const k=this.held?490:285,c=this.held?30:15.5;
   for(const [p,v,t] of [['x','vx','tx'],['y','vy','ty'],['grow','vgrow','tgrow'],['long','vlong','tlong']]){
    this[v]+=((this[t]-this[p])*k-this[v]*c)*dt;this[p]+=this[v]*dt;
   }
  }
  settled(){return Math.abs(this.x-this.tx)<.04&&Math.abs(this.y-this.ty)<.04&&Math.abs(this.grow-this.tgrow)<.0008&&Math.abs(this.long-this.tlong)<.0008&&Math.abs(this.vx)+Math.abs(this.vy)<.65&&Math.abs(this.vgrow)+Math.abs(this.vlong)<.013;}
  scale(){const long=Math.exp(this.long);return [this.grow*long,this.grow/long];}
  reset(){this.held=false;this.age=0;this.x=this.y=this.long=this.vx=this.vy=this.vgrow=this.vlong=this.tx=this.ty=this.tlong=0;this.grow=this.tgrow=1;}
 }
 if(typeof module!=='undefined'&&module.exports)module.exports=ElasticButton;else root.ChromaElasticButton=ElasticButton;
})(typeof globalThis!=='undefined'?globalThis:this);
