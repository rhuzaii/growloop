#!/usr/bin/env bash
# Creates the git-ignored .env from .env.example with random local credentials. Never overwrites an existing .env.
set -euo pipefail
cd "$(dirname "$0")/../.."
if [[ -f .env ]]; then
  echo ".env already exists; leaving it unchanged (delete it and run again to regenerate)."
  exit 0
fi
umask 077
cluster_id=$(openssl rand -base64 16 | tr '+/' '-_' | tr -d '=\n')
while IFS= read -r line; do
  if [[ "$line" == *"<generate-kafka-cluster-id>"* ]]; then
    line="${line//<generate-kafka-cluster-id>/$cluster_id}"
  elif [[ "$line" == *"<generate>"* ]]; then
    line="${line//<generate>/$(openssl rand -hex 24)}"
  fi
  printf '%s\n' "$line"
done < .env.example > .env
echo "Created .env with random local credentials (mode 600)."
