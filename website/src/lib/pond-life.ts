export type Point = { x: number; y: number };
export type Firefly = Point & { id: number; born: number; seed: number };
export const FLY_LIFETIME = 19;
export const MAX_FLIES = 14;
export function flyPosition(fly: Firefly, time: number): Point {
 const age = time - fly.born;
 return {x:fly.x + Math.sin(age*.8+fly.seed)*13 + Math.sin(age*.23+fly.seed)*8, y:fly.y + Math.sin(age*.95+fly.seed)*9};
}
export type WordShot = {id:number; born:number; vx:number; vy:number; spin:number; font:number; lifetime:number};
export function createWordShot(id:number,time:number,random:()=>number=Math.random):WordShot {
 const vx=-245-random()*70;
 return {id,born:time,vx,vy:-85-random()*40,spin:-160+random()*320,font:Math.floor(random()*4),lifetime:(285+90)/-vx+.03};
}
export function wordShotPose(shot:WordShot,time:number,reduced=false) {
 const flight=reduced?0:Math.max(0,time-shot.born);
 return {x:283+shot.vx*flight,y:64+shot.vy*flight+240*flight*flight,
  rotation:shot.spin*flight,growth:reduced?1:Math.min(1,.08+flight/.07)};
}
