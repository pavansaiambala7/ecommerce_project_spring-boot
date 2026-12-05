#!/usr/bin/env bash
# Runs ON THE APP EC2 HOST, sent there by .github/workflows/deploy.yml through
# Systems Manager. The host never needs git, Maven or a JDK; it only pulls and
# runs images CI built.
#
# Usage: ./deploy.sh <registry> <image-tag> <aws-region>
# Example: ./deploy.sh 123456789012.dkr.ecr.ap-southeast-2.amazonaws.com a1b2c3d ap-southeast-2
set -euo pipefail

REGISTRY="${1:?usage: deploy.sh <registry> <image-tag> <aws-region>}"
IMAGE_TAG="${2:?usage: deploy.sh <registry> <image-tag> <aws-region>}"
AWS_REGION="${3:?usage: deploy.sh <registry> <image-tag> <aws-region>}"
DEPLOY_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="$DEPLOY_DIR/.env"
LAST_GOOD_FILE="$DEPLOY_DIR/.last_good_tag"
COMPOSE="docker compose -f $DEPLOY_DIR/docker-compose.prod.yml --env-file $ENV_FILE"
SERVICES="user-service product-service order-service payment-service gateway nginx"
# The live host keeps the monolith's Postgres volume through the cut-over: its
# name goes in .pgdata_volume once (deploy/README.md). A fresh host has none.
PGDATA_VOLUME="${PGDATA_VOLUME:-$(cat "$DEPLOY_DIR/.pgdata_volume" 2>/dev/null || true)}"

log() { echo "[deploy] $*"; }

# On a volume the monolith created, the per-service databases and logins do not
# exist yet: Postgres runs init scripts only on an empty volume. Create them once.
ensure_databases() {
    $COMPOSE up -d postgres
    for _ in $(seq 1 30); do
        $COMPOSE exec -T postgres pg_isready -U postgres -q && break
        sleep 2
    done
    if [ -z "$($COMPOSE exec -T postgres psql -U postgres -tAc "SELECT 1 FROM pg_database WHERE datname = 'user_db'")" ]; then
        log "creating the service databases on an existing volume"
        $COMPOSE exec -T postgres bash /docker-entrypoint-initdb.d/10-init.sh
    fi
}

# The readiness gate. Every service's container health is its own readiness
# endpoint (Dockerfile HEALTHCHECK): UP only once its database - and Redis,
# where it has one - answer. Then one request through nginx and the gateway
# proves the path a shopper takes.
smoke_test() {
    for i in $(seq 1 30); do
        local unhealthy=""
        for svc in $SERVICES; do
            local id; id=$($COMPOSE ps -q "$svc")
            local state; state=$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$id" 2>/dev/null || echo missing)
            case "$state" in healthy|running) ;; *) unhealthy="$unhealthy $svc=$state" ;; esac
        done
        if [ -z "$unhealthy" ] && \
           [ "$(curl -s -o /dev/null -w '%{http_code}' http://localhost/api/storefront/home)" = "200" ]; then
            log "smoke test passed on attempt $i (every service ready, storefront answers)"
            return 0
        fi
        log "smoke test attempt $i/30:${unhealthy:- storefront not answering yet}"
        sleep 10
    done
    return 1
}

deploy_tag() {
    local tag="$1"
    AWS_REGION="$AWS_REGION" bash "$DEPLOY_DIR/fetch-secrets.sh" "$ENV_FILE"
    {
        echo "REGISTRY=$REGISTRY"
        echo "IMAGE_TAG=$tag"
        [ -n "${PGDATA_VOLUME:-}" ] && echo "PGDATA_VOLUME=$PGDATA_VOLUME"
    } >> "$ENV_FILE"

    aws ecr get-login-password --region "$AWS_REGION" \
        | docker login --username AWS --password-stdin "$REGISTRY"

    ensure_databases
    $COMPOSE pull $SERVICES
    $COMPOSE up -d --remove-orphans
}

log "deploying $IMAGE_TAG"
deploy_tag "$IMAGE_TAG"

if smoke_test; then
    echo "$IMAGE_TAG" > "$LAST_GOOD_FILE"
    log "deploy succeeded: $IMAGE_TAG"
    exit 0
fi

log "smoke test FAILED for $IMAGE_TAG"
$COMPOSE ps

if [ -f "$LAST_GOOD_FILE" ] && [ "$(cat "$LAST_GOOD_FILE")" != "$IMAGE_TAG" ]; then
    PREVIOUS="$(cat "$LAST_GOOD_FILE")"
    log "rolling back to last known-good tag: $PREVIOUS"
    deploy_tag "$PREVIOUS"
    if smoke_test; then
        log "rollback to $PREVIOUS succeeded"
    else
        log "rollback ALSO failed smoke test - manual intervention required"
    fi
else
    log "no previous known-good tag recorded - nothing to roll back to"
fi

# Always fail the run when the new tag did not pass, even though the host may
# now be running the rolled-back previous version.
exit 1
