#!/bin/bash
set -e
cd "$(dirname "$0")/android"
curl -s --max-time 5 -x http://127.0.0.1:8899 -o /dev/null https://dl.google.com/ 2>/dev/null || \
  (cd ~/workspace/chrome-devtools-cli && nohup node relay.mjs >/tmp/relay.log 2>&1 & sleep 2)
export JAVA_HOME=~/workspace/toolchain/jdk21
export ANDROID_HOME=~/workspace/toolchain/android-sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME
unset http_proxy https_proxy HTTP_PROXY HTTPS_PROXY all_proxy ALL_PROXY
PROXY_OPTS="-Djavax.net.ssl.trustStore=$HOME/workspace/muse-deck-switcher/cacerts -Djavax.net.ssl.trustStorePassword=changeit -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=8899 -Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=8899"
export GRADLE_OPTS="$PROXY_OPTS"
mkdir -p ../.gradle-home
cat > ../.gradle-home/gradle.properties <<EOF2
org.gradle.jvmargs=-Xmx1536m -Dfile.encoding=UTF-8
org.gradle.workers.max=1
kotlin.incremental=false
systemProp.http.proxyHost=127.0.0.1
systemProp.http.proxyPort=8899
systemProp.https.proxyHost=127.0.0.1
systemProp.https.proxyPort=8899
systemProp.http.nonProxyHosts=localhost|127.0.0.1
systemProp.https.nonProxyHosts=localhost|127.0.0.1
systemProp.javax.net.ssl.trustStore=$HOME/workspace/muse-deck-switcher/cacerts
systemProp.javax.net.ssl.trustStorePassword=changeit
EOF2
echo "sdk.dir=$ANDROID_HOME" > local.properties
set -a; . ~/workspace/muse-switcher-android/keystore/keystore.properties; set +a
export MUSEDECK_KEYSTORE_PATH=~/workspace/muse-switcher-android/keystore/muse-switcher.jks
export MUSEDECK_KEYSTORE_TYPE=JKS
export MUSEDECK_KEYSTORE_PASSWORD="${storePassword:-$STORE_PASSWORD}"
export MUSEDECK_KEY_ALIAS="${keyAlias:-$KEY_ALIAS}"
export MUSEDECK_KEY_PASSWORD="${keyPassword:-$KEY_PASSWORD}"
GRADLE_USER_HOME="$HOME/workspace/muse-deck-switcher/.gradle-home" JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true -Djavax.net.ssl.trustStore=$HOME/workspace/muse-deck-switcher/cacerts -Djavax.net.ssl.trustStorePassword=changeit" ~/workspace/muse-switcher-lucaisgrowing-indo/gradle-8.9/bin/gradle assembleClone1Release --no-daemon --max-workers=1 -x lintVitalAnalyzeClone1Release $PROXY_OPTS
GRADLE_USER_HOME="$HOME/workspace/muse-deck-switcher/.gradle-home" JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true -Djavax.net.ssl.trustStore=$HOME/workspace/muse-deck-switcher/cacerts -Djavax.net.ssl.trustStorePassword=changeit" ~/workspace/muse-switcher-lucaisgrowing-indo/gradle-8.9/bin/gradle assembleClone2Release --no-daemon --max-workers=1 -x lintVitalAnalyzeClone2Release $PROXY_OPTS
GRADLE_USER_HOME="$HOME/workspace/muse-deck-switcher/.gradle-home" JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true -Djavax.net.ssl.trustStore=$HOME/workspace/muse-deck-switcher/cacerts -Djavax.net.ssl.trustStorePassword=changeit" ~/workspace/muse-switcher-lucaisgrowing-indo/gradle-8.9/bin/gradle assembleClone3Release --no-daemon --max-workers=1 -x lintVitalAnalyzeClone3Release $PROXY_OPTS
find app/build/outputs/apk -name "*.apk"
