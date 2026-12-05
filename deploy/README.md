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
not fit in the 2 GB of the t3.small the single application ran on.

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

## Cutting over from the single application

The live host still has the monolith's PostgreSQL volume. To keep its data:

1. Resize the instance to t3.medium.
2. On the host, record the volume's name so the new stack mounts it instead of a fresh one:
   ```bash
   docker volume ls          # the monolith's is typically deploy_pgdata
   echo deploy_pgdata | sudo tee /opt/ecommerce/deploy/.pgdata_volume
   ```
3. Merge to `main`. `deploy.sh` notices the per-service databases are missing on that volume and
   creates them (`infra/postgres-init.sh`); the services then create their tables.
4. Copy the data, once, before announcing the switch:
   ```bash
   cd /opt/ecommerce/deploy
   CONFIRM=replace PSQL="docker compose -f docker-compose.prod.yml --env-file .env exec -T postgres psql -U postgres" \
     bash scripts/migrate-data.sh
   docker compose -f docker-compose.prod.yml --env-file .env restart
   ```
   `migrate-data.sh` brings the monolith's database to the boundary shape, empties each service's
   tables and refills them with the same ids, moves the sequences past them and refreshes the
   search suggestions. (Fetch `scripts/migrate-data.sh` and `scripts/migrate/legacy-upgrade.sql`
   from the merged commit into `/opt/ecommerce/deploy/scripts/` first.)

Access tokens are now RS256, so an access token the monolith issued is refused. Refresh tokens are
opaque and copied with their table, so the storefront's next refresh obtains a new access token
and nobody has to sign in again.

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
