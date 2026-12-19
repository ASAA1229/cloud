# Oracle Cloud edge (shared VM for JARVIS and Configuration)

One Oracle Cloud Always Free VM runs a shared edge proxy (Caddy) with automatic Let's Encrypt certificates.
JARVIS and the Configuration platform server run as containers on the same VM. ASAA Cloud itself stays on
Render for now; a `cloud` site is prepared but commented out.

```text
Internet ──80/443──> caddy (this kit) ──asaa-edge network──> jarvis:3000          (JARVIS repo)
                                                       └──> configuration:8443   (Configuration repo)
                                                       └──> cloud:8080           (optional, later)
```

Host names use [sslip.io](https://sslip.io), so no domain has to be bought: for public IP `203.0.113.7` the sites
are `https://jarvis.203-0-113-7.sslip.io` and `https://config.203-0-113-7.sslip.io`.

Status: the kit is tested without a VM (see [Tests](#tests)). No VM exists yet, so nothing here has run on
Oracle Cloud.

## Files

| File | Runs on | Purpose |
|---|---|---|
| `deploy.ps1` / `deploy.sh` | operator laptop | Copies the kit, runs `remote-deploy.sh` over SSH, checks HTTPS from outside |
| `remote-deploy.sh` | VM | Runs `bootstrap.sh`, renders + validates the Caddyfile, starts or reloads Caddy |
| `bootstrap.sh` | VM (root) | Docker Engine + Compose from Docker's apt repo, host firewall 80/443, `asaa-edge` network, unattended security upgrades, `/opt/asaa` |
| `render-caddyfile.sh` | VM | Writes the Caddyfile for an IP (`--ip`), optional `--email`, `--with-cloud`, `--max-body` (default 25MB) |
| `compose.yaml` | VM | Caddy `2.11.9`, ports 80/443 (+443/udp for HTTP/3), cert volumes, read-only root filesystem, all capabilities dropped except binding low ports |

On the VM everything lives in `/opt/asaa/edge` (`compose.yaml`, `caddy/Caddyfile`); certificates are in the
`asaa-edge_caddy_data` volume and survive container updates.

What the edge does: TLS with Let's Encrypt (renewed automatically), HTTP to HTTPS redirect (Caddy's automatic
HTTPS, 308), HSTS, `X-Content-Type-Options`, `X-Frame-Options: SAMEORIGIN`, `Referrer-Policy`, a restrictive
`Permissions-Policy` that still allows microphone and camera (JARVIS), no `Server` header on proxied responses, gzip/zstd, request
bodies limited to 25 MB, slow-header timeout 10 s, JSON access log to the container log (rotated at 3 x 10 MB).
WebSockets pass through. Host names that are not configured get no certificate and no answer.

## Owner steps (one time)

These need the owner's Oracle account; nothing here creates cloud resources.

1. **Account**: sign up for Oracle Cloud Free Tier with home region **India West (Mumbai)** or **India South
   (Hyderabad)**. The home region cannot be changed later, and Always Free Ampere capacity is only in the home
   region. The card is verified, not charged, while the account stays on Free Tier and you do not upgrade to
   Pay As You Go.
2. **Budget alert**: Billing & Cost Management > Budgets > Create budget, target the root compartment, amount
   ₹1 or the smallest amount the form accepts (the goal is ₹0 spend), alert rule on actual spend above 0%
   (or the lowest percentage allowed) to your email. Any charge then
   triggers an email.
3. **SSH key** (on the laptop, if it does not exist yet):
   `ssh-keygen -t ed25519 -f $HOME\.ssh\asaa1229_oracle -C asaa-oracle`
4. **VM**: Compute > Instances > Create instance
   - Image: Canonical Ubuntu 24.04 (the aarch64 build is picked automatically for the Ampere shape)
   - Shape: Ampere `VM.Standard.A1.Flex`, up to 4 OCPU and 24 GB memory in total across all A1 instances
     (Always Free). 2 OCPU / 12 GB is enough to start and leaves room for a second VM.
   - Networking: create a new VCN with a public subnet, assign a public IPv4 address.
   - SSH keys: upload `asaa1229_oracle.pub`.
   - Boot volume: default 47 GB is fine (Always Free covers 200 GB of block volume in total).
   - "Out of capacity" for A1 is common in busy regions: retry later or try another availability domain.
5. **Reserve the IP** (optional but recommended): Networking > IP management > Reserved public IPs, then attach it
   to the VM's VNIC. An ephemeral IP changes if the VM is recreated, and with it every sslip.io host name.
6. **Open 80/443 in the VCN**: Networking > Virtual cloud networks > (your VCN) > Security Lists > Default
   Security List > Add Ingress Rules: source `0.0.0.0/0`, TCP, destination port `80`; same for `443`.
   Optional for HTTP/3: UDP `443`. Port 22 is open by default. (The VM's own iptables firewall is opened by
   `bootstrap.sh`; both layers must allow the traffic.)
7. **Deploy the edge** from the laptop (repository root):

   ```powershell
   powershell -ExecutionPolicy Bypass -File ops\oracle\deploy.ps1 -Ip <public-ip>
   ```

   or `bash ops/oracle/deploy.sh --ip <public-ip>`. Optional `-Email you@example.org` registers the Let's
   Encrypt account with an email for expiry notices. Re-running is safe; `-SkipBootstrap` skips the package
   steps. Expect `HTTP 502` for both hosts until the apps are deployed: that already proves DNS, firewall and TLS.

**Idle reclamation**: Oracle may stop Always Free instances that stay idle for 7 days (95th-percentile CPU under
20%, network and, on A1, memory under 20%). A VM running JARVIS usually stays above that; if it gets stopped,
start it again from the console (data is kept). Upgrading the account to Pay As You Go removes reclamation but
makes anything beyond the Always Free limits billable, so keep the budget alert.

## Contract for apps that join the edge

Each app repository ships `deploy/oracle/compose.yaml` and deploys it to `/opt/asaa/<app>` on the VM. The edge
finds the app purely by Docker DNS name on the shared network, so the app's compose file must:

| Rule | JARVIS | Configuration |
|---|---|---|
| Service name (= DNS name on `asaa-edge`) | `jarvis` | `configuration` |
| Port the app listens on inside the container, plain HTTP | `3000` | `8443` |
| Edge host name | `jarvis.<ip-dashes>.sslip.io` | `config.<ip-dashes>.sslip.io` |

- Join the external network: `networks: { asaa-edge: { external: true } }` and list `asaa-edge` under the
  service's `networks`. Put databases and other internal services on a private project network only.
- Do **not** publish ports (`ports:`) for the app; only Caddy listens on the host. Use `expose:` if anything.
- Serve plain HTTP inside the network; TLS ends at Caddy. Trust `X-Forwarded-For` / `X-Forwarded-Proto` from
  the edge only (Caddy sets them), e.g. Express `app.set('trust proxy', 'loopback, uniquelocal')`.
- Public URLs (OIDC redirect URIs, CORS origins, cookie domains) use the `https://<name>.<ip-dashes>.sslip.io`
  host names above.
- `restart: unless-stopped`, a `healthcheck`, and log rotation like the edge's (`max-size: 10m`, `max-file: 3`).
- Images must exist for `linux/arm64` (the VM is Ampere/aarch64).
- Secrets come from an env file on the VM (`/opt/asaa/<app>/.env`, mode 600), never from the repository.

Minimal example:

```yaml
services:
  jarvis:
    image: ghcr.io/asaa1229/jarvis:<version>
    restart: unless-stopped
    env_file: .env
    expose: ["3000"]
    networks: [asaa-edge, default]
networks:
  asaa-edge:
    external: true
```

Start order does not matter: Caddy answers 502 until the app is up and picks it up without a reload.

## Tests

`scripts/edge-smoke.sh` (CI job `edge-smoke` in `.github/workflows/compose-smoke.yml`) checks the kit without a VM:
shellcheck, Caddyfile rendering and input validation, the `rules.v4` edit of `bootstrap.sh` on an Oracle-style
rules file (placed before the REJECT rule, idempotent), `docker compose config`, `caddy validate` of the
production Caddyfile, and a live run: Caddy from `compose.yaml` with a `*.localhost` test Caddyfile (Caddy's
internal CA) in front of stand-in `jarvis` and `configuration` containers on `asaa-edge`, checking proxying,
security headers, the HTTP to HTTPS redirect, the body limit (413), health check and `caddy reload`.

Not covered by tests: `bootstrap.sh` end to end (Docker installation, live iptables, systemd units),
`deploy.ps1`/`deploy.sh` over SSH, and Let's Encrypt issuance. These run for the first time on the real VM.

On Windows (Git Bash, Docker Desktop running): `MSYS_NO_PATHCONV=1 bash scripts/edge-smoke.sh`.
