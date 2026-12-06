from pathlib import Path
import json,time,csv
import numpy as np
from PIL import Image,ImageDraw
from ai_edge_litert.interpreter import Interpreter
import argparse
parser=argparse.ArgumentParser();parser.add_argument('--output',type=Path,required=True);args=parser.parse_args()
root=Path(__file__).resolve().parents[3]/'app/src/androidTest/assets/website-fixtures';out=args.output
x=Interpreter(model_path=str(out/'u2net-full-int.tflite'),num_threads=2);x.allocate_tensors();inp=x.get_input_details()[0];op=x.get_output_details()[0];print(inp,op,flush=True)
rows=[];metrics=[]
names=[r[0] for r in csv.reader((Path(__file__).parent/'flat-metrics.csv').open()) if len(r)>1 and r[1]=='fallback']
for name in names:
 im=Image.open(root/name).convert('RGB');im.thumbnail((512,512));a=np.array(im.resize((320,320),Image.Resampling.LANCZOS)).astype('float32');a/=max(a.max(),1);a=(a-np.array([.485,.456,.406],dtype='float32'))/np.array([.229,.224,.225],dtype='float32');sc,zp=inp['quantization'];dt=inp['dtype'];q=np.clip(np.round(a/sc+zp),np.iinfo(dt).min,np.iinfo(dt).max).astype(dt)
 t=time.monotonic();x.set_tensor(inp['index'],q[None]);x.invoke();p=x.get_tensor(op['index']).astype('float32');sc,zp=op['quantization'];p=(p-zp)*sc;p=p[0,:,:,0];rawmin=float(p.min());rawmax=float(p.max());p=(p-p.min())/max(float(p.max()-p.min()),1e-8);mask=Image.fromarray((p*255).astype('uint8')).resize(im.size,Image.Resampling.LANCZOS);ms=(time.monotonic()-t)*1000
 full=im.convert('RGBA');full.putalpha(mask);full.save(out/(Path(name).stem+'-full-int.png'));metrics.append({'file':name,'full_ms':round(ms,1),'raw_min':rawmin,'raw_max':rawmax,'opaque_fraction':round(float((p>.8).mean()),4)});print(metrics[-1],flush=True)
 row=Image.new('RGB',(900,280),(224,224,224));d=ImageDraw.Draw(row);d.text((8,4),name,fill='black')
 for col,(label,img) in enumerate([('Original',im),('Small float U2NETP',Image.open(out/(Path(name).stem+'-u2netp.png'))),('Full quantized U2NET',full)]):
  d.text((col*300+8,22),label,fill='black');img.thumbnail((290,225));bg=Image.new('RGBA',img.size,(75,91,103,255));bg.alpha_composite(img.convert('RGBA'));row.paste(bg.convert('RGB'),(col*300+(300-img.width)//2,45))
 rows.append(row)
for n in range(0,len(rows),6):
 sheet=Image.new('RGB',(900,280*len(rows[n:n+6])),'white')
 for j,row in enumerate(rows[n:n+6]):sheet.paste(row,(0,j*280))
 sheet.save(out/f'full-comparison-{n//6+1}.jpg',quality=86)
(out/'full-metrics.json').write_text(json.dumps(metrics,indent=2))
