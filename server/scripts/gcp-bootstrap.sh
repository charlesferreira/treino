#!/usr/bin/env bash
# Creates (or adopts) the GCP project treino-app and everything the deploy workflow needs:
# billing link, APIs, Artifact Registry with a cleanup policy, the secrets bundle, the runtime and
# deployer service accounts, and Workload Identity Federation for the GitHub repo. Ported from
# charles-os scripts/gcp-bootstrap.sh. Idempotent: safe to run again.
#
# The project goes in the annura.dev organization, on the same billing account as charles-os and
# annura-desk, which is what puts it in the daily cost report on Slack.
#
# Usage: server/scripts/gcp-bootstrap.sh
#   ACCOUNT          gcloud account (default charles@annura.dev); never the active one
#   BILLING_ACCOUNT  default 014A3E-63D448-0150D1

set -euo pipefail

PROJECT_ID="${PROJECT_ID:-treino-app}"
ACCOUNT="${ACCOUNT:-charles@annura.dev}"
BILLING_ACCOUNT="${BILLING_ACCOUNT:-014A3E-63D448-0150D1}"
REGION="southamerica-east1"
SERVICE="treino-api"
BUNDLE="treino-secrets"
GITHUB_REPO="${GITHUB_REPO:-charlesferreira/treino}"
export CLOUDSDK_CORE_ACCOUNT="$ACCOUNT"

die() { echo "error: $*" >&2; exit 1; }
step() { echo; echo "== $*"; }
retry() {
  for attempt in 1 2 3 4 5; do "$@" && return 0; sleep $((attempt * 3)); done
  die "gave up after 5 attempts: $*"
}
g() { gcloud --project="$PROJECT_ID" "$@"; }

command -v gcloud >/dev/null || die "gcloud is not installed"
gcloud auth list --format='value(account)' | grep -qx "$ACCOUNT" || die "$ACCOUNT is not signed in: gcloud auth login $ACCOUNT"
echo "as $ACCOUNT"

step "Project"
if gcloud projects describe "$PROJECT_ID" >/dev/null 2>&1; then
  echo "$PROJECT_ID exists: adopting it"
else
  ORG_ID="$(gcloud organizations list --filter='displayName=annura.dev' --format='value(ID)')"
  [ -n "$ORG_ID" ] || die "the organization annura.dev is not visible to $ACCOUNT"
  gcloud projects create "$PROJECT_ID" --name="Treino" --organization="$ORG_ID"
fi

step "Billing"
if ! gcloud billing projects describe "$PROJECT_ID" --format='value(billingEnabled)' | grep -q True; then
  gcloud billing projects link "$PROJECT_ID" --billing-account="$BILLING_ACCOUNT"
fi

step "APIs"
g services enable run.googleapis.com artifactregistry.googleapis.com iamcredentials.googleapis.com \
  secretmanager.googleapis.com billingbudgets.googleapis.com

step "Artifact Registry"
gcloud beta services identity create --service=artifactregistry.googleapis.com --project="$PROJECT_ID" >/dev/null
g artifacts repositories describe "$SERVICE" --location="$REGION" >/dev/null 2>&1 || \
  g artifacts repositories create "$SERVICE" --repository-format=docker --location="$REGION"
# The 3 newest images stay; older ones go, so the repository stays inside the 0.5 GB free.
policy="$(mktemp)"
cat > "$policy" <<'JSON'
[
  {"name": "keep-newest", "action": {"type": "Keep"}, "mostRecentVersions": {"keepCount": 3}},
  {"name": "delete-rest", "action": {"type": "Delete"}, "condition": {"tagState": "any"}}
]
JSON
g artifacts repositories set-cleanup-policies "$SERVICE" --location="$REGION" --policy="$policy" --no-dry-run >/dev/null
rm -f "$policy"

step "Service accounts"
RUNTIME_SA="$SERVICE-run@$PROJECT_ID.iam.gserviceaccount.com"
DEPLOYER_SA="github-deployer@$PROJECT_ID.iam.gserviceaccount.com"
g iam service-accounts describe "$RUNTIME_SA" >/dev/null 2>&1 || g iam service-accounts create "$SERVICE-run" --display-name="treino-api runtime"
g iam service-accounts describe "$DEPLOYER_SA" >/dev/null 2>&1 || g iam service-accounts create github-deployer --display-name="GitHub Actions deployer"
for role in roles/run.admin roles/artifactregistry.writer roles/iam.serviceAccountUser; do
  retry gcloud projects add-iam-policy-binding "$PROJECT_ID" --member="serviceAccount:$DEPLOYER_SA" --role="$role" --condition=None >/dev/null
done

step "Secrets bundle"
if ! g secrets describe "$BUNDLE" >/dev/null 2>&1; then
  g secrets create "$BUNDLE" --replication-policy=user-managed --locations="$REGION"
  printf '{}' | g secrets versions add "$BUNDLE" --data-file=- >/dev/null
fi
retry g secrets add-iam-policy-binding "$BUNDLE" --member="serviceAccount:$RUNTIME_SA" --role=roles/secretmanager.secretAccessor >/dev/null

step "Workload Identity Federation"
POOL="github"
PROVIDER="treino"
PROJECT_NUMBER="$(gcloud projects describe "$PROJECT_ID" --format='value(projectNumber)')"
g iam workload-identity-pools describe "$POOL" --location=global >/dev/null 2>&1 || \
  g iam workload-identity-pools create "$POOL" --location=global --display-name="GitHub Actions"
g iam workload-identity-pools providers describe "$PROVIDER" --workload-identity-pool="$POOL" --location=global >/dev/null 2>&1 || \
  g iam workload-identity-pools providers create-oidc "$PROVIDER" --workload-identity-pool="$POOL" --location=global \
    --issuer-uri="https://token.actions.githubusercontent.com" \
    --attribute-mapping="google.subject=assertion.sub,attribute.repository=assertion.repository" \
    --attribute-condition="assertion.repository == '$GITHUB_REPO'"
retry g iam service-accounts add-iam-policy-binding "$DEPLOYER_SA" --role=roles/iam.workloadIdentityUser \
  --member="principalSet://iam.googleapis.com/projects/$PROJECT_NUMBER/locations/global/workloadIdentityPools/$POOL/attribute.repository/$GITHUB_REPO" >/dev/null

step "Set these on the repository (gh as charlesferreira)"
cat <<OUT

gh variable set GCP_PROJECT_ID --repo $GITHUB_REPO --body "$PROJECT_ID"
gh secret   set WIF_PROVIDER   --repo $GITHUB_REPO --body "projects/$PROJECT_NUMBER/locations/global/workloadIdentityPools/$POOL/providers/$PROVIDER"
gh secret   set DEPLOY_SERVICE_ACCOUNT --repo $GITHUB_REPO --body "$DEPLOYER_SA"

Then: server/scripts/budget-setup.sh, and the steps in server/README.md.
OUT
