import {test,expect} from 'bun:test';
import {createWordShot,wordShotPose,createConfettiBurst,confettiPose,CONFETTI_GRAVITY} from './pond-life';

test('the pond frog has an explicit square SVG viewport for canvas drawing', async () => {
 const svg=await Bun.file(new URL('../../public/kvekk.svg',import.meta.url)).text();
 const root=svg.match(/<svg\b[^>]*>/)?.[0] ?? '';
 const width=Number(root.match(/\bwidth=["']([\d.]+)["']/)?.[1]);
 const height=Number(root.match(/\bheight=["']([\d.]+)["']/)?.[1]);
 const viewBox=root.match(/\bviewBox=["']([^"']+)["']/)?.[1].trim().split(/[\s,]+/).map(Number);
 expect(width).toBeGreaterThan(0);
 expect(height).toBe(width);
 expect(viewBox?.slice(2)).toEqual([width,height]);
});

test('word cannon ports app leftward velocity, gravity, spin and growth',()=>{
 const shot=createWordShot(4,2,()=>.5);
 expect(shot.vx).toBe(-280);expect(shot.vy).toBe(-105);expect(shot.spin).toBe(0);
 expect(wordShotPose(shot,2)).toEqual({x:283,y:64,rotation:0,growth:.08});
 const flying=wordShotPose(shot,2.5);expect(flying.x).toBe(143);expect(flying.y).toBe(71.5);expect(flying.growth).toBe(1);
 expect(wordShotPose(shot,8,true)).toEqual({x:283,y:64,rotation:0,growth:1});
 expect(shot.lifetime).toBeGreaterThan(1);
});

test('download confetti reuses frog cannon gravity, spin and pop-in physics',()=>{
 const [piece]=createConfettiBurst({x:200,y:300},1,1,40,()=>.5);
 expect(piece.x0).toBe(200);
 expect(piece.y0).toBe(300);
 expect(confettiPose(piece,piece.born-0.01).visible).toBe(false);
 const launch=confettiPose(piece,piece.born);
 expect(launch.visible).toBe(true);
 expect(launch.growth).toBeCloseTo(0.08,5);
 expect(launch.alpha).toBe(1);
 const mid=confettiPose(piece,piece.born+0.5);
 expect(mid.y).toBeCloseTo(300+piece.vy*0.5+CONFETTI_GRAVITY*0.25,5);
 expect(mid.growth).toBe(1);
 expect(confettiPose(piece,piece.born+piece.lifetime+0.01).visible).toBe(false);
});
