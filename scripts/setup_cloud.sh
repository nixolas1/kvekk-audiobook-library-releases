#!/bin/sh
# Fast, offline preflight; optional shell activation and Gradle configuration warmup.
set -eu
_mab_repo=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
_mab_warmup=false
_mab_hooks=false
_mab_serial=
while [ "$#" -gt 0 ]; do
    _mab_arg=$1
    shift
    case $_mab_arg in
        --device-serial) [ "$#" -gt 0 ] || { echo "--device-serial needs a serial" >&2; exit 2; }; _mab_serial=$1; shift ;;
        --warmup) _mab_warmup=true ;;
        --install-shell-hook) _mab_hooks=true ;;
        --help) echo 'Usage: scripts/setup_cloud.sh [--install-shell-hook] [--warmup] [--device-serial SERIAL]'; exit 0 ;;
        *) echo "Unknown option: $_mab_arg" >&2; exit 2 ;;
    esac
done
. "$_mab_repo/scripts/cloud-env.sh"
_mab_failed=0
_mab_check() {
    if [ "$1" = yes ]; then printf 'Ready: %s\n' "$2"; else printf 'Missing: %s\n' "$2" >&2; _mab_failed=1; fi
}
_mab_check "$(test -x "${JAVA_HOME:-}/bin/java" && echo yes || echo no)" 'JDK java executable'
_mab_sdk=$(sed -n 's/^[[:space:]]*compileSdk = \([0-9]*\).*/\1/p' "$_mab_repo/app/build.gradle.kts")
_mab_check "$(test -f "${ANDROID_HOME:-}/platforms/android-$_mab_sdk/android.jar" && echo yes || echo no)" "Android SDK platform $_mab_sdk"
_mab_check "$(test -x "${ANDROID_HOME:-}/platform-tools/adb" && echo yes || echo no)" 'Android platform-tools'
_mab_version=$(sed -n 's/.*gradle-\([0-9.]*\)-bin.zip/\1/p' "$_mab_repo/gradle/wrapper/gradle-wrapper.properties")
_mab_cached=$(find "${GRADLE_USER_HOME:-/nonexistent}/wrapper/dists/gradle-$_mab_version-bin" -name gradle -type f 2>/dev/null | head -n 1 || true)
_mab_check "$(test -n "$_mab_cached" && echo yes || echo no)" "Gradle $_mab_version wrapper cache"
[ "$_mab_failed" -eq 0 ] || exit 1
printf '%s\n' 'Local tools ready; dependencies and app builds have not been checked.'
printf 'Active: JAVA_HOME=%s ANDROID_HOME=%s GRADLE_USER_HOME=%s\n' "${JAVA_HOME:-}" "${ANDROID_HOME:-}" "${GRADLE_USER_HOME:-}"
if [ -n "$_mab_serial" ]; then
    python3 "$_mab_repo/scripts/android_preflight.py" --serial "$_mab_serial"
fi
if [ "$_mab_hooks" = true ]; then
    git -C "$_mab_repo" config core.hooksPath .githooks || true
    python3 - "$_mab_repo" <<'PY'
from pathlib import Path
import shlex
import sys
repo = Path(sys.argv[1])
workspace = repo.parent
script = shlex.quote(str(repo / 'scripts/cloud-env.sh'))
block = '\n# My Audiobooks managed cloud tools\n'
block += 'if [ -r /etc/codex/network-policy.json ] && [ -r ' + script + ' ]; then\n'
block += '    case "$PWD" in ' + shlex.quote(str(workspace)) + '|' + shlex.quote(str(repo)) + '|' + shlex.quote(str(repo)) + '/*) . ' + script + ' ;; esac\nfi\n'
for name in ('.profile', '.bashrc'):
    path = Path.home() / name
    previous = path.read_text() if path.exists() else ''
    if '# My Audiobooks managed cloud tools' not in previous:
        with path.open('a') as stream:
            stream.write(block)
print('Shell hooks installed (existing startup content preserved).')
PY
fi
if [ "$_mab_warmup" = true ]; then
    cd "$_mab_repo"
    ./gradlew --console=plain help
fi
