#!/usr/bin/env bash
# Builds the native programs in app/src/main/jniLibs: proot (GPL-2.0, from Termux) with
# talloc (LGPL-3.0), and the terminal's small helper library.
# Needs gawk. Usage: ANDROID_NDK=/path/to/ndk tools/build-proot.sh
set -euo pipefail

PROOT_COMMIT=b1d5bc983ff1ea3cc5a75f014573c923bf2925d9
TALLOC_URL=http://archive.ubuntu.com/ubuntu/pool/main/t/talloc/talloc_2.4.2.orig.tar.gz
TALLOC_SHA256=85ecf9e465e20f98f9950a52e9a411e14320bc555fa257d87697b7e7a9b1d8a6

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/app/src/main/jniLibs"
TOOLS="${ANDROID_NDK:?Set ANDROID_NDK}/toolchains/llvm/prebuilt/linux-x86_64/bin"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
cd "$WORK"

curl -fsSL "$TALLOC_URL" -o talloc.tar.gz
echo "$TALLOC_SHA256  talloc.tar.gz" | sha256sum -c
tar xf talloc.tar.gz
git init -q proot
git -C proot fetch -q --depth 1 https://github.com/termux/proot "$PROOT_COMMIT"
git -C proot checkout -q FETCH_HEAD

# talloc is one C file; this replaces its configure step.
mkdir shim
cat > shim/replace.h <<'H'
#include <errno.h>
#include <limits.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/auxv.h>
#include <sys/types.h>
#include <unistd.h>
#define HAVE_VA_COPY 1
#define HAVE_CONSTRUCTOR_ATTRIBUTE 1
#define HAVE_SYS_AUXV_H 1
#define TALLOC_BUILD_VERSION_MAJOR 2
#define TALLOC_BUILD_VERSION_MINOR 4
#define TALLOC_BUILD_VERSION_RELEASE 2
#ifndef MIN
#define MIN(a, b) ((a) < (b) ? (a) : (b))
#endif
#define _PUBLIC_
H

build() {
  local abi=$1 triple=$2 dir="$WORK/$1"
  mkdir -p "$dir" "$OUT/$abi"
  local cc="$TOOLS/${triple}30-clang"
  "$cc" -O2 -fPIC -Ishim -I"$(echo talloc-*/)" -c talloc-*/talloc.c -o "$dir/talloc.o"
  "$TOOLS/llvm-ar" rcs "$dir/libtalloc.a" "$dir/talloc.o"
  cp talloc-*/talloc.h "$dir/"
  cp -r proot/src "$dir/src"
  # Android only unpacks files named lib*.so, so both programs get such names.
  # The flags go in the environment so that the makefile can add its own.
  CC="$cc" STRIP="$TOOLS/llvm-strip" OBJCOPY="$TOOLS/llvm-objcopy" OBJDUMP="$TOOLS/llvm-objdump" \
    CPPFLAGS="-I$dir" CFLAGS="-Wno-error=implicit-function-declaration -Wno-unused-parameter" LDFLAGS="-L$dir -Wl,-z,max-page-size=16384" PROOT_UNBUNDLE_LOADER=/nonexistent \
    make -s -C "$dir/src" proot
  "$TOOLS/llvm-strip" -o "$OUT/$abi/libproot.so" "$dir/src/proot"
  "$TOOLS/llvm-strip" -o "$OUT/$abi/libproot-loader.so" "$dir/src/loader/loader"
  "$cc" -std=c11 -Os -shared -fPIC -Wl,--gc-sections -Wl,-z,max-page-size=16384 -s "$ROOT/terminal/src/main/jni/termux.c" -o "$OUT/$abi/libtermux.so"
}

build arm64-v8a aarch64-linux-android
build x86_64 x86_64-linux-android
ls -l "$OUT"/*
