export type Point = { x: number; y: number };
export type Firefly = Point & { id: number; born: number; seed: number };
export const FLY_LIFETIME = 19;
export const MAX_FLIES = 14;
export function flyPosition(fly: Firefly, time: number): Point {
 const age = time - fly.born;
 return {x:fly.x + Math.sin(age*.8+fly.seed)*13 + Math.sin(age*.23+fly.seed)*8, y:fly.y + Math.sin(age*.95+fly.seed)*9};
}
export const WORD_GRAVITY = 240;
export const WORD_POP_START = 0.08;
export const WORD_POP_DURATION = 0.07;

export type WordShot = {id:number; born:number; vx:number; vy:number; spin:number; font:number; lifetime:number};
export function createWordShot(id:number,time:number,random:()=>number=Math.random):WordShot {
 const vx=-245-random()*70;
 return {id,born:time,vx,vy:-85-random()*40,spin:-160+random()*320,font:Math.floor(random()*4),lifetime:(285+90)/-vx+.03};
}
export function wordShotPose(shot:WordShot,time:number,reduced=false) {
 const flight=reduced?0:Math.max(0,time-shot.born);
 return {x:283+shot.vx*flight,y:64+shot.vy*flight+WORD_GRAVITY*flight*flight,
  rotation:shot.spin*flight,growth:reduced?1:Math.min(1,WORD_POP_START+flight/WORD_POP_DURATION)};
}

export type ConfettiPiece = {
 id:number; born:number; x0:number; y0:number;
 vx:number; vy:number; spin:number; size:number; tone:number; lifetime:number;
};

// Same ballistic parabola (x0 + vx*t, y0 + vy*t + g*t^2), linear spin, and 70ms pop-in
// as the pond frog word cannon, scaled 2x to viewport CSS pixels (Pond renders up to 2x).
export const CONFETTI_GRAVITY = WORD_GRAVITY * 2;

export function createConfettiBurst(
 origin:Point, count:number, time:number, spreadX=48, random:()=>number=Math.random
):ConfettiPiece[] {
 const pieces:ConfettiPiece[]=[];
 for (let i=0;i<count;i++) {
  const angle=(-Math.PI/2)+(random()-0.5)*1.75;
  const speed=290+random()*250;
  pieces.push({
   id:i,
   born:time+random()*0.11,
   x0:origin.x+(random()-0.5)*spreadX,
   y0:origin.y+(random()-0.5)*10,
   vx:Math.cos(angle)*speed,
   vy:Math.sin(angle)*speed-55,
   spin:-260+random()*520,
   size:16+random()*12,
   tone:Math.floor(random()*4),
   lifetime:1.15+random()*0.45,
  });
 }
 return pieces;
}

export function confettiPose(piece:ConfettiPiece,time:number,reduced=false) {
 const flight=reduced?0:time-piece.born;
 if (flight<0) return {visible:false,x:piece.x0,y:piece.y0,rotation:0,growth:0,alpha:0};
 const fadeStart=piece.lifetime*0.65;
 const alpha=flight>=piece.lifetime?0:flight<=fadeStart?1:Math.max(0,1-(flight-fadeStart)/(piece.lifetime-fadeStart));
 return {
  visible:flight<piece.lifetime,
  x:piece.x0+piece.vx*flight,
  y:piece.y0+piece.vy*flight+CONFETTI_GRAVITY*flight*flight,
  rotation:piece.spin*flight,
  growth:reduced?1:Math.min(1,WORD_POP_START+flight/WORD_POP_DURATION),
  alpha,
 };
}
