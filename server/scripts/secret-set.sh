#!/usr/bin/env bash
# Sets one key of the treino-secrets bundle and leaves it with a single version (Secret Manager
# bills each active version past the free ones). Ported from charles-os scripts/secret-set.sh.
# The value comes from stdin, never the command line, so it stays out of the shell history.
#
# Usage:
#   pbpaste | server/scripts/secret-set.sh <KEY>
#   server/scripts/secret-set.sh <KEY> --delete
#
# Keys: DATABASE_URL, RESEND_API_KEY, GOOGLE_WEB_CLIENT_ID, CONNECTOR_CLIENT_SECRET.
# The next revision reads the new version: redeploy (or push) after a change.

set -euo pipefail

PROJECT=treino-app
BUNDLE=treino-secrets
export CLOUDSDK_CORE_ACCOUNT="${ACCOUNT:-charles@annura.dev}"

KEY="${1:-}"
[[ "$KEY" =~ ^[A-Z_][A-Z0-9_]*$ ]] || { sed -n '2,12p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2; }

previous="$(gcloud secrets versions list "$BUNDLE" --project="$PROJECT" --filter=state=enabled --format='value(name)')"

if [ "${2:-}" = --delete ]; then
  edit='del(.[$k])'; done_what=deleted; exec 3</dev/null
else
  [ ! -t 0 ] || { echo "Pipe the value in: pbpaste | $0 $KEY" >&2; exit 2; }
  edit='.[$k] = ($v | sub("\n$"; ""))'; done_what=set; exec 3<&0
fi

version="$(gcloud secrets versions access latest --secret="$BUNDLE" --project="$PROJECT" </dev/null \
  | jq -ce --arg k "$KEY" --rawfile v /dev/fd/3 "$edit" \
  | gcloud secrets versions add "$BUNDLE" --project="$PROJECT" --data-file=- --format='value(name)')"
exec 3<&-
[ -n "$version" ] || { echo "No version was added to $BUNDLE" >&2; exit 1; }
echo "$BUNDLE: $KEY $done_what in version ${version##*/}"

for old in $previous; do
  [ "${old##*/}" != "${version##*/}" ] || continue
  gcloud secrets versions destroy "${old##*/}" --secret="$BUNDLE" --project="$PROJECT" --quiet --format=none
  echo "$BUNDLE: version ${old##*/} destroyed"
done
