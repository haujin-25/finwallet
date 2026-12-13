#!/usr/bin/env bash
set -euo pipefail
version=0.76.2
case "$(uname -s)/$(uname -m)" in
    Linux/x86_64) artifact=Linux-64bit; sha=bc0fc726e017b8927a62b2d3531d7a84ee01769daf5c99ed866dced54089fdbf ;;
    Darwin/arm64) artifact=macOS-ARM64; sha=ae7ea358326960406b703c77b2ac490190797d80b306b5b50c2a27221da0a5b8 ;;
    *) printf '%s\n' 'Unsupported Trivy installation platform.' >&2; exit 1 ;;
esac
destination=${1:?Specify a tool installation directory}
mkdir -p "$destination"
archive="trivy_${version}_${artifact}.tar.gz"
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
curl --fail --silent --show-error --location --max-time 180 \
    "https://github.com/aquasecurity/trivy/releases/download/v$version/$archive" -o "$scratch/$archive"
(cd "$scratch" && printf '%s  %s\n' "$sha" "$archive" | shasum -a 256 -c -)
tar -xf "$scratch/$archive" -C "$destination" trivy
