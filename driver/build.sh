#!/bin/sh
# Builds the DirectShow virtual camera (64-bit and 32-bit) with MinGW-w64.
set -e
cd "$(dirname "$0")"
build() {
  for f in streams UnityCaptureFilter; do
    $1-w64-mingw32-g++-posix -include compat.h -c -O2 -DNDEBUG -DUNICODE -D_UNICODE -fpermissive -w $f.cpp -o /tmp/$2-$f.o &
  done; wait
  $1-w64-mingw32-g++-posix -shared -static -s -Wl,--enable-stdcall-fixup -o $3 /tmp/$2-streams.o /tmp/$2-UnityCaptureFilter.o UnityCaptureFilter.def \
    -lstrmiids -lole32 -loleaut32 -luuid -lwinmm -lgdi32 -luser32 -ladvapi32
}
build x86_64 64 ../assets/PhoneCam64.dll
build i686 32 ../assets/PhoneCam32.dll
