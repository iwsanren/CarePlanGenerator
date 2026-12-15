# Deployment guide

Back to the [README](../README.md).

## Production-style deployment

`docker-compose.prod.yml` runs the application the way a public server would: HTTPS on one domain, a static web build, Keycloak in production mode, only ports 80 and 443 published and no password with a default. This section runs it on your own computer; [Deploy to AWS](#deploy-to-aws-one-ec2-instance) runs it on a server. The LLM is always the local mock, the queue is Kafka and the data is synthetic. The development stack (`docker-compose.yml`) is separate: other project name, volumes and network.

```
browser --https--> web (Caddy, ports 80/443)
                     |-- /api/*                               --> backend
                     |-- /realms/careplan/*, /resources/*     --> keycloak
                     |-- /actuator, /admin, other realms ...  --> 404
                     `-- everything else                      --> the built React files
backend --> postgres, kafka, redis, keycloak (signing keys)    internal network only
```

HTTPS is not optional: the browser APIs that `keycloak-js` needs for signing in (`crypto.subtle`, `crypto.randomUUID`) exist only on HTTPS pages and on localhost.

| File | What it is |
|---|---|
| `docker-compose.prod.yml` | The stack |
| `.env.prod.example` | Template of the settings; copy to `.env.prod`, which git ignores |
| `frontend/Dockerfile.prod`, `frontend/Caddyfile` | Web build and the reverse proxy (HTTPS, routes, logging) |
| `ci/check-prod-compose.sh` | Checks the compose file in CI without starting anything |
| `deploy/*.ps1` | Create `.env.prod`, write and upload a synthetic import file, measure memory |

### Settings

| Variable | Meaning |
|---|---|
| `PROD_DOMAIN` | Host name only. Keycloak's public URL, the token issuer, the allowed CORS origin, the redirect URIs and the web build all derive from it |
| `PROD_TLS` | `internal` for a self-signed certificate, or an e-mail address for Let's Encrypt (the domain must point to the server, ports 80 and 443 open) |
| `PROD_BIND_ADDRESS` | `127.0.0.1` locally, `0.0.0.0` on a server |
| `PROD_*_PASSWORD`, `PROD_*_USER` | Database, Keycloak administrator, demo account and metrics credentials; letters and digits only |

`VITE_KEYCLOAK_URL` is written into the JavaScript while the image is built, so changing `PROD_DOMAIN` needs a rebuild. Keycloak imports the realm only into an empty database: after that, change the domain, redirect URIs or demo passwords in Keycloak itself (or delete the production volumes).

### Run it locally

In PowerShell, from the repository root. Create `.env.prod` once, then open it to read the demo passwords:

```powershell
powershell -ExecutionPolicy Bypass -File deploy\new-env-prod.ps1
```

```powershell
docker compose --env-file .env.prod -f docker-compose.prod.yml up -d --build
```

Open <https://careplan.localhost> and accept the certificate warning (the certificate comes from Caddy's own authority). Pass `--env-file .env.prod` with every command, including `ps`, `logs` and `down`. `down` keeps the data; `down -v` deletes the production volumes only. Never paste the output of `docker compose ... config` anywhere: it contains every password.

The bulk import has no page. Write a file of synthetic rows, then upload it with the script, which asks you to copy the `Authorization` header of any `/api/v1/` request from the browser's developer tools (it expires after five minutes and stays on your computer):

```powershell
powershell -ExecutionPolicy Bypass -File deploy\new-import-csv.ps1
```

```powershell
powershell -ExecutionPolicy Bypass -File deploy\import-sample.ps1
```

### Administration

The admin console is not reachable from outside. Use the CLI inside the container (it asks for the administrator password):

```powershell
docker compose --env-file .env.prod -f docker-compose.prod.yml exec keycloak /opt/keycloak/bin/kcadm.sh config credentials --server http://localhost:8080 --realm master --user kcadmin
```

### Security and privacy notes

- Brute force protection locks an account temporarily, never permanently. On a public demo, anyone who knows a user name can keep that account locked for a few minutes at a time.
- The order search sends patient name and MRN as query parameters, so the proxy writes no access log and removes the request URI and headers from its error log. Keep it that way, and apply the same rule to anything added in front of it (a load balancer, a CDN).
- Redis and Kafka have no authentication; they are reachable only from containers of this stack.
- Keycloak's built-in `admin-cli` client accepts a user name and password directly at the realm's token endpoint, which is public. Such a token lacks the `careplan-api` audience, so the API refuses it, and brute force protection applies, but it can be used to test a guessed password.
- Seeded sample data contains two `PENDING` orders that were never queued; they stay pending.
- Monitoring (`docker-compose.monitoring.yml`) belongs to the development stack and is not part of this one.

### Machine size

Peak memory of building the images, measured in containers limited to 4 GB and 2 CPUs (including file cache): backend (Maven) about 1.1 GB, web (`npm ci` and build) about 1.0 GB, and Compose builds both at the same time. Do not build on a small server while the stack is running: build elsewhere and push the images to a registry, or stop the stack first and have swap.

## Deploy to AWS (one EC2 instance)

The production stack above on a single EC2 instance, meant to be switched on for a demo and off afterwards. No ECS, RDS, MSK, load balancer or NAT gateway. Synthetic data and the mock LLM only.

```mermaid
flowchart LR
  gh["GitHub Actions: Publish images"] -->|"push, tagged by commit"| ghcr["GitHub Container Registry, public images"]
  user["Browser"] -->|"HTTPS; ports 80 and 443 only"| caddy
  operator["Operator"] -->|"SSM Session Manager, no SSH"| host
  subgraph host["One EC2 instance, Ubuntu, eu-north-1"]
    caddy["Caddy: TLS, web files, proxy"] --> backend["Spring Boot"]
    caddy --> keycloak["Keycloak"]
    backend --> postgres[("PostgreSQL")]
    backend --> kafka[("Kafka")]
    backend --> redis[("Redis")]
    keycloak --> kcdb[("Keycloak database")]
  end
  ghcr -->|"pull"| host
  ssm["SSM Parameter Store"] -->|"passwords and tokens"| host
  host -->|"database dumps"| s3["S3 backup bucket"]
  host -->|"DNS record at boot and shutdown"| duck["DuckDNS"]
```

| File | What it is |
|---|---|
| `infra/ec2/` | Terraform: VPC, security group, instance role, instance, backup bucket, budget |
| `deploy/aws/put-secrets.ps1` | Writes passwords and settings to Parameter Store (run on your computer) |
| `deploy/aws/server/careplan.sh` | `sudo careplan ...` on the server: deploy, logs, backup, restore, rotate |
| `deploy/aws/compose.images.yml` | Compose override: use the published images instead of building |
| `.github/workflows/publish-images.yml` | Builds and pushes the three images (started by hand) |
| `keycloak/Dockerfile.prod` | Keycloak with its build step done in advance |

### Cost

Estimate for `eu-north-1`, US dollars before tax, as of December 2026. The instance price is from third-party price lists and the disk price is not confirmed; check them in the AWS pricing calculator.

| Item | 40 h a month | always on |
|---|---|---|
| EC2 `c7i-flex.large` (about 0.091/h) | 3.6 | 66 |
| Public IPv4 (0.005/h) | 0.2 | 3.7 |
| 20 GB gp3 volume (about 0.084/GB-month) | 1.7 | 1.7 |
| Backups in S3, Parameter Store, Session Manager, budget, DuckDNS, GHCR | about 0 | about 0 |
| **Total** | **about 5.5** | **about 72** |

**Still billed while the instance is stopped:** the volume (about 1.7 a month) and the stored backups. The public IP is released on stop, so it costs nothing then. On an AWS free plan the account closes when the credits or the six months run out: left on all the time, 200 dollars of credit last less than three months.

### Before the first time

- AWS CLI 2.32 or later, Terraform 1.6 or later, and a signed-in profile: `aws login --profile careplan`. The commands below use `eu-north-1`; set `aws_region` and pass `-Region` for another one.
- A free subdomain at <https://www.duckdns.org> and its token. The name is built into the web image and into the Keycloak realm, so choose it once.
- This code merged into `main`: the server clones the repository, and the publish workflow is only offered for the default branch.

### First deployment

All commands in PowerShell from the repository root unless marked as server commands.

**1. Secrets.** Asks for the host name (`yourname.duckdns.org`), an e-mail address for Let's Encrypt and the DuckDNS token, and generates the passwords. Expected: a `stored` line for each of the eleven settings.

```powershell
powershell -ExecutionPolicy Bypass -File deploy\aws\put-secrets.ps1
```

**2. Images.** On GitHub: Actions, *Publish images*, *Run workflow*, enter the same host name. Expected: green, and the run summary shows `sudo careplan deploy <commit>`. After the first run make the three packages public (your profile, Packages, each package, Package settings, Change visibility), or the server cannot pull them.

**3. Infrastructure.** Copy the example and put your e-mail address in it, then plan and apply. Expected: `Plan: 19 to add`, then `Apply complete!` with the instance id.

```powershell
Copy-Item infra\ec2\terraform.tfvars.example infra\ec2\terraform.tfvars
```

```powershell
terraform -chdir=infra/ec2 init
```

```powershell
terraform -chdir=infra/ec2 plan -out=tfplan
```

```powershell
terraform -chdir=infra/ec2 apply tfplan
```

**4. Deploy.** Open the `shell_in_browser` address from the Terraform output (Session Manager; it can take two or three minutes after the apply before it connects). Then on the server:

```bash
sudo cloud-init status --wait
```

```bash
sudo careplan deploy <commit>
```

Expected: `status: done`, then after a few minutes `deployed <commit>`. The first start imports the Keycloak realm and creates the database schema.

### Check that it is right

This procedure was run on AWS on 2026-12-11 and again on 2026-12-15, the second time with the commit that clears the DNS record at shutdown. It covered the sign-in to the approval, `terse`, only ports 80 and 443, the budget, and a stop and start with the record at `127.0.0.1` while stopped. Everything was destroyed afterwards.

1. Open `https://yourname.duckdns.org` (no certificate warning), sign in as `pharmacist`, create an order, wait for `completed`, open Version history and approve. The password:

```powershell
aws ssm get-parameter --name /careplan/prod/PROD_PHARMACIST_PASSWORD --with-decryption --query Parameter.Value --output text --profile careplan --region eu-north-1
```

![The sign-in page on the public host name, over HTTPS](../docs/screenshots/cloud-https-login.png)

![An approved care plan version on the deployed site](../docs/screenshots/cloud-versions-approved.png)

2. On the server. Expected: `terse`.

```bash
sudo docker exec careplan-prod-postgres-1 psql -U careplan_user -d careplan -tAc "SHOW log_error_verbosity"
```

3. From your computer, with your host name. Expected: `True` only for 80 and 443 (each closed port takes about 20 seconds).

```powershell
foreach ($port in 22,80,443,3000,5432,6379,8080,8081,9000,9092) { "$port open=$((Test-NetConnection yourname.duckdns.org -Port $port -WarningAction SilentlyContinue).TcpTestSucceeded)" }
```

4. The budget. Expected: `careplan-prod-monthly` in the list.

```powershell
aws budgets describe-budgets --account-id (aws sts get-caller-identity --profile careplan --query Account --output text) --query "Budgets[].BudgetName" --profile careplan
```

### Switch off and on

The instance also shuts itself down 6 hours after each start (`auto_stop_hours`). To keep it on for the current session, run `sudo systemctl stop careplan-autostop.timer` on the server.

```powershell
$id = terraform -chdir=infra/ec2 output -raw instance_id
```

```powershell
aws ec2 stop-instances --instance-ids $id --profile careplan --region eu-north-1
```

```powershell
aws ec2 wait instance-stopped --instance-ids $id --profile careplan --region eu-north-1
```

The record is cleared while the machine shuts down, so check it only once the instance is `stopped`: asked earlier, it still shows the old address. Expected: `127.0.0.1`.

```powershell
Resolve-DnsName yourname.duckdns.org -Type A -DnsOnly
```

```powershell
aws ec2 start-instances --instance-ids $id --profile careplan --region eu-north-1
```

After a start, allow three to five minutes: the machine gets a new IP address, updates the DuckDNS record by itself, and Docker starts the containers again. The data is still there. The same `Resolve-DnsName` check then shows the new address instead of `127.0.0.1`.

A stopped instance gives its public IP back to AWS, which hands it to another customer later. So that the name does not keep pointing there (its new holder could obtain a certificate for it and serve a false sign-in page), the machine sets the record to `127.0.0.1` while shutting down. A shutdown that is forced or cut short cannot do that, and neither can a machine on which a commit from before this was added is deployed: then set *current ip* to `127.0.0.1` on duckdns.org yourself.

### Update, roll back, logs

- **Update:** push to `main`, run *Publish images*, then on the server `sudo careplan backup` and `sudo careplan deploy <new commit>`. Expected: `backup <name>`, `deployed <commit>`.
- **Roll back:** `sudo cat /etc/careplan/releases` lists what ran before; `sudo careplan deploy <older commit>`. Database migrations only go forward: if the newer version added one, also restore the backup taken before the update. A commit older than the first deployable one cannot be deployed.
- **Systemd units** are written at the first boot. If an update changes them, run `sudo careplan install` once.
- **Logs:** `sudo careplan status`, `sudo careplan logs backend` (add `-f` to follow). First boot: `/var/log/cloud-init-output.log`. DNS update: `sudo journalctl -u careplan-dns`.

### Backup and restore

```bash
sudo careplan backup
```

```bash
sudo careplan restore 20261215T093000Z
```

`backup` dumps the application and the Keycloak database into the backup bucket (kept 30 days) and prints the name. `restore` asks you to type `restore`, stops the web, backend and Keycloak containers, replaces both databases and starts them again. Try a restore once before you rely on it. The certificate is not part of the backup: a rebuilt machine requests a new one, and Let's Encrypt issues the same name at most five times a week.

### Rotating a secret

Changing the stored value alone changes nothing: the databases and Keycloak keep the password they were created with.

For `PROD_DB_PASSWORD`, `PROD_KEYCLOAK_DB_PASSWORD`, `PROD_KEYCLOAK_ADMIN_PASSWORD`, `PROD_ASSISTANT_PASSWORD`, `PROD_PHARMACIST_PASSWORD` and `PROD_METRICS_PASSWORD`, first on your computer:

```powershell
powershell -ExecutionPolicy Bypass -File deploy\aws\put-secrets.ps1 -Replace PROD_PHARMACIST_PASSWORD
```

then on the server (it changes the password where it is held and recreates the containers; expected `... rotated`):

```bash
sudo careplan rotate PROD_PHARMACIST_PASSWORD
```

- **DuckDNS token:** create a new one on duckdns.org, `put-secrets.ps1 -Replace DUCKDNS_TOKEN`, then `sudo careplan dns`.
- **E-mail address:** `-Replace PROD_TLS`, then `sudo careplan deploy <current commit>`.
- **Host name:** needs new images and a new Keycloak realm; it is easier to destroy and deploy again.

### Destroy everything

Take a backup first and download it if you want to keep the data: the bucket is deleted too.

```powershell
terraform -chdir=infra/ec2 destroy
```

```powershell
foreach ($name in ((aws ssm get-parameters-by-path --path /careplan/prod --query "Parameters[].Name" --output text --profile careplan --region eu-north-1) -split '\s+' | Where-Object { $_ })) { aws ssm delete-parameter --name $name --profile careplan --region eu-north-1 }
```

Then set *current ip* of the subdomain to `127.0.0.1` on duckdns.org (terminating the machine may not have left it time to do so). The three packages on GitHub and the subdomain cost nothing: keep them to deploy again without publishing images, or delete them.

Check that nothing is left. The first four commands should print `[]`:

```powershell
aws ec2 describe-volumes --query "Volumes[].VolumeId" --profile careplan --region eu-north-1
```

```powershell
aws ec2 describe-addresses --query "Addresses[].PublicIp" --profile careplan --region eu-north-1
```

```powershell
aws ec2 describe-snapshots --owner-ids self --query "Snapshots[].SnapshotId" --profile careplan --region eu-north-1
```

```powershell
aws ec2 describe-vpcs --filters Name=tag:Project,Values=careplan-generator --query "Vpcs[].VpcId" --profile careplan --region eu-north-1
```

The instance, which is listed as `terminated` for about an hour and then not at all:

```powershell
aws ec2 describe-instances --filters Name=tag:Project,Values=careplan-generator --query "Reservations[].Instances[].State.Name" --output text --profile careplan --region eu-north-1
```

No bucket named `careplan-backups-...`, and no budget named `careplan-prod-monthly`:

```powershell
aws s3 ls --profile careplan
```

```powershell
aws budgets describe-budgets --account-id (aws sts get-caller-identity --profile careplan --query Account --output text) --query "Budgets[].BudgetName" --profile careplan
```
