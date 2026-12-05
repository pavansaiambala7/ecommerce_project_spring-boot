#!/usr/bin/env bash
# Pulls runtime secrets from AWS SSM Parameter Store into the .env file that
# docker-compose.prod.yml reads.
#
# Requires no AWS keys of any kind on this host: it relies entirely on the IAM
# instance role (deploy/iam/prod-instance-policy.json), read-only on the
# /ecommerce/* parameter path. The CI runner never sees these values.
set -euo pipefail

REGION="${AWS_REGION:-ap-southeast-2}"
ENV_FILE="${1:-.env}"

get_param() {
    aws ssm get-parameter --name "$1" --with-decryption --region "$REGION" \
        --query 'Parameter.Value' --output text
}
optional() { get_param "$1" 2>/dev/null || echo ""; }

# The private key spans lines; .env holds one value per line, so it is written
# with escaped newlines, which User's key parser accepts.
JWT_PRIVATE_KEY_VALUE=$(get_param "/ecommerce/jwt-private-key" | awk 'BEGIN{ORS="\\n"} {print}')

umask 077
cat > "$ENV_FILE" <<ENV
POSTGRES_PASSWORD=$(get_param "/ecommerce/db-password")
USER_DB_PASSWORD=$(get_param "/ecommerce/user-db-password")
PRODUCT_DB_PASSWORD=$(get_param "/ecommerce/product-db-password")
ORDER_DB_PASSWORD=$(get_param "/ecommerce/order-db-password")
PAYMENT_DB_PASSWORD=$(get_param "/ecommerce/payment-db-password")
JWT_PRIVATE_KEY=${JWT_PRIVATE_KEY_VALUE}
ORDER_CLIENT_SECRET=$(get_param "/ecommerce/order-client-secret")
PAYMENT_CLIENT_SECRET=$(get_param "/ecommerce/payment-client-secret")
GEMINI_API_KEY=$(optional "/ecommerce/gemini-api-key")
RAZORPAY_KEY_ID=$(optional "/ecommerce/razorpay-key-id")
RAZORPAY_KEY_SECRET=$(optional "/ecommerce/razorpay-key-secret")
RAZORPAY_WEBHOOK_SECRET=$(optional "/ecommerce/razorpay-webhook-secret")
SEED_ADMIN_PASSWORD=$(optional "/ecommerce/seed-admin-password")
ENV
chmod 600 "$ENV_FILE"

echo "Wrote secrets into $ENV_FILE (mode 600)"
