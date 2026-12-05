# Deploying ShopKart to AWS

One EC2 instance runs the whole platform under `docker-compose.prod.yml`: nginx, the gateway,
four services, PostgreSQL (one database per service) and Redis. GitHub Actions builds six images,
pushes them to ECR, and tells the instance through Systems Manager to pull and start them.

```
push to main ─▶ GitHub Actions: test ─▶ build 6 images ─▶ ECR
                       │
                       └─ SSM send-command ─▶ EC2: deploy.sh
                                                pull, up -d, readiness gate,
                                                roll back to last good tag on failure
```

No SSH, no port 22, no stored AWS keys: the workflow assumes an IAM role through GitHub's OIDC
provider, and the instance reads its secrets from SSM Parameter Store through its own role.

## Instance size

**t3.medium (4 GB).** Five JVMs at `-Xmx256m` (about 350 MB each resident), PostgreSQL and Redis do
not fit in the 2 GB of a t3.small.

## One-time setup

From AWS CloudShell, in a clone of the repository:

```bash
bash deploy/bootstrap-aws.sh
```

It is safe to re-run. It creates, when missing:

- the OIDC provider and the `github-actions-deploy` role (`deploy/iam/github-actions-*.json`),
  allowed to push to this project's six ECR repositories and run commands on the app instance;
- the instance role (`deploy/iam/prod-instance-policy.json`): pull from those repositories, read
  `/ecommerce/*` parameters;
- one ECR repository per image: `shopkart-user-service`, `shopkart-product-service`,
  `shopkart-order-service`, `shopkart-payment-service`, `shopkart-gateway`, `shopkart-nginx`;
- the secrets below, each generated only if absent (re-running never rotates them);
- the security group (port 80 only) and a t3.medium with Docker installed.

Then add the role's ARN as the `AWS_ROLE_ARN` repository secret.

## Secrets (SSM Parameter Store, SecureString)

| Parameter | Used by | Generated |
|---|---|---|
| `/ecommerce/jwt-private-key` | User: RS256 signing key | yes |
| `/ecommerce/db-password` | PostgreSQL superuser | yes |
| `/ecommerce/{user,product,order,payment}-db-password` | each service's own login | yes |
| `/ecommerce/{order,payment}-client-secret` | service tokens from User | yes |
| `/ecommerce/seed-admin-password` | User: the `admin` account's password (none without it) | yes |
| `/ecommerce/gemini-api-key` | Product: search embeddings, assistant | placeholder |
| `/ecommerce/razorpay-key-id`, `-key-secret`, `-webhook-secret` | Payment | optional |

`deploy/fetch-secrets.sh` writes them into `/opt/ecommerce/deploy/.env` (mode 600) on every deploy.

## Reusing an existing PostgreSQL volume

To start on a volume that already exists on the host instead of a fresh one, write its name once:

```bash
echo <volume-name> | sudo tee /opt/ecommerce/deploy/.pgdata_volume
```

`deploy.sh` creates the four service databases and logins on it if they are missing
(`infra/postgres-init.sh`); the services then create their tables.

The one-time tool that copied the previous application's data into the service databases is not
part of this tree; it is kept at the git tag `data-migration-tools`
(`scripts/migrate-data.sh`, usage in its header).

## The readiness gate

`deploy.sh` waits until every container reports healthy - each service's health check is its own
`/actuator/health/readiness`, which is UP only when its database (and Redis, for Product) answers
- and until `GET /api/storefront/home` answers 200 through nginx and the gateway. If that does not
happen within five minutes it redeploys the last tag that passed and fails the workflow.

## Operations

- `healthcheck.sh <sns-topic-arn>` from cron every five minutes: alerts after two consecutive
  failures of the storefront request, with the unhealthy containers' recent logs.
- `backup.sh <bucket>` nightly: `pg_dumpall` of every service database to S3, 30-day retention.
- `restore.sh <bucket> <key|latest>`: restores all databases together, so ids one service holds
  for another stay consistent.
