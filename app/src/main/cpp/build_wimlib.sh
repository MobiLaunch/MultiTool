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
python3 - "$SOURCE_DIR/src/reference.c" <<'PY'
from pathlib import Path
import sys

source = Path(sys.argv[1])
text = source.read_text()
start = """{
	int ret;
	glob_t globbuf;

	/* Note: glob() is replaced in Windows native builds.  */
	ret = tglob("""
replacement = """{
#if defined(__ANDROID__)
	/* glob()/globfree() were added to Android libc in API 28.  MultiTool
	 * targets API 26, so use literal resource paths on Android.
	 */
	return reference_resource_path(info, refglob, open_flags);
#else
	int ret;
	glob_t globbuf;

	/* Note: glob() is replaced in Windows native builds.  */
	ret = tglob("""
end = """	globfree(&globbuf);
	return ret;
}

static int
reference_resource_globs"""
end_replacement = """	globfree(&globbuf);
	return ret;
#endif
}

static int
reference_resource_globs"""
if start not in text or end not in text:
    raise SystemExit("Could not locate the pinned wimlib reference glob implementation.")
text = text.replace(start, replacement, 1).replace(end, end_replacement, 1)
source.write_text(text)
PY
BUILD_TRIPLET="$(CC=cc "$SOURCE_DIR/build-aux/config.guess")"
echo "[wimlib] build triplet: $BUILD_TRIPLET; host triplet: $HOST_TRIPLET"
printf '%s\n' 'int main(void) { return 0; }' > "$OUTPUT_DIR/ndk-link-probe.c"
if ! "$CC" ${CFLAGS:-} ${LDFLAGS:-} -o "$OUTPUT_DIR/ndk-link-probe" "$OUTPUT_DIR/ndk-link-probe.c"; then
    echo "[wimlib] Android NDK compiler/linker probe failed." >&2
    exit 1
fi
rm -f "$OUTPUT_DIR/ndk-link-probe" "$OUTPUT_DIR/ndk-link-probe.c"
if ! ./configure --build="$BUILD_TRIPLET" --host="$HOST_TRIPLET" --without-fuse --without-ntfs-3g --disable-static --enable-shared > "$OUTPUT_DIR/configure.log" 2>&1; then
    echo "[wimlib] configure failed; configure output follows:" >&2
    cat "$OUTPUT_DIR/configure.log" >&2 || true
    echo "[wimlib] config.log diagnostic tail follows:" >&2
    cat config.log >&2 || true
    exit 1
fi
cat "$OUTPUT_DIR/configure.log"
if ! make -j2 V=1 libwim.la > "$OUTPUT_DIR/make.log" 2>&1; then
    echo "[wimlib] library build failed; make output follows:" >&2
    tail -n 240 "$OUTPUT_DIR/make.log" >&2 || true
    tail -n 120 config.log >&2 || true
    exit 1
fi
tail -n 30 "$OUTPUT_DIR/make.log"
test -f .libs/libwim.so
mkdir -p "$OUTPUT_DIR"
cp .libs/libwim.so "$OUTPUT_DIR/libwim.so"
