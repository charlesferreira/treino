#!/usr/bin/env bash
# A monthly budget on treino-app alone, with e-mail alerts at 50%, 90% and 100% of it (and 100%
# of the forecast). It does not stop anything: it warns. The daily cost report on Slack is the
# other watcher. Idempotent: a budget with the same name is updated, not duplicated.
#
# Usage: server/scripts/budget-setup.sh   (AMOUNT=10 by default, in the billing account's currency)

set -euo pipefail

PROJECT_ID="${PROJECT_ID:-treino-app}"
ACCOUNT="${ACCOUNT:-charles@annura.dev}"
BILLING_ACCOUNT="${BILLING_ACCOUNT:-014A3E-63D448-0150D1}"
AMOUNT="${AMOUNT:-10}"
NAME="treino-app monthly"
export CLOUDSDK_CORE_ACCOUNT="$ACCOUNT"

CURRENCY="$(gcloud billing accounts describe "$BILLING_ACCOUNT" --format='value(currencyCode)')"
PROJECT_NUMBER="$(gcloud projects describe "$PROJECT_ID" --format='value(projectNumber)')"
existing="$(gcloud billing budgets list --billing-account="$BILLING_ACCOUNT" --billing-project="$PROJECT_ID" \
  --filter="displayName=\"$NAME\"" --format='value(name)')"

args=(--billing-account="$BILLING_ACCOUNT" --billing-project="$PROJECT_ID" --display-name="$NAME"
  --budget-amount="${AMOUNT}${CURRENCY}" --filter-projects="projects/$PROJECT_NUMBER" --calendar-period=month
  --threshold-rule=percent=0.5 --threshold-rule=percent=0.9 --threshold-rule=percent=1.0
  --threshold-rule=percent=1.0,basis=forecasted-spend)

if [ -n "$existing" ]; then
  gcloud billing budgets update "$existing" "${args[@]:1}"
  echo "updated: $NAME, $AMOUNT $CURRENCY a month"
else
  gcloud billing budgets create "${args[@]}"
  echo "created: $NAME, $AMOUNT $CURRENCY a month"
fi
echo "Alerts go by e-mail to the billing account's admins and users."
