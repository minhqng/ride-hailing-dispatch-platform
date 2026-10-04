#!/usr/bin/env bash
set -euo pipefail

forbidden_files="$(git ls-files | grep -E '(^|/)(\.env|local\.properties|google-services\.json|[^/]+\.(jks|keystore|pfx))$' || true)"
if [[ -n "$forbidden_files" ]]; then
  printf 'Forbidden local secret/config files are tracked:\n%s\n' "$forbidden_files" >&2
  exit 1
fi

matches="$(git grep -nEI '(BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY|AIza[0-9A-Za-z_-]{30,}|gh[pousr]_[A-Za-z0-9]{30,})' -- ':!*.md' ':!.env.example' || true)"
if [[ -n "$matches" ]]; then
  printf 'Potential private key or high-confidence token found:\n%s\n' "$matches" >&2
  exit 1
fi

printf 'Secret scan passed (tracked-file and high-confidence token checks).\n'
