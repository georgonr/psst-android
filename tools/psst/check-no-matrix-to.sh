#!/usr/bin/env bash
#
# PSST (D111): gate — no link that psst creates or shows may point to matrix.to.
#
# Fails when "matrix.to" (or a call of the Rust SDK matrix.to permalink helpers) appears
#   1. in the sources of this repository (git-tracked and untracked-but-not-ignored files), or
#   2. in a built APK (strings of classes*.dex, resources.arsc, AndroidManifest.xml, res/, assets/, lib/)
# outside the allowlist tools/psst/matrix-to-allowlist.txt (one entry per line, each with a reason).
#
# Usage:
#   tools/psst/check-no-matrix-to.sh                 # sources only
#   tools/psst/check-no-matrix-to.sh path/to/app.apk # sources and the APK
#
# Allowlist line format:   <path glob> | <line regex or *> | <reason>
#   - the path glob is a bash pattern (`*` also matches `/`); APK entries are written `apk:<entry in the apk>`.
#   - the line regex (extended, grep -E) must match the offending line / string; `*` means any line of the file.
#   - lines starting with `#` and empty lines are ignored.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ALLOWLIST="$ROOT/tools/psst/matrix-to-allowlist.txt"
APK="${1:-}"

# matrix.to as a word (not BitMatrix.toBitmap), and the Rust SDK helpers that build matrix.to links.
PATTERN='[Mm][Aa][Tt][Rr][Ii][Xx]\.[Tt][Oo]([^A-Za-z0-9_]|$)|matrixTo[A-Za-z]*Permalink'

ALLOW_GLOBS=()
ALLOW_REGEXES=()
ALLOW_USED=()
while IFS= read -r raw || [[ -n "$raw" ]]; do
    [[ -z "${raw// /}" || "$raw" == \#* ]] && continue
    glob="$(echo "$raw" | awk -F' [|] ' '{print $1}' | sed 's/[[:space:]]*$//')"
    regex="$(echo "$raw" | awk -F' [|] ' '{print $2}' | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')"
    reason="$(echo "$raw" | awk -F' [|] ' '{print $3}')"
    if [[ -z "$glob" || -z "$regex" || -z "${reason// /}" ]]; then
        echo "ERROR: allowlist entry without path, line regex or reason: $raw" >&2
        exit 2
    fi
    ALLOW_GLOBS+=("$glob")
    ALLOW_REGEXES+=("$regex")
    ALLOW_USED+=(0)
done < "$ALLOWLIST"

is_allowed() {
    local path="$1" line="$2" i
    for i in "${!ALLOW_GLOBS[@]}"; do
        # shellcheck disable=SC2053
        if [[ "$path" == ${ALLOW_GLOBS[$i]} ]]; then
            if [[ "${ALLOW_REGEXES[$i]}" == "*" ]] || grep -qE -- "${ALLOW_REGEXES[$i]}" <<< "$line"; then
                ALLOW_USED[$i]=1
                return 0
            fi
        fi
    done
    return 1
}

violations=0
report() {
    echo "  $1: $(cut -c1-200 <<< "$2")"
    violations=$((violations + 1))
}

echo "== psst gate: matrix.to in sources"
cd "$ROOT"
while IFS= read -r hit; do
    path="${hit%%:*}"
    rest="${hit#*:}"
    line="${rest#*:}"
    is_allowed "$path" "$line" || report "$path:${rest%%:*}" "$line"
done < <(git ls-files -z -c -o --exclude-standard | xargs -0 grep -I -n -E -- "$PATTERN" 2>/dev/null || true)

if [[ -n "$APK" ]]; then
    echo "== psst gate: matrix.to in $APK"
    [[ -f "$APK" ]] || { echo "ERROR: APK not found: $APK" >&2; exit 2; }
    work="$(mktemp -d)"
    trap 'rm -rf "$work"' EXIT
    unzip -q -o "$APK" -d "$work/apk"
    while IFS= read -r -d '' file; do
        entry="apk:${file#"$work/apk/"}"
        # ASCII / UTF-8 strings (dex, arsc, so, text) and UTF-16LE strings (binary XML, arsc string pools)
        while IFS= read -r str; do
            is_allowed "$entry" "$str" || report "$entry" "$str"
        done < <({ strings -a "$file"; strings -a -e l "$file" 2>/dev/null || true; } | grep -E -- "$PATTERN" | sort -u || true)
    done < <(find "$work/apk" -type f \( -name 'classes*.dex' -o -name 'resources.arsc' -o -name 'AndroidManifest.xml' \
        -o -path '*/res/*' -o -path '*/assets/*' -o -path '*/lib/*' -o -path '*/META-INF/*.version' \) -print0)
fi

for i in "${!ALLOW_GLOBS[@]}"; do
    if [[ "${ALLOW_USED[$i]}" == 0 ]]; then
        if [[ "${ALLOW_GLOBS[$i]}" == apk:* && -z "$APK" ]]; then continue; fi
        echo "  note: unused allowlist entry: ${ALLOW_GLOBS[$i]} | ${ALLOW_REGEXES[$i]}"
    fi
done

if [[ "$violations" -gt 0 ]]; then
    echo "FAILED: $violations occurrence(s) of matrix.to outside tools/psst/matrix-to-allowlist.txt."
    echo "psst links are https://psst.pro/… (PsstPermalinks); add an allowlist entry with a reason only for code that must accept old links."
    exit 1
fi
echo "OK: no matrix.to outside the allowlist."
