import {test,expect} from 'bun:test';
import {createWordShot,wordShotPose} from './pond-life';
test('word cannon ports app leftward velocity, gravity, spin and growth',()=>{
 const shot=createWordShot(4,2,()=>.5);
 expect(shot.vx).toBe(-280);expect(shot.vy).toBe(-105);expect(shot.spin).toBe(0);
 expect(wordShotPose(shot,2)).toEqual({x:283,y:64,rotation:0,growth:.08});
 const flying=wordShotPose(shot,2.5);expect(flying.x).toBe(143);expect(flying.y).toBe(71.5);expect(flying.growth).toBe(1);
 expect(wordShotPose(shot,8,true)).toEqual({x:283,y:64,rotation:0,growth:1});
 expect(shot.lifetime).toBeGreaterThan(1);
});
