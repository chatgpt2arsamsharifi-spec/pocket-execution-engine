#!/usr/bin/env bash
set -euo pipefail

avd_name="${PEE_AVD_NAME:-test}"
avd_home="${ANDROID_AVD_HOME:?ANDROID_AVD_HOME is not set}"
config_file="${avd_home}/${avd_name}.avd/config.ini"

if [[ ! -f "${config_file}" ]]; then
  echo "AVD config not found: ${config_file}" >&2
  exit 1
fi

# The emulator-runner action appends disk.dataPartition.size to config.ini.
# Replace every occurrence so no earlier default value can win.
sed -i '/^[[:space:]]*disk\.dataPartition\.size[[:space:]]*=/d' "${config_file}"
printf '\ndisk.dataPartition.size=2048M\n' >> "${config_file}"

count="$(grep -c '^disk\.dataPartition\.size=2048M$' "${config_file}")"
if [[ "${count}" -ne 1 ]]; then
  echo "Failed to enforce a single bounded userdata partition setting." >&2
  exit 1
fi

echo "Verified AVD userdata partition configuration:"
grep '^disk\.dataPartition\.size=' "${config_file}"
