from pathlib import Path
import json,time,hashlib
import numpy as np
from PIL import Image,ImageDraw
import cv2
from ai_edge_litert.interpreter import Interpreter
import argparse
parser=argparse.ArgumentParser()
parser.add_argument('--output',type=Path,required=True,help='Contains downloaded u2netp.tflite; receives results')
args=parser.parse_args()
root=Path(__file__).resolve().parents[3]/'app/src/androidTest/assets/website-fixtures'
out=args.output
session=Interpreter(model_path=str(out/'u2netp.tflite'),num_threads=2);session.allocate_tensors()
rows=[];metrics=[]
for path in sorted(root.glob('*.jpg')):
 im=Image.open(path).convert('RGB');im.thumbnail((512,512));a=np.array(im)
 t=time.monotonic();small=np.array(im.resize((320,320),Image.Resampling.LANCZOS)).astype('float32');small/=max(small.max(),1);small=(small-np.array([.485,.456,.406],dtype='float32'))/np.array([.229,.224,.225],dtype='float32');session.set_tensor(session.get_input_details()[0]['index'],small[None]);session.invoke();pred=session.get_tensor(session.get_output_details()[0]['index'])[0,:,:,0];pred=(pred-pred.min())/max(float(pred.max()-pred.min()),1e-8);mask=Image.fromarray((pred*255).astype('uint8')).resize(im.size,Image.Resampling.LANCZOS);ml_ms=(time.monotonic()-t)*1000
 ml=im.convert('RGBA');ml.putalpha(mask);ml.save(out/(path.stem+'-u2netp.png'))
 t=time.monotonic();m=np.zeros(a.shape[:2],np.uint8);h,w=m.shape;cv2.grabCut(a,m,(int(w*.04),int(h*.04),int(w*.92),int(h*.92)),np.zeros((1,65),np.float64),np.zeros((1,65),np.float64),5,cv2.GC_INIT_WITH_RECT);gc=im.convert('RGBA');gc.putalpha(Image.fromarray(np.where((m==1)|(m==3),255,0).astype('uint8')));gc_ms=(time.monotonic()-t)*1000;gc.save(out/(path.stem+'-grabcut.png'))
 metrics.append({'file':path.name,'opaque_fraction':round(float((pred>.8).mean()),4),'raw_max':float(session.get_tensor(session.get_output_details()[0]['index']).max()),'u2netp_ms':round(ml_ms,1),'grabcut_ms':round(gc_ms,1),'sha256':hashlib.sha256(path.read_bytes()).hexdigest()})
 row=Image.new('RGB',(900,280),(224,224,224));d=ImageDraw.Draw(row);d.text((8,4),path.name,fill='black')
 for col,(name,img) in enumerate([('Original',im),('U2NETP',ml),('GrabCut 4% inset',gc)]):
  d.text((col*300+8,22),name,fill='black');img.thumbnail((290,225));bg=Image.new('RGBA',img.size,(75,91,103,255));bg.alpha_composite(img.convert('RGBA'));row.paste(bg.convert('RGB'),(col*300+(300-img.width)//2,45))
 rows.append(row)
for n in range(0,len(rows),7):
 sheet=Image.new('RGB',(900,280*len(rows[n:n+7])),'white')
 for j,row in enumerate(rows[n:n+7]):sheet.paste(row,(0,j*280))
 sheet.save(out/f'comparison-{n//7+1}.jpg',quality=88)
(out/'timings.json').write_text(json.dumps(metrics,indent=2))
print(json.dumps(metrics,indent=2))
