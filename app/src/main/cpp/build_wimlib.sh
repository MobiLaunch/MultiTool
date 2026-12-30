#!/bin/sh
set -eu
SOURCE_DIR="$1"
OUTPUT_DIR="$2"
HOST_TRIPLET="$3"
if ! grep -q -- '-version-info 42:0:27' "$SOURCE_DIR/Makefile.in"; then
    echo "Unexpected wimlib 1.14.5 libtool version stanza; refusing an unreviewed build." >&2
    exit 1
fi
sed -i 's/-version-info 42:0:27/-avoid-version/' "$SOURCE_DIR/Makefile.in"
cd "$SOURCE_DIR"
if ! ./configure --host="$HOST_TRIPLET" --without-fuse --without-ntfs-3g --disable-static --enable-shared; then
    echo "wimlib configure failed; diagnostic tail follows:" >&2
    tail -n 160 config.log >&2 || true
    exit 1
fi
if ! make -j2 libwim.la; then
    echo "wimlib library build failed; diagnostic tail follows:" >&2
    tail -n 160 config.log >&2 || true
    exit 1
fi
test -f .libs/libwim.so
mkdir -p "$OUTPUT_DIR"
cp .libs/libwim.so "$OUTPUT_DIR/libwim.so"
