#!/usr/bin/env python3
"""Pinned native torrent dependency build. Run only by the designated build owner."""
import argparse, hashlib, json, os, pathlib, shutil, subprocess, tarfile, urllib.request

SOURCES = {
    'libtorrent': ('https://github.com/arvidn/libtorrent/releases/download/v2.1.2/libtorrent-rasterbar-2.1.2.tar.gz', '3362546d9cd71b9e49ee6cac7d3f1f914ce9cdb217c86b63d5b22cbed0334dbc'),
    'openssl': ('https://github.com/openssl/openssl/releases/download/openssl-3.5.9/openssl-3.5.9.tar.gz', '603f5602e2eef00d77fbd429d34dcd5822bb301757a1bc9cdb24c670f1eb859a'),
    'boost': ('https://archives.boost.io/release/1.92.0/source/boost_1_92_0.tar.bz2', '5c1d40cb8e19adbf740a4ec2da35b3e58f3f5804b1dce44deb53df72193cbc6c'),
}
def run(args, cwd=None, env=None):
    print('+ ' + ' '.join(map(str,args)), flush=True)
    subprocess.run(list(map(str,args)), cwd=cwd, env=env, check=True)
def source(name, cache):
    url,digest=SOURCES[name]; archive=cache/pathlib.Path(url).name
    if not archive.exists():
        temporary=archive.with_suffix(archive.suffix+'.part')
        with urllib.request.urlopen(url,timeout=120) as response, temporary.open('wb') as out: shutil.copyfileobj(response,out)
        temporary.replace(archive)
    if hashlib.sha256(archive.read_bytes()).hexdigest()!=digest: raise RuntimeError('Checksum mismatch: '+name)
    folder=cache/(name+'-source')
    if not folder.exists():
        folder.mkdir()
        with tarfile.open(archive) as tar:
            for member in tar.getmembers():
                path=(folder/member.name).resolve()
                if not path.is_relative_to(folder.resolve()) or member.isdev(): raise RuntimeError('Unsafe source archive')
                if member.issym() or member.islnk():
                    target=(path.parent/member.linkname).resolve() if member.issym() else (folder/member.linkname).resolve()
                    if not target.is_relative_to(folder.resolve()): raise RuntimeError('Unsafe source link')
            tar.extractall(folder, filter='data')
    children=[p for p in folder.iterdir() if p.is_dir()]
    if len(children)!=1: raise RuntimeError('Unexpected source root '+name)
    return children[0]
def configure_tools():
    if not shutil.which('cmake') or not shutil.which('ninja'):
        candidates=sorted((pathlib.Path.home()/'Library/Android/sdk/cmake').glob('*/bin'),reverse=True)
        for folder in candidates:
            if (folder/'cmake').is_file() and (folder/'ninja').is_file():
                os.environ['PATH']=str(folder)+os.pathsep+os.environ.get('PATH',''); break
    if not shutil.which('cmake') or not shutil.which('ninja'): raise RuntimeError('CMake and Ninja required')
def fingerprint(root):
    def output(args): return subprocess.check_output(args,text=True).strip()
    files=[root/'scripts/build_ios_torrent.py']+sorted((root/'ios/NativeTorrent').glob('*.cpp'))+sorted((root/'ios/NativeTorrent').glob('*.mm'))+[root/'ios/NativeTorrent/CMakeLists.txt',root/'ios/NativeTorrent/trust-hook.patch']+sorted((root/'ios/NativeTorrent/include').glob('*'))
    return {'inputs':{str(p.relative_to(root)):hashlib.sha256(p.read_bytes()).hexdigest() for p in files},
            'sources':SOURCES,'xcode':output(['xcodebuild','-version']),
            'sdks':{sdk:output(['xcrun','--sdk',sdk,'--show-sdk-path']) for sdk in ['iphoneos','iphonesimulator']},
            'tools':{name:{'path':shutil.which(name),'version':output([name,'--version'])} for name in ['cmake','ninja']}}
def product_hashes(folder):
    return {str(p.relative_to(folder)):hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(folder.rglob('*')) if p.is_file()}
def main():
    parser=argparse.ArgumentParser(); parser.add_argument('--work',type=pathlib.Path,default=pathlib.Path('/tmp/myaudiobooks-ios-torrent-build'))
    parser.add_argument('--dependencies-only',action='store_true'); parser.add_argument('--jobs',type=int,default=4)
    args=parser.parse_args(); root=pathlib.Path(__file__).resolve().parents[1]
    configure_tools()
    work=args.work.resolve(); work.mkdir(parents=True,exist_ok=True); cache=work/'sources'; cache.mkdir(exist_ok=True)
    output=root/'ios/NativeTorrent/Frameworks/NativeTorrent.xcframework'
    receipt=work/'framework-cache.json'; identity=fingerprint(root)
    # JSON round-trip normalizes source tuples for stable comparison with the saved receipt.
    identity=json.loads(json.dumps(identity))
    if not args.dependencies_only and output.exists() and receipt.exists():
        prior=json.loads(receipt.read_text())
        if prior.get('identity')==identity and prior.get('products')==product_hashes(output):
            print('Verified NativeTorrent XCFramework cache: '+str(output)); return
    inputs={name:source(name,cache) for name in SOURCES}
    patch=root/'ios/NativeTorrent/trust-hook.patch'; torrent=inputs['libtorrent']
    marker=torrent/'.myaudiobooks-trust-patched'
    if not marker.exists():
        run(['patch','--batch','-p1','-i',patch],cwd=torrent); marker.write_text(hashlib.sha256(patch.read_bytes()).hexdigest())
    elif marker.read_text()!=hashlib.sha256(patch.read_bytes()).hexdigest():
        # Replace only this harness-owned source tree from its checksum-verified archive.
        # This also removes obsolete patch sites; architecture/OpenSSL caches stay intact.
        shutil.rmtree(cache/'libtorrent-source')
        torrent=source('libtorrent',cache)
        inputs['libtorrent']=torrent
        marker=torrent/'.myaudiobooks-trust-patched'
        run(['patch','--batch','-p1','-i',patch],cwd=torrent)
        marker.write_text(hashlib.sha256(patch.read_bytes()).hexdigest())
    products=[]
    for sdk,target in [('iphoneos','ios64-xcrun'),('iphonesimulator','iossimulator-arm64-xcrun')]:
        build=work/sdk; build.mkdir(exist_ok=True); openssl=build/'openssl'; prefix=build/'prefix'; prefix.mkdir(exist_ok=True)
        if not (prefix/'lib/libssl.a').exists():
            if not openssl.exists(): shutil.copytree(inputs['openssl'],openssl)
            env=os.environ.copy(); env['IPHONEOS_DEPLOYMENT_TARGET']='26.0'
            run(['perl','Configure',target,'no-shared','no-tests','no-module','--prefix='+str(prefix),'-mios-version-min=26.0' if sdk=='iphoneos' else '-mios-simulator-version-min=26.0'],cwd=openssl,env=env)
            run(['make','-j'+str(args.jobs)],cwd=openssl,env=env);run(['make','install_sw'],cwd=openssl,env=env)
        cmake=build/'libtorrent'
        run(['cmake','-S',torrent,'-B',cmake,'-G','Ninja','-DCMAKE_SYSTEM_NAME=iOS','-DCMAKE_OSX_SYSROOT='+sdk,
             '-DCMAKE_OSX_ARCHITECTURES=arm64','-DCMAKE_OSX_DEPLOYMENT_TARGET=26.0','-DCMAKE_BUILD_TYPE=Release',
             '-DCMAKE_CXX_STANDARD=17','-DCMAKE_POSITION_INDEPENDENT_CODE=ON','-DBUILD_SHARED_LIBS=OFF',
             '-Dbuild_tests=OFF','-Dbuild_examples=OFF','-Dbuild_tools=OFF','-Dpython-bindings=OFF','-Dlogging=OFF',
             '-Di2p=OFF','-Dwebtorrent=OFF','-Ddht=ON','-Dencryption=ON','-DCMAKE_CXX_FLAGS=-DMYAUDIOBOOKS_IOS_TRUST=1 -DMYAUDIOBOOKS_PATCH_'+hashlib.sha256(patch.read_bytes()).hexdigest()+'=1',
             '-DBOOST_ROOT='+str(inputs['boost']),'-DBOOST_INCLUDEDIR='+str(inputs['boost']),'-DBoost_INCLUDE_DIR='+str(inputs['boost']),'-DBoost_NO_SYSTEM_PATHS=ON',
             '-DBoost_NO_BOOST_CMAKE=ON','-DCMAKE_POLICY_DEFAULT_CMP0167=OLD','-DOPENSSL_ROOT_DIR='+str(prefix),'-DOPENSSL_USE_STATIC_LIBS=ON',
             '-DOPENSSL_INCLUDE_DIR='+str(prefix/'include'),'-DOPENSSL_CRYPTO_LIBRARY='+str(prefix/'lib/libcrypto.a'),
             '-DOPENSSL_SSL_LIBRARY='+str(prefix/'lib/libssl.a'),'-DCMAKE_FIND_ROOT_PATH_MODE_PACKAGE=NEVER',
             '-DCMAKE_DISABLE_FIND_PACKAGE_GnuTLS=TRUE','-DCMAKE_DISABLE_FIND_PACKAGE_LibGcrypt=TRUE',
             '-DCMAKE_INSTALL_PREFIX='+str(prefix)])
        run(['cmake','--build',cmake,'--parallel',str(args.jobs)]);run(['cmake','--install',cmake])
        if not args.dependencies_only:
            bridge=build/'bridge'
            run(['cmake','-S',root/'ios/NativeTorrent','-B',bridge,'-G','Ninja','-DCMAKE_SYSTEM_NAME=iOS',
                 '-DCMAKE_OSX_SYSROOT='+sdk,'-DCMAKE_OSX_ARCHITECTURES=arm64','-DCMAKE_OSX_DEPLOYMENT_TARGET=26.0',
                 '-DCMAKE_BUILD_TYPE=Release','-DCMAKE_PREFIX_PATH='+str(prefix),'-DCMAKE_FIND_ROOT_PATH_MODE_PACKAGE=NEVER',
                 '-DBOOST_ROOT='+str(inputs['boost']),'-DBoost_INCLUDE_DIR='+str(inputs['boost']),'-DBoost_NO_SYSTEM_PATHS=ON',
                 '-DBoost_NO_BOOST_CMAKE=ON','-DCMAKE_POLICY_DEFAULT_CMP0167=OLD',
                 '-DOPENSSL_INCLUDE_DIR='+str(prefix/'include'),'-DOPENSSL_CRYPTO_LIBRARY='+str(prefix/'lib/libcrypto.a'),
                 '-DOPENSSL_SSL_LIBRARY='+str(prefix/'lib/libssl.a'),'-DCMAKE_DISABLE_FIND_PACKAGE_GnuTLS=TRUE'])
            run(['cmake','--build',bridge,'--parallel',str(args.jobs)])
            archives=list((prefix/'lib').glob('libtorrent-rasterbar*.a'))
            if len(archives)!=1: raise RuntimeError('Expected one pinned libtorrent archive')
            combined=build/'libNativeTorrent.a'
            run(['xcrun','libtool','-static','-o',combined,bridge/'libMyAudiobooksNativeTorrent.a',archives[0],prefix/'lib/libssl.a',prefix/'lib/libcrypto.a'])
            products.append(combined)
        else:
            products.append(prefix)
    manifest={'sources':{key:{'url':val[0],'sha256':val[1]} for key,val in SOURCES.items()},'platforms':['iphoneos-arm64','iphonesimulator-arm64'],'deploymentTarget':'26.0','patchSHA256':hashlib.sha256(patch.read_bytes()).hexdigest()}
    (work/'dependency-manifest.json').write_text(json.dumps(manifest,indent=2))
    if args.dependencies_only: print('Dependency archives ready: '+str(work)); return
    output=root/'ios/NativeTorrent/Frameworks/NativeTorrent.xcframework'
    output.parent.mkdir(parents=True,exist_ok=True)
    if output.exists(): shutil.rmtree(output)
    run(['xcodebuild','-create-xcframework','-library',products[0],'-headers',root/'ios/NativeTorrent/include',
         '-library',products[1],'-headers',root/'ios/NativeTorrent/include','-output',output])
    receipt.write_text(json.dumps({'identity':identity,'products':product_hashes(output)},indent=2))
    print('NativeTorrent XCFramework ready: '+str(output))
if __name__=='__main__':main()
