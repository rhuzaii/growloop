#!/usr/bin/env bash
# Creates the git-ignored .env from .env.example with random local values. If .env already exists, only the keys
# that are missing from it are appended (existing values, e.g. database passwords, are never changed).
# Placeholders: <generate> (48 hex chars), <generate-otp> (6 digits), <generate-base64-32> (32 random bytes, base64),
# <generate-kafka-cluster-id>, <sha256-of:VAR> (SHA-256 hex of VAR's value). Works with macOS bash 3.2.
set -euo pipefail
cd "$(dirname "$0")/../.."
umask 077
get() { grep -m1 "^$1=" .env 2>/dev/null | cut -d= -f2- || true; }
has() { grep -q "^$1=" .env 2>/dev/null; }
if [[ -f .env ]]; then mode=append; else mode=create; : > .env; fi
added=0
while IFS= read -r line || [[ -n "$line" ]]; do
  if [[ ! "$line" =~ ^([A-Z_][A-Z0-9_]*)=(.*)$ ]]; then
    if [[ "$mode" == create ]]; then printf '%s\n' "$line" >> .env; fi
    continue
  fi
  key="${BASH_REMATCH[1]}"; value="${BASH_REMATCH[2]}"
  if has "$key"; then continue; fi
  case "$value" in
    "<generate>") value="$(openssl rand -hex 24)" ;;
    "<generate-otp>") value="$(printf '%06d' $(( $(od -An -N4 -tu4 /dev/urandom | tr -d ' ') % 1000000 )))" ;;
    "<generate-base64-32>") value="$(openssl rand -base64 32 | tr -d '\n')" ;;
    "<generate-kafka-cluster-id>") value="$(openssl rand -base64 16 | tr '+/' '-_' | tr -d '=\n')" ;;
    "<sha256-of:"*">") ref="${value#<sha256-of:}"; ref="${ref%>}"
      value="$(printf '%s' "$(get "$ref")" | openssl dgst -sha256 | sed 's/^.*= //')" ;;
  esac
  printf '%s=%s\n' "$key" "$value" >> .env
  added=$((added + 1))
done < .env.example
chmod 600 .env
if [[ "$mode" == create ]]; then echo "Created .env with random local values (mode 600)."; else echo "Added $added missing key(s) to .env; existing values unchanged."; fi
