#!/usr/bin/env bash
set -euo pipefail

APK="${1:?Usage: check-16kb-apk.sh APK READelf ZIPALIGN}"
READELF="${2:?Missing llvm-readelf path}"
ZIPALIGN="${3:?Missing zipalign path}"

[[ -f "$APK" ]] || { echo "APK not found: $APK" >&2; exit 2; }
[[ -x "$READELF" ]] || { echo "llvm-readelf not executable: $READELF" >&2; exit 2; }
[[ -x "$ZIPALIGN" ]] || { echo "zipalign not executable: $ZIPALIGN" >&2; exit 2; }

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
unzip -q "$APK" -d "$TMP"

count=0
while IFS= read -r -d '' so; do
    count=$((count + 1))
    echo "Checking ${so#"$TMP"/}"
    mapfile -t aligns < <("$READELF" -lW "$so" | awk '$1 == "LOAD" { print $NF }')
    if (("${#aligns[@]}" == 0)); then
        echo "FAIL: no LOAD segments found in $so" >&2
        exit 1
    fi
    for align in "${aligns[@]}"; do
        value="${align#0x}"
        if (( 16#$value < 16384 )); then
            echo "FAIL: LOAD segment alignment $align is below 0x4000 in $so" >&2
            exit 1
        fi
    done
done < <(find "$TMP/lib" -type f -name '*.so' -print0 2>/dev/null || true)

if (( count == 0 )); then
    echo "FAIL: APK contains no native shared libraries; expected the WIM JNI libraries." >&2
    exit 1
fi

"$ZIPALIGN" -c -P 16 4 "$APK"
echo "PASS: $count native libraries have 16 KB ELF LOAD alignment; APK ZIP alignment is valid."
