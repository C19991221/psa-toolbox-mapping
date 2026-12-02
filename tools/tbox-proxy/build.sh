#!/bin/sh
# Build the 32-bit ARM root proxy. Requires:
#   NDK         - Android NDK r28 (arm64 host)
#   DBUS_DEV    - directory containing usr/include/dbus-1.0 and
#                 usr/lib/arm-linux-gnueabihf/dbus-1.0/include
#   CAR_LIBS    - directory containing the car's 32-bit libdbus-1.so
set -eu
: "${NDK:?set NDK}"
: "${DBUS_DEV:?set DBUS_DEV}"
: "${CAR_LIBS:?set CAR_LIBS}"
CC="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/armv7a-linux-androideabi28-clang"
OUT="$(dirname "$0")/../../app/src/main/assets/tboxproxyd"
"$CC" -O2 -fPIE -pie \
  -I"$DBUS_DEV/usr/include/dbus-1.0" \
  -I"$DBUS_DEV/usr/lib/arm-linux-gnueabihf/dbus-1.0/include" \
  "$(dirname "$0")/tboxproxyd.c" \
  -L"$CAR_LIBS" -ldbus-1 -llog \
  -Wl,-rpath-link,"$CAR_LIBS" \
  -o "$OUT"
chmod 755 "$OUT"
file "$OUT"
