Status: needs-triage
Kind: tidiness
Found: 2026-12-31 in save-client-order-before-leg-a (P6 proof)

# mmx-cross-org-start.sh does not stop the identity stub

## Modules / files

- `mmx-cross-org-start.sh` (`cleanup`, identity stub section)

## Problem

The stub is started as `python3 ... | sed ... &`, so the recorded PID is the `sed`. On SIGTERM the trap kills that,
the Python process keeps port 8090, and the script does not exit.
