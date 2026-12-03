#!/usr/bin/env bash
# Run dng-check against synthetic fixtures and assert exit codes / issue codes.
set -uo pipefail
cd "$(dirname "$0")"

python3 gen_fixtures.py >/dev/null || { echo "fixture generation failed"; exit 1; }

BIN=../dng-check
if [ ! -x "$BIN" ]; then
  echo "missing $BIN; build it first:"
  echo "  docker run --rm -v \"\$PWD/..\":/src -w /src haskell:9.4.7-slim ghc -O2 -o dng-check dng-check.hs"
  exit 1
fi

fail=0
total=0

check() { # file expected_exit [expected_code]
  local f=$1 exp=$2 code=${3:-} out rc
  out=$("$BIN" --json "fixtures/$f" 2>&1); rc=$?
  total=$((total + 1))
  if [ "$rc" -ne "$exp" ]; then
    echo "FAIL $f: exit $rc, expected $exp"
    echo "$out"
    fail=$((fail + 1))
    return
  fi
  if [ -n "$code" ] && ! printf '%s' "$out" | grep -q "\"$code\""; then
    echo "FAIL $f: missing $code"
    echo "$out"
    fail=$((fail + 1))
    return
  fi
  echo "ok   $f (exit $rc${code:+, $code})"
}

check_absent() { # file unexpected_code
  local f=$1 code=$2 out rc
  out=$("$BIN" --json "fixtures/$f" 2>&1); rc=$?
  total=$((total + 1))
  if [ "$rc" -ne 0 ]; then
    echo "FAIL $f: exit $rc, expected 0"
    echo "$out"
    fail=$((fail + 1))
    return
  fi
  if printf '%s' "$out" | grep -q "\"$code\""; then
    echo "FAIL $f: unexpected $code"
    echo "$out"
    fail=$((fail + 1))
    return
  fi
  echo "ok   $f (no $code)"
}

check ok.dng                 0
check opcodes.dng            0 OPCODE
check ok_be.dng              0
check truncated.dng          2 IFD-TRUNC
check bad_offset.dng         2 STRIP-RANGE
check ifd_loop.dng           2 IFD-LOOP
check packed12.dng           0 APP-PACKED12
check tiled.dng              0 APP-TILED
check tiled_ljpeg.dng        0 APP-LJPEG
check_absent tiled_ljpeg.dng APP-TILED
check blacklevel_short.dng   0 BLACKLEVEL-COUNT
check bad_compression.dng    0 COMPRESSION-NONDNG
check missing_meta.dng       2 MODEL-MISSING
check future_version.dng     0 DNGVERSION-MAJOR

# --strict turns warnings into exit 1.
"$BIN" --strict fixtures/packed12.dng >/dev/null 2>&1
rc=$?
total=$((total + 1))
if [ "$rc" -ne 1 ]; then
  echo "FAIL strict mode: exit $rc, expected 1"
  fail=$((fail + 1))
else
  echo "ok   strict mode (exit 1)"
fi

# --summary must expose canonical tags for diffing.
total=$((total + 1))
if "$BIN" --summary fixtures/ok.dng | grep -q "0xC612 DNGVersion"; then
  echo "ok   summary output"
else
  echo "FAIL summary output"
  fail=$((fail + 1))
fi

if [ "$fail" -ne 0 ]; then
  echo "$fail/$total checks failed"
  exit 1
fi
echo "all $total checks passed"
