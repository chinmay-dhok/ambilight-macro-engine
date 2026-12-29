#!/bin/bash
set -euo pipefail

echo "==========================================="
echo " Deploying Ambient Macro Engine to Cloud Run "
echo "==========================================="

: "${GCP_PROJECT_ID:?Set GCP_PROJECT_ID before running}"
: "${TUYA_CLIENT_ID:?Set TUYA_CLIENT_ID before running}"
: "${TUYA_CLIENT_SECRET:?Set TUYA_CLIENT_SECRET before running}"
: "${TUYA_DEVICE_ID:?Set TUYA_DEVICE_ID before running}"

REGION="${GCP_REGION:-asia-south1}"
SERVICE_NAME="${SERVICE_NAME:-ambient-macro-engine}"
TUYA_ENDPOINT="${TUYA_ENDPOINT:-https://openapi.tuyain.com}"
SA_NAME="${CLOUD_RUN_SA_NAME:-ambient-runner}"
SA_ACCOUNT="${CLOUD_RUN_SA:-${SA_NAME}@${GCP_PROJECT_ID}.iam.gserviceaccount.com}"

gcloud services enable run.googleapis.com secretmanager.googleapis.com cloudbuild.googleapis.com logging.googleapis.com --project="$GCP_PROJECT_ID"

if ! gcloud iam service-accounts describe "$SA_ACCOUNT" --project="$GCP_PROJECT_ID" >/dev/null 2>&1; then
  gcloud iam service-accounts create "$SA_NAME" \
    --display-name="Ambilight Macro Engine Runner" \
    --project="$GCP_PROJECT_ID"
fi

if [ -z "${AMBIENT_API_TOKEN:-}" ]; then
  if ! gcloud secrets describe "ambient-api-token" --project="$GCP_PROJECT_ID" >/dev/null 2>&1; then
    AMBIENT_API_TOKEN="$(openssl rand -hex 32)"
  fi
fi

for pair in \
  "tuya-client-id:${TUYA_CLIENT_ID}" \
  "tuya-client-secret:${TUYA_CLIENT_SECRET}" \
  "tuya-device-id:${TUYA_DEVICE_ID}"; do
  name="${pair%%:*}"
  val="${pair#*:}"
  if ! gcloud secrets describe "$name" --project="$GCP_PROJECT_ID" >/dev/null 2>&1; then
    printf "%s" "$val" | gcloud secrets create "$name" --data-file=- --project="$GCP_PROJECT_ID"
  else
    printf "%s" "$val" | gcloud secrets versions add "$name" --data-file=- --project="$GCP_PROJECT_ID"
  fi
  gcloud secrets add-iam-policy-binding "$name" --member="serviceAccount:${SA_ACCOUNT}" --role="roles/secretmanager.secretAccessor" --project="$GCP_PROJECT_ID" >/dev/null
done

if [ -n "${AMBIENT_API_TOKEN:-}" ]; then
  if ! gcloud secrets describe "ambient-api-token" --project="$GCP_PROJECT_ID" >/dev/null 2>&1; then
    printf "%s" "$AMBIENT_API_TOKEN" | gcloud secrets create "ambient-api-token" --data-file=- --project="$GCP_PROJECT_ID"
  else
    printf "%s" "$AMBIENT_API_TOKEN" | gcloud secrets versions add "ambient-api-token" --data-file=- --project="$GCP_PROJECT_ID"
  fi
fi
gcloud secrets add-iam-policy-binding "ambient-api-token" --member="serviceAccount:${SA_ACCOUNT}" --role="roles/secretmanager.secretAccessor" --project="$GCP_PROJECT_ID" >/dev/null

gcloud run deploy "$SERVICE_NAME" \
  --source ../backend \
  --region "$REGION" \
  --project "$GCP_PROJECT_ID" \
  --service-account "$SA_ACCOUNT" \
  --platform managed \
  --min-instances 0 \
  --max-instances 2 \
  --memory 256Mi \
  --cpu 1 \
  --cpu-boost \
  --timeout 10s \
  --concurrency 20 \
  --set-secrets="TUYA_CLIENT_ID=tuya-client-id:latest,TUYA_CLIENT_SECRET=tuya-client-secret:latest,TUYA_DEVICE_ID=tuya-device-id:latest,AMBIENT_API_TOKEN=ambient-api-token:latest" \
  --set-env-vars="TUYA_ENDPOINT=${TUYA_ENDPOINT}"
