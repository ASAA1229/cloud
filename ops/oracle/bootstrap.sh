#!/usr/bin/env bash
# One-time (and safely repeatable) preparation of the ASAA Oracle Cloud Always Free VM
# (Ubuntu 24.04, aarch64 or x86_64). Run as root: `sudo bash bootstrap.sh [operator-user]`.
#
#   1. Docker Engine + Compose plugin from Docker's apt repository; log rotation; operator user in group docker
#   2. Host firewall: opens TCP 80/443 and UDP 443 (HTTP/3) in the image's iptables INPUT chain, in front of
#      Oracle's REJECT rule, and persists them in /etc/iptables/rules.v4 (netfilter-persistent)
#   3. Docker network `asaa-edge` shared by the edge proxy and the apps
#   4. Unattended security upgrades
#   5. /opt/asaa (owned by the operator user)
#
# Every step checks the current state first, so re-running changes nothing on a prepared VM.
set -euo pipefail

EDGE_NETWORK="asaa-edge"
RULES_V4="/etc/iptables/rules.v4"
# proto:port pairs opened on the host firewall.
OPEN_PORTS=("tcp:80" "tcp:443" "udp:443")

log() { printf '\n== %s\n' "$*"; }

# rule_spec <proto> <port>: the iptables arguments of one accept rule (after -A/-I INPUT).
rule_spec() {
  if [ "$1" = "tcp" ]; then
    echo "-p tcp -m state --state NEW -m tcp --dport $2 -j ACCEPT"
  else
    echo "-p $1 -m $1 --dport $2 -j ACCEPT"
  fi
}

# persist_rules_file <file>: adds the accept rules to an iptables-save file in front of the first
# "-A INPUT -j REJECT" line (Oracle's images end INPUT with one), or before the filter table's COMMIT.
# Leaves the file untouched when every rule is already there. Separate function so the smoke test can run it.
persist_rules_file() {
  local file="$1" tmp spec line pending=()
  for p in "${OPEN_PORTS[@]}"; do
    spec="-A INPUT $(rule_spec "${p%%:*}" "${p##*:}")"
    grep -qxF -- "$spec" "$file" || pending+=("$spec")
  done
  [ "${#pending[@]}" -gt 0 ] || return 0
  tmp="$(mktemp)"
  local inserted=0 in_filter=0
  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in
      "*filter") in_filter=1 ;;
    esac
    if [ "$inserted" = 0 ] && [ "$in_filter" = 1 ] && { [[ "$line" == "-A INPUT -j REJECT"* ]] || [ "$line" = "COMMIT" ]; }; then
      printf '%s\n' "${pending[@]}" >>"$tmp"
      inserted=1
    fi
    [ "$line" != "COMMIT" ] || in_filter=0
    printf '%s\n' "$line" >>"$tmp"
  done <"$file"
  if [ "$inserted" = 0 ]; then
    rm -f "$tmp"; echo "no *filter table in $file" >&2; return 1
  fi
  cat "$tmp" >"$file"
  rm -f "$tmp"
}

# The smoke test sources this file with ASAA_BOOTSTRAP_LIB_ONLY=1 to test the functions above.
if [ "${ASAA_BOOTSTRAP_LIB_ONLY:-0}" = 1 ]; then
  # shellcheck disable=SC2317 # exit is reached only when the file is executed instead of sourced
  return 0 2>/dev/null || exit 0
fi

[ "$(id -u)" = 0 ] || { echo "run as root: sudo bash $0" >&2; exit 1; }
OPERATOR="${1:-${SUDO_USER:-ubuntu}}"
id "$OPERATOR" >/dev/null 2>&1 || { echo "no such user: $OPERATOR" >&2; exit 1; }
# shellcheck source=/dev/null
. /etc/os-release
[ "${ID:-}" = "ubuntu" ] || { echo "expected Ubuntu, found ${ID:-unknown}" >&2; exit 1; }
export DEBIAN_FRONTEND=noninteractive

log "Base packages"
apt-get update -q
# Never let the package's install hook overwrite the saved rules with the live ones.
echo "iptables-persistent iptables-persistent/autosave_v4 boolean false" | debconf-set-selections
echo "iptables-persistent iptables-persistent/autosave_v6 boolean false" | debconf-set-selections
apt-get install -y -q ca-certificates curl iptables-persistent netfilter-persistent unattended-upgrades

log "Docker Engine and Compose plugin (Docker's apt repository)"
install -m 0755 -d /etc/apt/keyrings
if [ ! -s /etc/apt/keyrings/docker.asc ]; then
  curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
  chmod a+r /etc/apt/keyrings/docker.asc
fi
docker_sources="Types: deb
URIs: https://download.docker.com/linux/ubuntu
Suites: ${UBUNTU_CODENAME:-$VERSION_CODENAME}
Components: stable
Architectures: $(dpkg --print-architecture)
Signed-By: /etc/apt/keyrings/docker.asc"
if [ "$(cat /etc/apt/sources.list.d/docker.sources 2>/dev/null)" != "$docker_sources" ]; then
  printf '%s\n' "$docker_sources" >/etc/apt/sources.list.d/docker.sources
  apt-get update -q
fi
apt-get install -y -q docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin

daemon_json='{
  "log-driver": "json-file",
  "log-opts": { "max-size": "10m", "max-file": "3" },
  "live-restore": true
}'
if [ ! -f /etc/docker/daemon.json ]; then
  printf '%s\n' "$daemon_json" >/etc/docker/daemon.json
  systemctl restart docker
elif [ "$(cat /etc/docker/daemon.json)" != "$daemon_json" ]; then
  echo "note: /etc/docker/daemon.json exists with other content; left unchanged"
fi
systemctl enable --now docker containerd
usermod -aG docker "$OPERATOR"
docker version --format 'docker {{.Server.Version}} ({{.Server.Arch}})'
docker compose version

log "Host firewall: open ${OPEN_PORTS[*]}"
for p in "${OPEN_PORTS[@]}"; do
  proto="${p%%:*}" port="${p##*:}"
  # shellcheck disable=SC2046 # rule_spec yields separate iptables words on purpose
  if ! iptables -C INPUT $(rule_spec "$proto" "$port") 2>/dev/null; then
    reject_line="$(iptables -L INPUT --line-numbers -n | awk '$2 == "REJECT" { print $1; exit }')"
    # shellcheck disable=SC2046
    if [ -n "$reject_line" ]; then
      iptables -I INPUT "$reject_line" $(rule_spec "$proto" "$port")
    else
      iptables -A INPUT $(rule_spec "$proto" "$port")
    fi
    echo "opened $proto/$port"
  fi
done
# Edit the saved rules file instead of `netfilter-persistent save`: a save would also persist Docker's own chains.
if [ -f "$RULES_V4" ]; then
  persist_rules_file "$RULES_V4"
else
  install -m 0755 -d "$(dirname "$RULES_V4")"
  iptables-save -t filter | grep -v -e '^:DOCKER' -e 'DOCKER' >"$RULES_V4"
fi
systemctl enable netfilter-persistent >/dev/null 2>&1 || true

log "Docker network $EDGE_NETWORK"
docker network inspect "$EDGE_NETWORK" >/dev/null 2>&1 || docker network create "$EDGE_NETWORK"

log "Unattended security upgrades"
cat >/etc/apt/apt.conf.d/20auto-upgrades <<'EOF'
APT::Periodic::Update-Package-Lists "1";
APT::Periodic::Unattended-Upgrade "1";
APT::Periodic::AutocleanInterval "7";
EOF
systemctl enable --now unattended-upgrades >/dev/null

log "/opt/asaa"
install -d -m 0755 -o "$OPERATOR" -g "$OPERATOR" /opt/asaa /opt/asaa/edge /opt/asaa/edge/caddy

log "PASS: bootstrap complete (log out and in again for the docker group to apply to $OPERATOR)"
