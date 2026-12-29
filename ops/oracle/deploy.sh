#!/usr/bin/env bash
# Bash twin of deploy.ps1 (Linux, macOS, Git Bash):
#   ops/oracle/deploy.sh --ip <public-ip> [--user ubuntu] [--key ~/.ssh/asaa1229_oracle] [--email <acme-email>]
#                        [--with-cloud] [--skip-bootstrap]
# Copies the kit, runs remote-deploy.sh on the VM, then checks HTTPS reachability of the edge hosts from here.
set -euo pipefail
KIT="$(cd "$(dirname "$0")" && pwd)"

ip="" user="ubuntu" key="$HOME/.ssh/asaa1229_oracle" with_cloud=0 remote_args=() timeout="${CHECK_TIMEOUT:-180}"
while [ $# -gt 0 ]; do
  case "$1" in
    --ip) ip="${2:-}"; shift 2 ;;
    --user) user="${2:-}"; shift 2 ;;
    --key) key="${2:-}"; shift 2 ;;
    --email)
      [[ "${2:-}" =~ ^[^[:space:]@\'\"]+@[^[:space:]@\'\"]+\.[^[:space:]@\'\"]+$ ]] || { echo "invalid --email" >&2; exit 2; }
      remote_args+=(--email "'$2'"); shift 2 ;;
    --with-cloud) with_cloud=1; remote_args+=(--with-cloud); shift ;;
    --skip-bootstrap) remote_args+=(--skip-bootstrap); shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
[[ "$ip" =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}$ ]] || { echo "--ip must be an IPv4 address" >&2; exit 2; }
[ -f "$key" ] || { echo "SSH private key not found: $key" >&2; exit 2; }

suffix="${ip//./-}.sslip.io"
target="$user@$ip"
ssh_opts=(-i "$key" -o StrictHostKeyChecking=accept-new -o BatchMode=yes -o ConnectTimeout=20)

echo "== Copy the kit to $target:~/asaa-edge-kit"
ssh "${ssh_opts[@]}" "$target" "mkdir -p ~/asaa-edge-kit"
scp "${ssh_opts[@]}" "$KIT/bootstrap.sh" "$KIT/render-caddyfile.sh" "$KIT/remote-deploy.sh" "$KIT/compose.yaml" \
  "$target:~/asaa-edge-kit/"

echo "== Run the VM-side deployment"
# shellcheck disable=SC2029 # the arguments are meant to expand here, on the operator machine
ssh "${ssh_opts[@]}" "$target" \
  "cd ~/asaa-edge-kit && sed -i 's/\r\$//' *.sh *.yaml && bash remote-deploy.sh --ip $ip ${remote_args[*]}"

echo "== Check HTTPS from this machine (certificates can take a minute on first deploy)"
hosts=("jarvis.$suffix" "config.$suffix")
[ "$with_cloud" = 0 ] || hosts+=("cloud.$suffix")
failed=0
for h in "${hosts[@]}"; do
  deadline=$((SECONDS + timeout)) code=000
  while [ "$SECONDS" -lt "$deadline" ]; do
    code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 15 "https://$h/" || true)"
    [ "$code" = 000 ] || break
    sleep 5
  done
  redirect="$(curl -s -o /dev/null -w '%{http_code} %{redirect_url}' --max-time 15 "http://$h/" || true)"
  case "$code" in
    000) echo "FAIL  https://$h/  no TLS answer within ${timeout}s"; failed=1 ;;
    502|503) echo "OK    https://$h/  TLS valid, HTTP $code (app behind it not deployed or not healthy yet); http -> $redirect" ;;
    *) echo "OK    https://$h/  TLS valid, HTTP $code; http -> $redirect" ;;
  esac
done
if [ "$failed" = 1 ]; then
  echo "Edge not reachable over HTTPS. Check the VCN security list (ingress TCP 80/443) and Caddy's log:" >&2
  echo "  ssh $target 'sudo docker compose -f /opt/asaa/edge/compose.yaml logs caddy'" >&2
  exit 1
fi
echo "== PASS: edge deployed. Apps join it with their deploy/oracle/compose.yaml (see ops/oracle/README.md)."
