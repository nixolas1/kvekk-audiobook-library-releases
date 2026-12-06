# Managed cloud development

Reuse the workspace's JDK, Android SDK and Gradle cache rather than reinstalling them on every run. From this checkout:

```sh
. scripts/cloud-env.sh
scripts/setup_cloud.sh
```

The preflight checks local Java, the project's compile SDK platform, platform-tools and the matching cached Gradle wrapper. It does not access the network, start an emulator, install packages, compile the app or prove dependencies resolve. It exits nonzero with the missing prerequisite. Provision a missing tool through the managed environment's supported setup workflow; the script deliberately does not silently download a replacement.

The environment script uses `/workspace/jdk`, `/workspace/android-sdk` and `/workspace/.gradle` when the corresponding caller setting is absent or invalid. Valid explicit `JAVA_HOME`, `ANDROID_HOME` (preferred over `ANDROID_SDK_ROOT`) and `GRADLE_USER_HOME` directories are retained. `MYAUDIOBOOKS_TOOL_ROOT` can select another parent directory. Source the script to affect the current shell; executing the setup script alone affects only its child process.

In the managed runtime, Gradle receives `/etc/ssl/certs/java/cacerts` through `GRADLE_OPTS` so Java trusts the runtime CA. Existing JVM options and explicit truststore choices are preserved. Proxy variables, authentication headers and secret-placeholder hooks are unchanged. The current `/workspace/.gradle/gradle.properties` supplies the sidecar's HTTP/HTTPS proxy host and port; a fresh cache must receive the runtime's supported Java proxy configuration before online resolution. Do not copy credentials into tracked files or disable TLS validation.

## Shell activation and optional warmup

```sh
scripts/setup_cloud.sh --install-shell-hook
# Only after the designated build worker has released Gradle ownership:
scripts/setup_cloud.sh --warmup
```

Hook installation appends one guarded block to the current user's `.profile` and `.bashrc`, preserving existing content. It activates only when the managed network policy file exists and the shell starts in the checkout's workspace root, checkout or a checkout subdirectory. Existing valid tool overrides are retained. For a shell started elsewhere, source `scripts/cloud-env.sh` after entering the checkout. Remove the block labelled `My Audiobooks managed cloud tools` from both files to undo activation.

Warmup runs only `./gradlew --console=plain help`. It can fetch missing wrapper/plugins/dependencies through the inherited runtime network settings and warm Gradle configuration; it does not refresh dependencies, build APKs or start devices. Respect the project's single Gradle/device owner. Actual app checks remain those in the [agent workflow](agent-workflow.md#builds-and-verification).

## Persistence limits

The tracked scripts and this guide travel with the repository. Installed shell hooks and `/workspace` caches apply to this existing environment only if its filesystem is retained. They do not change hosted environment configuration, provision an empty replacement VM or guarantee a future instance retains caches. The available cloud status/diagnostic tools do not provide a configuration-update workflow. A reusable hosted setup command is `sh /workspace/myaudiobooks/scripts/setup_cloud.sh --install-shell-hook` once the checkout and cached tools have been provisioned.

The complete Android 28 x86_64 image can support opt-in disposable software-emulator verification; an empty Android 36 image directory is not a usable image. Setup deliberately leaves all emulators and user app data alone.

## Verified in the current workspace

On 24 October 2026, the working tree's default preflight completed in 0.006 seconds; preflight plus initial hook installation took 0.024 seconds. After the app verifier released build/device ownership, opt-in Gradle `help` succeeded in 0.702 seconds using the existing warm cache. These are observations from this environment, not cold-instance timing promises. Four focused Python tests passed, including quoted paths, preserved overrides, idempotence, default preflight without Gradle, and installed hook scope; a clean-environment login shell starting in `/workspace` activated the cached toolchain. No emulator was started by setup.

## Opt-in device readiness and batched captures

After sourcing `scripts/cloud-env.sh`, the designated device worker can request a read-only report for one exact serial:

```sh
scripts/setup_cloud.sh --device-serial emulator-5554
# Optionally save the current screen to a new file for actual visual inspection:
python3 scripts/android_preflight.py --serial emulator-5554 --screen /tmp/current-android-screen.png
```

Setup prints the active Java, SDK and Gradle cache paths. Shell activation also exposes the installed SDK emulator executable when available, using the selected SDK. The device report identifies the selected adb, installed emulator executable and available AVD names, boot status, SystemUI process, normal font size and existing `redesignqa`/`dialqa` packages. It checks screenshot transport and reports whether `/dev/kvm` is accessible. It never starts an emulator, installs or clears packages, changes font size, or touches the listener's library. Existing QA packages are reported for isolation planning; the capture harness still refuses to replace them.

A boot flag and a SystemUI process do not establish a usable rendered screen. Inspect the optional PNG for a complete status/navigation region, an unlocked destination and actual content before relying on it. A valid PNG alone can still show a blank or stuck screen. Preflight does not verify app navigation or playback. No-KVM environments may use an explicitly chosen disposable AVD with `-accel off -gpu swiftshader -no-snapshot`; software rendering can be slow, and the worker must still inspect the actual frame. Choose from the reported AVD list rather than assuming a system-image directory is usable. Setup never launches this fallback automatically.

Batch compatible listener fixtures in one QA build:

```sh
python3 scripts/ui_design_check.py --case series-overview --case backup \
  --serial emulator-5554 --output /tmp/listener-captures --plan
```

`series-overview` selects its own journey-test class and shares `app.mybooks.redesignqa` with the existing capture cases. Repeat `--case` for relevant surfaces; `dialqa` tests remain a separate package/build group and cannot be mixed into this invocation. Remove `--plan` only when build/device ownership is available.

For another capture of the exact same source tree, pass `--reuse-build /tmp/listener-captures` with a new `--output` directory. The harness skips Gradle only when the previous capture succeeded and its source identity matches; it verifies both current APK hashes against that manifest, then rechecks isolated package IDs and matching signatures before installing. Changed sources, missing/replaced build outputs or unsuccessful prior evidence require a rebuild. This reuses APKs, not previously installed QA data; normal cleanup and package-isolation rules remain in force. Plan mode reports the skipped build but does not validate artifacts or access a device.

Capture extraction first tries `adb pull`. When Android scoped storage refuses shell access, it reads the same app-specific fixture through the debuggable QA package using `adb exec-out run-as … cat …`, keeping binary stdout separate from diagnostics. Each PNG/JSON is checked in a new partial file before becoming evidence; existing captures are never overwritten. The manifest records the transfer method, and per-file logs remain available if both methods fail. This fallback changes neither device storage permissions nor the listener's app data.
