#!/usr/bin/env python3
"""Build an isolated audio-focused FFmpeg candidate from the existing pinned sources.

Does not change Gradle, release locks, source caches, or installed apps. The parent
AAR's Java/resources, JNI wrapper and C++ runtime remain byte-identical. Candidate
libraries need Android converter, SAF/chapter, playback and ABI validation before use.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import tarfile
import zipfile

from build_ffmpeg_source_bundle import digest, verified_download

ROOT = Path(__file__).resolve().parent.parent
LIBRARIES = ('avcodec', 'avdevice', 'avfilter', 'avformat', 'avutil', 'swresample', 'swscale')


def run(args, cwd, log, env=None):
    with log.open('ab') as stream:
        stream.write(('\n$ ' + ' '.join(map(str, args)) + '\n').encode())
        stream.flush()
        subprocess.run(list(map(str, args)), cwd=cwd, env=env, stdout=stream, stderr=subprocess.STDOUT, check=True)


def extract(archive, destination):
    destination.mkdir(parents=True)
    with tarfile.open(archive) as source:
        members = source.getmembers()
        top = members[0].name.split('/')[0]
        source.extractall(destination, filter='data')
    contents = destination / top
    for item in contents.iterdir():
        item.rename(destination / item.name)
    contents.rmdir()


def validate_libraries(paths, parent, abi, tools):
    """Prove loader alignment and preserve every FFmpeg import of the original JNI wrapper."""
    exports = set()
    for path in paths:
        headers = subprocess.check_output([tools / 'llvm-readelf', '-lW', path], text=True)
        alignments = [int(line.split()[-1], 16) for line in headers.splitlines() if line.strip().startswith('LOAD')]
        if not alignments or any(value < 16384 for value in alignments):
            raise ValueError(f'ELF segment alignment below 16 KB: {path}')
        symbols = subprocess.check_output([tools / 'llvm-nm', '-D', '--defined-only', path], text=True)
        exports.update(line.split()[-1].split('@')[0] for line in symbols.splitlines() if line.split())
    wrapper_path = paths[0].parent / 'parent-ffmpegkit.so'
    with zipfile.ZipFile(parent) as archive:
        wrapper_path.write_bytes(archive.read(f'jni/{abi}/libffmpegkit.so'))
    imports = subprocess.check_output([tools / 'llvm-nm', '-D', '--undefined-only', wrapper_path], text=True)
    wrapper_path.unlink()
    required = {line.split()[-1].split('@')[0] for line in imports.splitlines() if line.split()}
    missing = {name for name in required if name.startswith(('av', 'swr_', 'sws_')) and name not in exports}
    if missing:
        raise ValueError(f'Missing original wrapper FFmpeg imports: {sorted(missing)}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--lock', type=Path, default=ROOT / 'scripts/ffmpeg-source-lock.json', help='Source lock, including standalone corresponding-source bundle lock')
    parser.add_argument('--scratch', required=True, type=Path, help='New output directory outside checkout')
    parser.add_argument('--cache', required=True, type=Path)
    parser.add_argument('--aar', required=True, type=Path)
    parser.add_argument('--ndk', required=True, type=Path)
    parser.add_argument('--abis', nargs='+', choices=('arm64-v8a', 'x86_64'), default=['arm64-v8a', 'x86_64'])
    parser.add_argument('--jobs', type=int, default=6)
    parser.add_argument('--fetch', action='store_true')
    args = parser.parse_args()
    scratch = args.scratch.resolve()
    if scratch.is_relative_to(ROOT) or scratch.exists():
        parser.error('--scratch must be a new directory outside the checkout')
    lock = json.loads(args.lock.read_text())
    if digest(args.aar) != lock.get('parentAarSha256', lock['aarSha256']):
        parser.error('Parent AAR differs from pinned source lock')
    revision = (args.ndk / 'source.properties').read_text()
    if not re.search(r'Pkg.Revision\s*=\s*27\.2\.12479018\b', revision):
        parser.error('Use pinned Android NDK r27c 27.2.12479018')
    host = 'darwin-x86_64' if platform.system() == 'Darwin' else 'linux-x86_64'
    toolchain = args.ndk.resolve() / 'toolchains/llvm/prebuilt' / host
    for binary in ('clang', 'llvm-readelf', 'llvm-nm', 'llvm-strip'):
        if not (toolchain / 'bin' / binary).is_file():
            parser.error(f'Missing NDK tool {binary}')
    if not all(shutil.which(tool) for tool in ('autoreconf', 'pkg-config')):
        parser.error('autoreconf and pkg-config required to build pinned Speex')
    if 'x86_64' in args.abis and not shutil.which('nasm'):
        parser.error('nasm required for x86_64 SIMD')
    archives = {}
    for name in ('ffmpegkit', 'ffmpeg', 'speex'):
        source = lock['sources'][name]
        archives[name] = verified_download(args.cache / source['archive'],
            f'https://codeload.github.com/{source["repository"]}/tar.gz/{source["commit"]}', source['sha256'], args.fetch)
    scratch.mkdir(parents=True)
    extract(archives['ffmpegkit'], scratch / 'wrapper')
    wrapper = scratch / 'wrapper/android-6.0-lts'
    manifest = {'parentAarSha256': digest(args.aar), 'ndkRevision': '27.2.12479018', 'abis': {},
                'sourceCommits': {name: lock['sources'][name]['commit'] for name in archives},
                'recipeSha256': digest(Path(__file__)), 'validation': 'native candidate; Android runtime verification required'}
    for abi in args.abis:
        source = scratch / abi / 'source'
        extract(archives['ffmpeg'], source)
        log = scratch / f'{abi}.log'
        patches = sorted((wrapper / 'patches/ffmpeg').glob('*.patch'))
        if len(patches) != 2:
            raise ValueError('Expected both pinned FFmpeg security patches')
        for patch in patches:
            run(['git', 'apply', '--check', patch], source, log)
            run(['git', 'apply', patch], source, log)
        # Exact functional adaptations in upstream scripts/android/ffmpeg.sh.
        path = source / 'libavutil/log.c'
        text = path.read_text()
        if text.count('static int av_log_level') != 1:
            raise ValueError('Unexpected upstream log-level declaration')
        path.write_text(text.replace('static int av_log_level', '__thread int av_log_level'))
        for target, addition in [('libavformat/file.c', 'libavformat_file.c'),
                                 ('libavutil/file.h', 'libavutil_file.h'),
                                 ('libavutil/file.c', 'libavutil_file.c')]:
            with (source / target).open('a') as output:
                output.write((wrapper / 'tools/protocols' / addition).read_text())
        path = source / 'libavformat/protocols.c'
        text = path.read_text()
        if text.count('extern const URLProtocol ff_file_protocol;') != 1:
            raise ValueError('Unexpected protocol registry')
        path.write_text(text.replace('extern const URLProtocol ff_file_protocol;',
            'extern const URLProtocol ff_file_protocol;\nextern const URLProtocol ff_saf_protocol;'))
        # Upstream explicitly groups every built-in audio/PCM/DPCM/ADPCM codec here.
        codecs = (source / 'libavcodec/allcodecs.c').read_text().split('/* audio codecs */', 1)[1].split('/* subtitles */', 1)[0]
        decoders = re.findall(r'extern const FFCodec ff_(\w+)_decoder;', codecs)
        required = {'aac', 'aac_latm', 'mp3', 'mp3float', 'flac', 'vorbis', 'opus', 'alac', 'pcm_s16le'}
        if not required.issubset(decoders):
            raise ValueError(f'Missing audiobook decoder declarations: {required - set(decoders)}')
        arch, triple, cpu = ('aarch64', 'aarch64-linux-android', 'armv8-a') if abi == 'arm64-v8a' else ('x86_64', 'x86_64-linux-android', 'x86-64')
        prefix = scratch / abi / 'install'
        cc = toolchain / 'bin' / f'{triple}24-clang'
        cxx = toolchain / 'bin' / f'{triple}24-clang++'
        speex = scratch / abi / 'speex'
        extract(archives['speex'], speex)
        speex_prefix = scratch / abi / 'speex-install'
        env = dict(os.environ)
        env.update(CC=str(cc), CXX=str(cxx), AR=str(toolchain / 'bin/llvm-ar'),
                   RANLIB=str(toolchain / 'bin/llvm-ranlib'), STRIP=str(toolchain / 'bin/llvm-strip'),
                   CFLAGS='-Os -fPIC -ffunction-sections -fdata-sections')
        run(['autoreconf', '-fi'], speex, log, env)
        run([speex / 'configure', f'--host={triple}', f'--prefix={speex_prefix}',
             '--with-pic', '--enable-static', '--disable-shared', '--disable-binaries',
             '--disable-fast-install'], speex, log, env)
        run(['make', f'-j{args.jobs}'], speex, log, env)
        run(['make', 'install'], speex, log, env)
        flags = ['--target-os=android', f'--arch={arch}', f'--cpu={cpu}', '--enable-cross-compile',
            f'--sysroot={toolchain / "sysroot"}', f'--cc={cc}', f'--cxx={cxx}',
            *[f'--{name}={toolchain / "bin" / ("llvm-" + name)}' for name in ('ar', 'nm', 'ranlib', 'strip')],
            f'--prefix={prefix}', '--enable-version3', '--disable-autodetect', '--enable-shared', '--disable-static',
            '--enable-pic', '--enable-jni', '--enable-pthreads', '--enable-small', '--enable-lto',
            '--disable-debug', '--disable-doc', '--disable-programs', '--disable-postproc',
            '--disable-network', '--disable-indevs', '--disable-outdevs', '--disable-hwaccels',
            '--disable-decoders', '--enable-decoder=' + ','.join(decoders + ['libspeex']),
            '--enable-libspeex', '--pkg-config=pkg-config', '--pkg-config-flags=--static',
            '--disable-encoders', '--enable-encoder=aac,pcm_s16le',
            '--disable-muxers', '--enable-muxer=mp4,ipod,null,hash,mov',
            '--disable-filters', '--enable-filter=abuffer,abuffersink,aformat,anull,aresample,asetpts,atrim',
            '--disable-v4l2-m2m', '--disable-mediacodec', '--disable-audiotoolbox', '--disable-videotoolbox',
            '--disable-openssl', '--disable-zlib',
            '--extra-cflags=-Os -fPIC -ffunction-sections -fdata-sections -Wno-error=implicit-function-declaration -Wno-error=incompatible-function-pointer-types',
            '--extra-ldflags=-Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384']
        env = dict(os.environ)
        env['PATH'] = str(toolchain / 'bin') + os.pathsep + env['PATH']
        env['PKG_CONFIG_LIBDIR'] = str(speex_prefix / 'lib/pkgconfig')
        env['PKG_CONFIG_PATH'] = ''
        run([source / 'configure', *flags], source, log, env)
        config = (source / 'config.h').read_text()
        components = (source / 'config_components.h').read_text()
        for name in ('MOV_DEMUXER', 'CONCAT_DEMUXER', 'FFMETADATA_DEMUXER', 'MP4_MUXER', 'IPOD_MUXER', 'NULL_MUXER',
                     'AAC_DECODER', 'MP3_DECODER', 'FLAC_DECODER', 'VORBIS_DECODER', 'OPUS_DECODER', 'LIBSPEEX_DECODER',
                     'AAC_ENCODER', 'PCM_S16LE_ENCODER', 'FILE_PROTOCOL', 'PIPE_PROTOCOL', 'SAF_PROTOCOL',
                     'MOV_MUXER', 'HASH_MUXER', 'AAX_DEMUXER', 'AFORMAT_FILTER', 'ARESAMPLE_FILTER', 'ANULL_FILTER', 'ASETPTS_FILTER', 'ATRIM_FILTER'):
            if f'#define CONFIG_{name} 1' not in config + components:
                raise ValueError(f'Required feature disabled: {name}')
        run(['make', f'-j{args.jobs}'], source, log, env)
        run(['make', 'install'], source, log, env)
        libraries = {}
        for library in LIBRARIES:
            path = prefix / 'lib' / f'lib{library}.so'
            run([toolchain / 'bin/llvm-strip', '--strip-unneeded', path], source, log)
            libraries[path.name] = {'sha256': digest(path), 'bytes': path.stat().st_size}
        validate_libraries([prefix / 'lib' / f'lib{library}.so' for library in LIBRARIES], args.aar, abi, toolchain / 'bin')
        (scratch / abi / 'configure-args.json').write_text(json.dumps(flags, indent=2) + '\n')
        manifest['abis'][abi] = {'libraries': libraries, 'audioDecoders': decoders,
            'patches': {p.name: digest(p) for p in patches}}
        print(f'{abi}: built {sum(item["bytes"] for item in libraries.values()):,} bytes', flush=True)
    candidate = scratch / 'ffmpeg-audio-candidate.aar'
    with zipfile.ZipFile(args.aar) as parent, zipfile.ZipFile(candidate, 'w') as output:
        for item in parent.infolist():
            parts = item.filename.split('/')
            if len(parts) == 3 and parts[0] == 'jni' and parts[1] in args.abis and parts[2] in {f'lib{x}.so' for x in LIBRARIES}:
                data = (scratch / parts[1] / 'install/lib' / parts[2]).read_bytes()
            else:
                data = parent.read(item.filename)
            output.writestr(item, data)
    manifest['candidateAarSha256'] = digest(candidate)
    (scratch / 'candidate-manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    print(f'{candidate}: SHA256 {digest(candidate)}', flush=True)


if __name__ == '__main__':
    main()
