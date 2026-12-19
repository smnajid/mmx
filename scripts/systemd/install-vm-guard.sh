#!/usr/bin/env bash
# One-time setup of the idle guard on the dev VM. Run with sudo, on the VM.
#
# The guard needs NO Azure rights: it asks .github/workflows/vm.yml to do the
# deallocate. It only needs an authenticated `gh` for the user it runs as.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUN_AS="${MMX_GUARD_USER:-azureuser}"
STATE_DIR="${MMX_STATE_DIR:-/var/lib/mmx-vm}"

echo "==> state directory $STATE_DIR (owned by $RUN_AS)"
install -d -o "$RUN_AS" -g "$RUN_AS" -m 755 "$STATE_DIR"

echo "==> checking gh for $RUN_AS"
if ! sudo -u "$RUN_AS" gh auth status >/dev/null 2>&1; then
  echo "    WARNING: gh is not authenticated for $RUN_AS."
  echo "    The guard will detect idleness but cannot request the deallocate."
  echo "    Fix with:  sudo -u $RUN_AS gh auth login"
else
  echo "    ok"
fi

echo "==> installing units"
install -m 644 "$HERE/mmx-vm-guard.service" /etc/systemd/system/
install -m 644 "$HERE/mmx-vm-guard.timer"   /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now mmx-vm-guard.timer
systemctl list-timers mmx-vm-guard.timer --no-pager

cat <<'NOTE'

==> Still to do once, on GitHub (not on this VM):

  Repo variables:  AZURE_RESOURCE_GROUP=devenv   AZURE_VM_NAME=azure-vm1
  Repo secrets:    AZURE_CLIENT_ID  AZURE_TENANT_ID  AZURE_SUBSCRIPTION_ID
  An App Registration with a federated credential for this repo, holding
  "Virtual Machine Contributor" scoped to the VM only — the same scope the
  Automation Account identity already uses.

==> Deliberately NOT done: giving this VM a managed identity. The guard stops
    the VM through GitHub Actions precisely so the box needs no Azure rights.

Dry-run the probes without waiting for the timer:
  sudo -u azureuser MMX_IDLE_TICKS=99 /home/azureuser/projects/mmx/scripts/vm-idle-guard.sh
NOTE
