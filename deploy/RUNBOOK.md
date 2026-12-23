# Tomato Live: deployment runbook (Oracle Cloud Always Free, ARM64)

This guide takes you from nothing to a live HTTPS URL. Steps marked **[Oracle console]** need you to click in the Oracle Cloud web page. Everything else is typed into the VM over SSH.

Stack: Docker Compose runs four containers: `caddy` (HTTPS), `app` (Spring Boot), `postgres`, `redis`. Files: `Dockerfile`, `compose.prod.yaml`, `deploy/Caddyfile`, `deploy/backup.sh`.

## 0. What you need
- An Oracle Cloud account (Always Free). A credit card is needed for sign-up verification only.
- A free DuckDNS account (sign in with GitHub or Google at duckdns.org).
- The GitHub URL of this repository.
- A terminal with `ssh` (Windows 10/11 PowerShell has it built in).

## 1. Create the VM  **[Oracle console]**
1. Console menu, Compute, Instances, **Create instance**.
2. Name: `tomato`. Image: **Canonical Ubuntu 24.04** (or 22.04).
3. Shape: Change shape, Ampere, **VM.Standard.A1.Flex**, **2 OCPU, 12 GB** (the Always Free maximum at the time of writing).
4. Networking: keep the default VCN and public subnet, and make sure **Assign a public IPv4 address** is on.
5. SSH keys: choose "Generate a key pair" and **download the private key** (keep it safe), or paste your own public key.
6. Boot volume: 50 GB is fine (Always Free allows up to 200 GB total).
7. Create. If you get "Out of capacity for shape VM.Standard.A1.Flex", try another availability domain, try again later (capacity changes hourly), or retry a few times a day. Do this early.
8. Note the **public IP** shown on the instance page.

Connect (replace the key path and IP):
```
ssh -i C:\path\to\ssh-key.key ubuntu@<PUBLIC_IP>
```
(On Windows, if ssh complains about key permissions, restrict the file to your user only.)

## 2. Open ports 80 and 443 in TWO places
Both are required. Missing either one makes the site time out. The most common cause of "it works inside the VM but not from outside" is forgetting one of them.

### 2a. VCN security list  **[Oracle console]**
Networking, Virtual cloud networks, your VCN, Subnets, the public subnet, **Default Security List**, **Add Ingress Rules**. Add two rules:

| Source CIDR | IP protocol | Destination port |
|---|---|---|
| 0.0.0.0/0 | TCP | 80 |
| 0.0.0.0/0 | TCP | 443 |

(Port 22 for SSH is already there. Leave source port empty.)

### 2b. The VM's own firewall (iptables)
Oracle's Ubuntu images ship with iptables rules that reject everything except SSH. On the VM:
```
sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 80 -j ACCEPT
sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 443 -j ACCEPT
sudo apt-get update && sudo apt-get install -y iptables-persistent   # answer Yes to save current rules
sudo netfilter-persistent save
```
Check the order: `sudo iptables -L INPUT -n --line-numbers`. The two ACCEPT lines must appear **before** the final `REJECT ... icmp-host-prohibited` line. If they are after it, delete and re-insert them at a lower position number (`sudo iptables -D INPUT <n>`, then `-I INPUT <smaller n>`), then `sudo netfilter-persistent save` again.

## 3. Install Docker
```
sudo apt-get update
sudo apt-get install -y ca-certificates curl git
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker $USER
sudo systemctl enable --now docker
```
Log out and back in (`exit`, then ssh again) so the `docker` group applies. Check: `docker version` and `docker compose version`. Docker starting at boot (`enable`) is what brings the stack back after a reboot; the containers use `restart: unless-stopped`.

## 4. DuckDNS (free hostname for HTTPS)
1. At duckdns.org create a sub-domain, e.g. `tomatolive` (gives `tomatolive.duckdns.org`).
2. Set its **current ip** to the VM's public IP and click update.
3. Verify from your own computer: `nslookup tomatolive.duckdns.org` returns the VM IP.

The Oracle public IP stays the same while the instance exists (reserved/ephemeral IPs survive reboots, but not deleting the instance). If you ever recreate the VM, update DuckDNS.

Caddy gets a Let's Encrypt certificate automatically for `DOMAIN`, but only if ports 80/443 are reachable from the internet (step 2) and DNS points at the VM.

## 5. Get the code and configure `.env`
```
sudo mkdir -p /opt/tomato && sudo chown $USER:$USER /opt/tomato
cd /opt/tomato
git clone <YOUR_REPO_URL> app
cd app
cp .env.example .env
nano .env
```
Edit these values (everything else can stay as is):

| Variable | What to put |
|---|---|
| `DOMAIN` | your DuckDNS name, e.g. `tomatolive.duckdns.org` |
| `ACME_EMAIL` | your email (certificate expiry notices) |
| `POSTGRES_PASSWORD` | a long random password: `openssl rand -base64 24` |
| `JWT_SECRET` | `openssl rand -base64 48` |
| `PAYMENT_WEBHOOK_SECRET` | the value the evaluators sign with (for this project `whsec_aiopen_r2_test`) |
| `EVAL_ENABLED` | `true` only while evaluators use `/api/eval/actors`, otherwise `false` |
| `DEMO_ADMIN_PASSWORD` | password for `admin@tomato.test`; if left empty in production the admin account is not created (customer, restaurant and rider demo logins still use `Demo@12345`) |
| `LLM_PROVIDER` / `GEMINI_API_KEY` / `GROQ_API_KEY` | optional, for the AI support feature (`none` disables the LLM) |

Do not use `$`, `#` or quotes in passwords (compose treats `$` specially). Keep `.env` private: `chmod 600 .env`. It is git-ignored; never commit it.

Validate before starting: `docker compose -f compose.prod.yaml config > /dev/null && echo OK`. A "set X in .env" error names the missing variable.

## 6. First deploy
```
cd /opt/tomato/app
docker compose -f compose.prod.yaml up -d --build
```
The first build takes several minutes on the VM (it downloads Maven dependencies and compiles). Watch progress:
```
docker compose -f compose.prod.yaml ps          # app shows "healthy" after ~1-2 minutes
docker compose -f compose.prod.yaml logs -f app
docker compose -f compose.prod.yaml logs caddy   # shows the certificate being obtained
```
Test: `curl -i https://<DOMAIN>/actuator/health` should return `200` and `{"status":"UP"}`. Then open `https://<DOMAIN>/docs` in a browser.

## 7. Update to a new version
```
cd /opt/tomato/app
git pull
docker compose -f compose.prod.yaml up -d --build
docker image prune -f
```
Compose rebuilds only the app image and recreates only changed containers. Database data lives in the `pgdata` volume and survives rebuilds. Database migrations (Flyway) run automatically at app start.

Roll back: `git checkout <previous-commit>` and repeat the `up -d --build` command.

## 8. Backups (nightly, keep 7)
```
mkdir -p /opt/tomato/backups
chmod +x /opt/tomato/app/deploy/backup.sh   # required once, or cron cannot run it
/opt/tomato/app/deploy/backup.sh        # run once by hand to test
ls -lh /opt/tomato/backups
crontab -e
```
Add this line (03:15 server time every night):
```
15 3 * * * /opt/tomato/app/deploy/backup.sh >> /opt/tomato/backups/backup.log 2>&1
```
The script dumps with `pg_dump` inside the postgres container, gzips to `/opt/tomato/backups/tomato-<timestamp>.sql.gz` and deletes all but the newest 7.

Restore (this replaces current data):
```
cd /opt/tomato/app
docker compose -f compose.prod.yaml stop app
gunzip -c /opt/tomato/backups/tomato-XXXX.sql.gz | docker compose -f compose.prod.yaml exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d postgres -c "DROP DATABASE IF EXISTS $POSTGRES_DB" -c "CREATE DATABASE $POSTGRES_DB"'
gunzip -c /opt/tomato/backups/tomato-XXXX.sql.gz | docker compose -f compose.prod.yaml exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
docker compose -f compose.prod.yaml start app
```
Backups sit on the same VM. Copy them elsewhere now and then (`scp` to your computer) in case the VM is lost.

## 9. Idle reclamation (important for a link that must stay up until 2027-01-31)
Oracle may reclaim an Always Free instance it judges idle. Per the architecture notes (verified 2026-12-22, **re-check Oracle's current docs**), an A1 instance counts as idle only if, over 7 days, CPU p95 is below 20%, network is below 20% **and** memory is below 20%. This stack pre-touches a 1.5 GB heap plus Postgres and Redis, which keeps memory use above the line, so it should not qualify. Extra safety:
- **[Oracle console]** Upgrade the account to **Pay-As-You-Go**. Always Free resources stay free, and reclamation of idle instances is much less likely. Set a budget alert in Billing so you notice any charge.
- Check the instance's metrics (Compute, Instance, Metrics) after a few days; memory should sit well above 20%.
- Do not use the 1 GB AMD E2.1.Micro shape; it is too small for this stack.

## 10. Troubleshooting
| Symptom | Likely cause and fix |
|---|---|
| Browser times out on `http://<IP>` | Port not open. Re-check **both** the VCN security list and iptables (step 2). Test from the VM: `curl -I localhost:80` works but from outside does not means a firewall/VCN problem. |
| Caddy log: "Timeout during connect" / ACME failure | DNS does not point to the VM yet, or port 80 is blocked. Fix, then `docker compose -f compose.prod.yaml restart caddy`. Let's Encrypt rate-limits repeated failures, so fix first, then retry. |
| Browser shows a certificate warning | The certificate has not been issued yet (check `logs caddy`), or you opened the raw IP instead of the DuckDNS name. |
| `app` never becomes healthy | `docker compose -f compose.prod.yaml logs app`. Look for a DB or Redis connection error, a missing `JWT_SECRET`/webhook secret, or a Flyway error. |
| `docker compose ... config` says "set X in .env" | That variable is empty or missing in `.env`. |
| Build killed or very slow | Out of memory during the Maven build: `free -h`. Stop other containers during the build, or add 2 GB swap: `sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile`. |
| Live tracking (SSE) stalls or arrives in bursts | Something between client and app is buffering. Caddy is set to `flush_interval -1`; check you did not put another proxy in front. |
| 502 from Caddy | The app is restarting or unhealthy. Check `ps` and `logs app`. |
| Disk filling up | `docker system df`; `docker image prune -f`; old backups; logs are already capped (10 MB x 3 per container). |
| Everything is down after a VM reboot | `sudo systemctl status docker`; it must be enabled (step 3). Then `docker compose -f compose.prod.yaml up -d`. |
| Postgres data directory error after changing the image major version | Postgres 18 keeps data under `/var/lib/postgresql/<major>/`. Do not change `postgres:18` without a dump and restore (step 8). |

Useful commands:
```
docker compose -f compose.prod.yaml ps
docker compose -f compose.prod.yaml logs --tail 100 app
docker compose -f compose.prod.yaml restart app
docker stats --no-stream          # memory use per container vs limits
```

## 11. Testing the stack locally (no Oracle needed)
With Docker Desktop running, in the repo root:
```
cp .env.example .env     # then set DOMAIN=localhost, POSTGRES_PASSWORD, JWT_SECRET, PAYMENT_WEBHOOK_SECRET to throwaway values
docker compose -f compose.prod.yaml up -d --build
curl -k https://localhost/actuator/health
```
For `localhost`, Caddy issues a certificate from its own internal CA (hence `-k`). Stop with `docker compose -f compose.prod.yaml down` (add `-v` to also delete the data volumes). On a laptop with less than 5 GB free for Docker, lower the memory in `JAVA_OPTS` and `mem_limit` first.
