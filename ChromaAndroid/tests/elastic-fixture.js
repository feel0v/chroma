const assert=require('assert'), Elastic=require('../app/src/main/assets/elastic-physics.js');
function step(m,n){for(let i=0;i<n;i++)m.step(1/120);}
for(const [dx,dy] of [[85,0],[-100,0],[0,85],[0,-100],[70,70]]){
 const m=new Elastic();m.grab();step(m,90);let [x,y]=m.scale();
 assert(Math.abs(x-1.14)<.001&&Math.abs(y-1.14)<.001,'uniform press growth');
 m.pull(dx,dy);step(m,90);[x,y]=m.scale();
 assert(Math.abs(m.x)<=8.01&&Math.abs(m.y)<=8.01,'bounded shift');
 assert(Math.abs(x*y-1.14**2)<.005,'the same capsule area under stretch');
 if(Math.abs(dx)>Math.abs(dy))assert(x>1.2&&y<1.10,'horizontal stretch');
 if(Math.abs(dy)>Math.abs(dx))assert(y>1.2&&x<1.10,'vertical stretch');
 m.release();let undershoot=1,changes=0,previous=0;
 for(let i=0;i<200;i++){m.step(1/120);undershoot=Math.min(undershoot,m.grow);const p=m.grow-1;if(p*previous<0)changes++;previous=p;}
 assert(undershoot<.985&&changes>=2&&m.settled(),'smooth damped rebound');
 m.reset();assert.deepStrictEqual(m.scale(),[1,1]);
}
const m=new Elastic();m.grab();step(m,20);m.release();step(m,12);const before=m.grow;m.grab();assert.strictEqual(m.grow,before);step(m,90);assert(Math.abs(m.grow-1.14)<.001);
console.log('Elastic: 1.14 press, five directions, bounded movement, area, rebound and re-grab OK');
