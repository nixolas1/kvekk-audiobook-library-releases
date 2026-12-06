#!/usr/bin/env python3
"""Original offline test certificates. Requires OpenSSL only to regenerate, not to run tests."""
import pathlib, subprocess, tempfile
out=pathlib.Path(__file__).resolve().parent
with tempfile.TemporaryDirectory() as tmp:
 p=pathlib.Path(tmp)
 def run(*args): subprocess.run(['openssl',*map(str,args)],cwd=p,check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
 run('req','-x509','-newkey','rsa:2048','-nodes','-keyout','root.key','-out','root.pem','-days','3650','-subj','/CN=My Audiobooks Original Offline Test Root','-addext','basicConstraints=critical,CA:TRUE','-addext','keyUsage=critical,keyCertSign,cRLSign')
 run('req','-new','-newkey','rsa:2048','-nodes','-keyout','leaf.key','-out','leaf.csr','-subj','/CN=tracker.fixture.invalid')
 (p/'leaf.ext').write_text('basicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\nsubjectAltName=DNS:tracker.fixture.invalid,IP:127.0.0.1,IP:::1\n')
 run('x509','-req','-in','leaf.csr','-CA','root.pem','-CAkey','root.key','-CAcreateserial','-out','leaf.pem','-days','365','-extfile','leaf.ext')
 for name in ['root','leaf']: run('x509','-in',name+'.pem','-outform','DER','-out',out/(name+'.der'))
# Temporary private keys are deleted and never packaged.
