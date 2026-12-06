# Source this file to reuse the managed workspace toolchain and caches.
# No network, downloads, builds or device changes happen here.
_mab_tools=${MYAUDIOBOOKS_TOOL_ROOT:-/workspace}
if { [ -z "${JAVA_HOME:-}" ] || [ ! -x "${JAVA_HOME:-}/bin/java" ]; } && [ -x "$_mab_tools/jdk/bin/java" ]; then
    JAVA_HOME=$_mab_tools/jdk
fi
if [ -n "${JAVA_HOME:-}" ] && [ -x "${JAVA_HOME:-}/bin/java" ]; then
    export JAVA_HOME
    case :$PATH: in *:"$JAVA_HOME/bin":*) ;; *) PATH=$JAVA_HOME/bin:$PATH ;; esac
fi
if [ -d "${ANDROID_HOME:-}/platforms" ]; then
    ANDROID_SDK_ROOT=$ANDROID_HOME
elif [ -d "${ANDROID_SDK_ROOT:-}/platforms" ]; then
    ANDROID_HOME=$ANDROID_SDK_ROOT
elif [ -d "$_mab_tools/android-sdk/platforms" ]; then
    ANDROID_HOME=$_mab_tools/android-sdk
    ANDROID_SDK_ROOT=$ANDROID_HOME
fi
if [ -d "${ANDROID_HOME:-}/platform-tools" ]; then
    case :$PATH: in *:"$ANDROID_HOME/platform-tools":*) ;; *) PATH=$ANDROID_HOME/platform-tools:$PATH ;; esac
fi
if [ -x "${ANDROID_HOME:-}/emulator/emulator" ]; then
    case :$PATH: in *:"$ANDROID_HOME/emulator":*) ;; *) PATH=$ANDROID_HOME/emulator:$PATH ;; esac
fi
export PATH
if [ -n "${ANDROID_HOME:-}" ]; then export ANDROID_HOME ANDROID_SDK_ROOT; fi
if [ ! -d "${GRADLE_USER_HOME:-}" ] && [ -d "$_mab_tools/.gradle" ]; then
    GRADLE_USER_HOME=$_mab_tools/.gradle
fi
if [ -n "${GRADLE_USER_HOME:-}" ]; then export GRADLE_USER_HOME; fi
# Keep injected proxy/authentication settings and caller-supplied JVM options.
# Use the OS truststore containing the managed runtime CA, never disable TLS.
if [ -r /etc/codex/network-policy.json ] && [ -r /etc/ssl/certs/java/cacerts ]; then
    case "${GRADLE_OPTS:-} ${JAVA_TOOL_OPTIONS:-} ${JDK_JAVA_OPTIONS:-}" in
        *-Djavax.net.ssl.trustStore=*) ;;
        *) GRADLE_OPTS="${GRADLE_OPTS:+$GRADLE_OPTS }-Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts"; export GRADLE_OPTS ;;
    esac
fi
unset _mab_tools
