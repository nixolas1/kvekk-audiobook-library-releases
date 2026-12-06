"""Original malicious metadata and high-index fixtures; no third-party content."""
import hashlib,pathlib,json
out=pathlib.Path(__file__).parent

def b(v):
 if isinstance(v,int):return b'i'+str(v).encode()+b'e'
 if isinstance(v,str):v=v.encode()
 if isinstance(v,bytes):return str(len(v)).encode()+b':'+v
 if isinstance(v,list):return b'l'+b''.join(map(b,v))+b'e'
 return b'd'+b''.join(b(k)+b(v[k]) for k in sorted(v))+b'e'

def write(name,files):
 info={'name':'Original','piece length':16384,'pieces':hashlib.sha1(b'\x00'*sum(f.get('length',0) for f in files)).digest(),'files':files}
 raw=b(info);(out/(name+'.torrent')).write_bytes(b({'info':info}));return hashlib.sha1(raw).hexdigest()
hashes={}
hashes['symlink']=write('symlink',[{'length':1,'path':['safe.wav']},{'length':0,'path':['escape'],'attr':'l','symlink path':['..','outside']}])
hashes['ancestor']=write('ancestor',[{'length':1,'path':['a']},{'length':1,'path':['a','b.wav']}])
hashes['high-index']=write('high-index',[{'length':1,'path':[f'file-{i:04}.wav']} for i in range(501)])
(out/'hashes.json').write_text(json.dumps(hashes,indent=2))
