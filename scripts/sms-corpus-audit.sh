#!/usr/bin/env bash
#
# SMS corpus audit: which of the bank SMS on an Android phone do PennyWise's parsers miss?
#
# Exports the inbox of every alphanumeric sender (or only --sender ones) over adb into a
# private temp directory outside the repo, runs each message through BankParserFactory
# (parser-core's SmsCorpusAuditTest, skipped in normal test runs) and prints, per sender,
# how many messages parsed and which parser claims it, then the unparsed messages grouped
# by shape so OTPs, promos and declines stand apart from real missed transactions.
#
# The exported files are real, private SMS. They never go inside the repo, and they are
# deleted when the run ends unless --keep is given. Never paste them into an issue, a test
# or a commit; anonymise a sample by hand first (docs/parser-test-standards.md).
#
# Run scripts/sms-corpus-audit.sh --help for the options.

set -euo pipefail
cd "$(dirname "$0")/.."
umask 077

usage() {
    cat <<'EOF'
Usage: scripts/sms-corpus-audit.sh [options]

Runs the bank SMS on an adb-connected phone through PennyWise's parsers and reports
which senders and message shapes no parser reads.

Options:
  -s, --serial SERIAL  adb device to read (default: $ANDROID_SERIAL, else the only
                       attached device)
  --sender NAME        audit only this sender (repeatable; quote names with spaces)
  --list               list the inbox's alphanumeric senders with counts, then exit
  --out DIR            put the exported data in DIR (must be outside any git work
                       tree; default: a new mktemp -d directory)
  --keep               keep the exported data after the run (default: delete it)
  --raw                show unparsed bodies in full; by default digits are masked
                       and each shape is truncated
  --clean DIR          delete the data a --keep run left in DIR, then exit
  -h, --help           show this help

Examples:
  scripts/sms-corpus-audit.sh -s R5XXXXXXX --list
  scripts/sms-corpus-audit.sh -s R5XXXXXXX --sender "Some Bank" --sender SOMEBNK
EOF
}

die() {
    echo "error: $*" >&2
    exit 1
}

marker=.sms-corpus-audit
data_files=(messages.tsv results.tsv senders.tsv "$marker")

# Removes only the files this script writes, then the directory if that left it empty.
remove_data() {
    local dir="$1" f
    for f in "${data_files[@]}"; do
        rm -f "$dir/$f"
    done
    rmdir "$dir" 2>/dev/null || true
}

serial="${ANDROID_SERIAL:-}"
senders=()
out=""
keep=false
raw=false
list_only=false
clean_dir=""

while (($#)); do
    case "$1" in
        -s | --serial | --sender | --out | --clean)
            [[ $# -ge 2 && -n "$2" ]] || die "$1 needs a value"
            case "$1" in
                -s | --serial) serial="$2" ;;
                --sender) senders+=("$2") ;;
                --out) out="$2" ;;
                --clean) clean_dir="$2" ;;
            esac
            shift 2
            ;;
        --keep) keep=true; shift ;;
        --raw) raw=true; shift ;;
        --list) list_only=true; shift ;;
        -h | --help) usage; exit 0 ;;
        *) usage >&2; die "unknown option: $1" ;;
    esac
done

if [[ -n "$clean_dir" ]]; then
    [[ -f "$clean_dir/$marker" ]] || die "$clean_dir was not written by this script; not deleting anything"
    remove_data "$clean_dir"
    echo "Deleted the SMS audit data in $clean_dir"
    exit 0
fi

command -v adb >/dev/null || die "adb not found on PATH (Android SDK platform-tools)"
command -v python3 >/dev/null || die "python3 not found"

# --- Device -------------------------------------------------------------------
attached="$(adb devices | awk 'NR > 1 && $2 == "device" { print $1 }')"
if [[ -z "$serial" ]]; then
    if [[ -n "$attached" && "$(printf '%s\n' "$attached" | wc -l | tr -d ' ')" == 1 ]]; then
        serial="$attached"
    else
        echo "Pick a device with -s SERIAL (or ANDROID_SERIAL):" >&2
        adb devices -l >&2
        exit 1
    fi
fi
printf '%s\n' "$attached" | grep -qxF -- "$serial" || {
    adb devices -l >&2
    die "device '$serial' is not attached and authorised"
}

device_shell() {
    adb -s "$serial" shell "$1" </dev/null
}

# --- Senders --------------------------------------------------------------------
# Alphanumeric senders only: an address of just digits, '+' and spaces is a person.
sender_counts="$(
    device_shell "content query --uri content://sms/inbox --projection address" |
        sed -n 's/^Row: [0-9]* address=//p' | tr -d '\r' |
        { grep -Ev '^[+0-9 ]*$|^NULL$' || true; } |
        sort | uniq -c | sort -rn |
        sed -E 's/^ *([0-9]+) (.*)$/\1	\2/'
)"
[[ -n "$sender_counts" ]] || die "no alphanumeric senders in the inbox of $serial (is SMS permission/the default SMS app restricting access?)"

if $list_only; then
    echo "Alphanumeric SMS senders on $serial (messages, sender):"
    printf '%s\n' "$sender_counts" | awk -F'\t' '{ printf "  %6d  %s\n", $1, $2 }'
    exit 0
fi

# --- Private data directory --------------------------------------------------------
if [[ -n "$out" ]]; then
    created_out=false
    [[ -d "$out" ]] || { mkdir -p "$out"; created_out=true; }
    work="$(cd "$out" && pwd -P)"
    if [[ ! -f "$work/$marker" && -n "$(ls -A "$work")" ]]; then
        die "--out $out is not empty; use a new or empty directory"
    fi
else
    tmp_root="${TMPDIR:-/tmp}"
    created_out=true
    work="$(mktemp -d "${tmp_root%/}/sms-corpus-audit.XXXXXX")"
    work="$(cd "$work" && pwd -P)"
fi
if git -C "$work" rev-parse --git-dir >/dev/null 2>&1; then
    $created_out && rmdir "$work"
    die "$work is inside a git work tree; real SMS must stay out of repos (use --out or TMPDIR elsewhere)"
fi
chmod 700 "$work"
: >"$work/$marker"

cleanup() {
    if $keep; then
        echo
        echo "The exported SMS are in $work (private, real messages: do not commit or share)."
        echo "Delete them with: scripts/sms-corpus-audit.sh --clean '$work'"
    else
        remove_data "$work"
        echo
        echo "Deleted the exported SMS ($work). Re-run with --keep to inspect results.tsv."
    fi
}
trap cleanup EXIT
trap 'exit 130' INT TERM

if ((${#senders[@]})); then
    : >"$work/senders.tsv"
    for name in "${senders[@]}"; do
        count="$(printf '%s\n' "$sender_counts" | awk -F'\t' -v n="$name" '$2 == n { print $1 }')"
        if [[ -z "$count" ]]; then
            echo "warning: no inbox messages from '$name' (sender names are case-sensitive; see --list)" >&2
            continue
        fi
        # Skip a sender given twice so its messages are not exported twice.
        awk -F'\t' -v n="$name" '$2 == n { found = 1 } END { exit !found }' "$work/senders.tsv" && continue
        printf '%s\t%s\n' "$count" "$name" >>"$work/senders.tsv"
    done
else
    printf '%s\n' "$sender_counts" >"$work/senders.tsv"
fi

# --- Export ------------------------------------------------------------------------
# `content query` prints `Row: N date=<millis>, body=<text>` and a body may span lines,
# so a record starts at each `Row: N date=` line. Writes sender<TAB>millis<TAB>body with
# \ -> \\, newline -> \n, carriage return -> \r and tab -> space.
read -r -d '' export_py <<'PY' || true
import re, sys
sender = sys.argv[1]
data = sys.stdin.buffer.read().decode("utf-8", "replace")
if data.endswith("\n"):
    data = data[:-1]
start = re.compile(r"^Row: \d+ date=(-?\d+), body=(.*)$")
rows, current = [], None
for line in data.split("\n"):
    line = line.rstrip("\r")
    m = start.match(line)
    if m:
        current = [m.group(1), [m.group(2)]]
        rows.append(current)
    elif current is not None:
        current[1].append(line)
for date, lines in rows:
    body = "\n".join(lines).replace("\\", "\\\\").replace("\t", " ").replace("\n", "\\n").replace("\r", "\\r")
    sys.stdout.write(f"{sender}\t{date}\t{body}\n")
PY

: >"$work/messages.tsv"
selected=0
while IFS=$'\t' read -r count name; do
    case "$name" in
        *'"'* | *'`'* | *'$'* | *\\*)
            echo "warning: skipping sender '$name': its name cannot be quoted for adb shell" >&2
            continue
            ;;
    esac
    sql_name="${name//\'/\'\'}"
    before="$(wc -l <"$work/messages.tsv")"
    device_shell "content query --uri content://sms/inbox --projection date:body --where \"address='$sql_name'\" --sort 'date DESC'" |
        python3 -I -c "$export_py" "$name" >>"$work/messages.tsv"
    got=$(($(wc -l <"$work/messages.tsv") - before))
    ((got == count)) || echo "warning: '$name': listed $count messages, exported $got" >&2
    selected=$((selected + 1))
done <"$work/senders.tsv"

total="$(wc -l <"$work/messages.tsv" | tr -d ' ')"
((total > 0)) || die "nothing exported"
echo "Exported $total messages ($selected senders) from $serial."

# --- Parse -------------------------------------------------------------------------
# Gradle needs a JDK 21 (same lookup as init.sh, without its messages).
jdk_major() {
    [[ -n "$1" && -x "$1/bin/java" ]] || return 1
    "$1/bin/java" -version 2>&1 | awk -F'"' '/version/ { print $2; exit }' | cut -d. -f1
}
if [[ "$(jdk_major "${JAVA_HOME:-}" || true)" != 21 ]]; then
    candidates=("$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
        "/Applications/Android Studio.app/Contents/jbr/Contents/Home"
        "${SDKMAN_DIR:-$HOME/.sdkman}/candidates/java/current"
        "$HOME"/.gradle/jdks/*21*{,/*}{/Contents/Home,})
    for c in "${candidates[@]}"; do
        if [[ "$(jdk_major "$c" || true)" == 21 ]]; then
            export JAVA_HOME="$c"
            break
        fi
    done
fi

echo "Running them through BankParserFactory..."
# Created here so it keeps this script's umask; the Gradle daemon's may be looser.
: >"$work/results.tsv"
# --rerun: the env vars are not task inputs, so Gradle would otherwise call the test
# task up to date and skip it. It reruns only this task; compilation stays incremental.
SMS_CORPUS_TSV="$work/messages.tsv" SMS_CORPUS_OUT="$work/results.tsv" \
    ./gradlew -q :parser-core:jvmTest \
    --tests 'com.pennywiseai.parser.core.SmsCorpusAuditTest' --rerun
[[ -s "$work/results.tsv" ]] || die "the parser harness wrote no results"

# --- Summary -----------------------------------------------------------------------
read -r -d '' summary_py <<'PY' || true
import re, sys
from collections import Counter, OrderedDict

path, raw = sys.argv[1], sys.argv[2] == "true"
MAX_SHAPES, WIDTH = 25, 110

stats = OrderedDict()
misses = {}
with open(path, encoding="utf-8") as f:
    for line in f:
        cols = line.rstrip("\n").split("\t")
        if len(cols) < 11:
            continue
        sender, status, parser, body = cols[0], cols[1], cols[2], cols[10]
        s = stats.setdefault(sender, {"total": 0, "ok": 0, "err": 0, "parsers": Counter()})
        s["total"] += 1
        if parser != "-":
            s["parsers"][parser] += 1
        if status == "OK":
            s["ok"] += 1
            continue
        if status.startswith("ERR"):
            s["err"] += 1
        text = re.sub(r"\\(.)", lambda m: " / " if m.group(1) in "nr" else m.group(1), body)
        if not raw:
            text = re.sub(r"\d+(?:[.,:/-]\d+)*", "#", text)
            text = re.sub(r"\s+", " ", text).strip()
            if len(text) > WIDTH:
                text = text[: WIDTH - 1] + "…"
        prefix = "" if status == "NONE" else f"[{status}] "
        misses.setdefault(sender, Counter())[prefix + text] += 1

order = sorted(stats, key=lambda k: (-stats[k]["total"], k))
width = max([len(k) for k in order] + [6])
print()
print(f"{'sender':<{width}}  {'msgs':>5}  {'parsed':>6}  {'missed':>6}  parser")
for k in order:
    s = stats[k]
    parser = ", ".join(p for p, _ in s["parsers"].most_common()) or "no parser"
    missed = s["total"] - s["ok"]
    err = f" ({s['err']} errors)" if s["err"] else ""
    print(f"{k:<{width}}  {s['total']:>5}  {s['ok']:>6}  {missed:>6}  {parser}{err}")
total = sum(s["total"] for s in stats.values())
ok = sum(s["ok"] for s in stats.values())
print(f"{'total':<{width}}  {total:>5}  {ok:>6}  {total - ok:>6}")

if misses:
    print()
    how = "full bodies" if raw else "digits masked as #, truncated"
    print(f"Unparsed messages by shape ({how}); count, shape:")
    for k in order:
        shapes = misses.get(k)
        if not shapes:
            continue
        print()
        print(f"{k}  ({sum(shapes.values())} unparsed, {len(shapes)} shapes)")
        for text, n in shapes.most_common(MAX_SHAPES):
            print(f"  {n:>4}  {text}")
        if len(shapes) > MAX_SHAPES:
            rest = len(shapes) - MAX_SHAPES
            print(f"     … {rest} more shapes (re-run with --keep and read results.tsv)")
PY

python3 -I -c "$summary_py" "$work/results.tsv" "$raw"
