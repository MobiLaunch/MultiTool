#!/bin/bash
set -euo pipefail

VERSION="1.14.5"
ARCHIVE="wimlib-${VERSION}.tar.gz"
SHA256="84221a3abd5b91228f15f8e6065c335a336237b5738197b75bf419eea561a194"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

curl --fail --location --silent --show-error "https://wimlib.net/downloads/${ARCHIVE}" -o "$WORK/$ARCHIVE"
echo "$SHA256  $WORK/$ARCHIVE" | sha256sum --check
tar -xzf "$WORK/$ARCHIVE" -C "$WORK"
SOURCE="$WORK/wimlib-${VERSION}"
(
    cd "$SOURCE"
    ./configure --without-fuse --without-ntfs-3g --disable-static --enable-shared
    make -j2 wimlib-imagex
)
WIM="$SOURCE/wimlib-imagex"
test -x "$WIM"
export LD_LIBRARY_PATH="$SOURCE/.libs${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"

mkdir -p "$WORK/input" "$WORK/split"
for index in $(seq 1 8); do
    head -c 524288 /dev/urandom > "$WORK/input/payload-${index}.bin"
done

"$WIM" capture "$WORK/input" "$WORK/install.wim" "MultiTool split smoke" --compress=none --check --image-property WINDOWS/ARCH=9
"$WIM" split "$WORK/install.wim" "$WORK/split/INSTALL.SWM" 1 --check
shopt -s nullglob
PARTS=("$WORK"/split/INSTALL*.SWM)
if [[ "${#PARTS[@]}" -lt 2 ]]; then
    echo "Expected at least two SWM parts from the real WIM split." >&2
    exit 1
fi
for part in "${PARTS[@]}"; do
    size="$(stat -c '%s' "$part")"
    if [[ "$size" -le 0 || "$size" -gt 4294967295 ]]; then
        echo "SWM part is empty or exceeds FAT32's file limit: $part ($size bytes)" >&2
        exit 1
    fi
done

python3 - "${PARTS[@]}" <<'PY'
import sys

expected = b"MSWIM\0\0\0"
for path in sys.argv[1:]:
    with open(path, "rb") as stream:
        actual = stream.read(8)
    if actual != expected:
        raise SystemExit(f"SWM part has an invalid WIM signature: {path}")
PY
"$WIM" verify "$WORK/split/INSTALL.SWM" --ref="$WORK/split/INSTALL*.SWM"
"$WIM" join --check "$WORK/rejoined.wim" "${PARTS[@]}"
"$WIM" verify "$WORK/rejoined.wim"
"$WIM" apply "$WORK/rejoined.wim" 1 "$WORK/applied"
for source in "$WORK"/input/*; do
    cmp "$source" "$WORK/applied/$(basename "$source")"
done

if [[ -n "${MULTITOOL_WIM_FIXTURE_OUTPUT:-}" ]]; then
    mkdir -p "$(dirname "$MULTITOOL_WIM_FIXTURE_OUTPUT")"
    cp "$WORK/install.wim" "$MULTITOOL_WIM_FIXTURE_OUTPUT"
fi

echo "PASS: captured a real WIM, split into ${#PARTS[@]} SWM parts, verified, rejoined, and extracted every payload byte-for-byte."
