#!/usr/bin/env python3
"""Designated build owner only. Original synthetic codec fixtures, no network."""
import argparse, hashlib, json, math, pathlib, shutil, struct, subprocess, tempfile, wave
parser=argparse.ArgumentParser();parser.add_argument('--ffmpeg',default=shutil.which('ffmpeg'));parser.add_argument('--output',type=pathlib.Path,required=True);parser.add_argument('--original-wav',type=pathlib.Path)
args=parser.parse_args()
if not args.ffmpeg:raise SystemExit('Local FFmpeg CLI required for generation only')
args.output.mkdir(parents=True,exist_ok=True)
with tempfile.TemporaryDirectory() as temporary:
 wav=args.original_wav or pathlib.Path(temporary)/'original-tone.wav'
 if args.original_wav is None:
  with wave.open(str(wav),'wb') as file:
   file.setparams((1,2,44100,0,'NONE','not compressed'))
   file.writeframes(b''.join(struct.pack('<h',round(3276*math.sin(2*math.pi*440*i/44100))) for i in range(44100*3)))
 variants=[('vorbis.ogg','libvorbis',['-q:a','4']),('vorbis.oga','libvorbis',['-q:a','4']),('opus.ogg','libopus',['-b:a','64k']),('opus.opus','libopus',['-b:a','64k'])]
 commands=[]
 for name,codec,quality in variants:
  cmd=[args.ffmpeg,'-hide_banner','-loglevel','error','-nostdin','-y','-i',str(wav),'-map_metadata','-1','-vn','-c:a',codec,*quality,'-f','ogg',str(args.output/name)]
  subprocess.run(cmd,check=True);commands.append(cmd)
 (args.output/'PROVENANCE.json').write_text(json.dumps({'source':'Original deterministic 3-second440Hz mono44100Hz PCM tone, matching Playback fixture recipe; or supplied original WAV','ffmpeg':subprocess.check_output([args.ffmpeg,'-version'],text=True).splitlines()[0],'commands':commands,'sha256':{name:hashlib.sha256((args.output/name).read_bytes()).hexdigest() for name,_,_ in variants}},indent=2))
