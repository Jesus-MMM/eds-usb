#!/bin/bash
set -eu
cd "$(dirname "$0")/../.."
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT
android="$ANDROID_HOME/platforms/android-36/android.jar"
cargo build --release --locked --manifest-path reader/native/Cargo.toml
"$JAVA_HOME/bin/javac" -cp "$android" -d "$classes" reader/tests/UsbTest.java \
    reader/src/main/java/org/eds/usb/{Vault,UsbDrive}.java
"$JAVA_HOME/bin/java" --enable-native-access=ALL-UNNAMED -Djava.library.path=reader/native/target/release \
    -cp "$classes:$android" org.eds.usb.UsbTest "$EDS_FIXTURES"
