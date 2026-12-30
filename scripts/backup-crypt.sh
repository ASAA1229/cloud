# shellcheck shell=bash
# Encryption of database dumps, sourced by db-backup.sh and db-restore.sh. GnuPG with a passphrase: AES-256, a slow
# salted key derivation, and an integrity check that fails on a wrong key or any changed byte. gpg is part of
# Git for Windows and of the common Linux distributions.
#
# BACKUP_KEY_FILE names a file whose first line is the passphrase, at least 32 characters:
#   openssl rand -hex 32 > backup.key
# Keep it away from the backups. Whoever has both can read everything; without it a backup cannot be restored.

backup_key_check() {
  command -v gpg >/dev/null || { echo "FAIL: gpg is not installed" >&2; return 1; }
  [ -f "$BACKUP_KEY_FILE" ] || { echo "FAIL: no such key file: $BACKUP_KEY_FILE" >&2; return 1; }
  local key
  IFS= read -r key < "$BACKUP_KEY_FILE" || true
  key="${key%$'\r'}"
  [ "${#key}" -ge 32 ] || { echo "FAIL: the key in $BACKUP_KEY_FILE is shorter than 32 characters (create one with: openssl rand -hex 32)" >&2; return 1; }
}

# A key ring of its own, so neither the user's gpg settings nor their agent's cache play a part.
backup_gpg() {
  local home rc=0
  home="$(mktemp -d)"
  # Without the carriage return, a key file saved on Windows gives the same key on Linux.
  gpg --homedir "$home" --batch --quiet --no-tty --pinentry-mode loopback \
    --passphrase-file <(head -n 1 "$BACKUP_KEY_FILE" | tr -d '\r') "$@" || rc=$?
  gpgconf --homedir "$home" --kill all >/dev/null 2>&1 || true
  rm -rf "$home"
  return "$rc"
}

backup_encrypt() { # stdin to stdout
  backup_gpg --symmetric --cipher-algo AES256 --s2k-mode 3 --s2k-digest-algo SHA512 --s2k-count 65011712 \
    --compress-algo none --output -
}

backup_decrypt() { # FILE to stdout. The integrity result comes last, so trust the output only after exit code 0.
  backup_gpg --decrypt --output - "$1"
}
