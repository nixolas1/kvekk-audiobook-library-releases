from pathlib import Path
import json,subprocess,os
here=Path(__file__).resolve().parent
root=here.parents[3]
cache=Path('/workspace/.gradle/caches/modules-2/files-2.1')
cp=str(root/'shared-core/build/classes/kotlin/jvm/main')+':'+':'.join(str(j) for m in ['org.jetbrains.kotlin/kotlin-stdlib','org.jetbrains.kotlinx/kotlinx-serialization-core-jvm'] for j in (cache/m).glob('**/*.jar'))
subprocess.run(['/workspace/jdk/bin/javac','-cp',cp,'-d','/tmp',str(here/'AbbCapturedProbe.java')],check=True)
r=json.load(open(here/'abb-live-baseline-manual-review.json'))
counts={'true_positive':0,'false_positive':0,'false_negative':0,'true_negative':0,'unresolved':0}
for b in r['books']:
 if 'seed' not in b:continue
 seed=b['seed'];base=['/workspace/jdk/bin/java','-cp','/tmp:'+cp,'AbbCapturedProbe',seed['title'],seed['author'],seed['series']]
 b['rechecked_query']=subprocess.check_output(base,text=True).strip()
 for c in b['candidates']:
  c['rechecked_accepted']=subprocess.check_output(base+[c['title'],c['author']],text=True).strip()=='true'
  truth=c['manual_same_work'];actual=c['rechecked_accepted']
  key='unresolved' if truth is None else 'true_positive' if truth and actual else 'false_negative' if truth else 'false_positive' if actual else 'true_negative'
  counts[key]+=1
r['recheck_counts']=counts
Path('/tmp/abb-live-rechecked.json').write_text(json.dumps(r,indent=2)+'\n');print(counts)
for b in r['books']:
 if 'seed' in b:print(b['selected_series'],b['selected_volume'],b['rechecked_query'])
