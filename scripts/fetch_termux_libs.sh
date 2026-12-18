#!/usr/bin/env bash
# Fetches Termux's proot, libtalloc and libandroid-shmem packages for every supported Android ABI
# and places the binaries under app/src/main/assets/termux/<abi>/.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="$ROOT_DIR/app/src/main/assets/termux"
REPO_BASE="https://packages-cf.termux.dev/apt/termux-main"
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

fetch() {
  local url="$1"
  local dest="$2"
  curl -fsSL --retry 4 --retry-delay 2 --connect-timeout 25 --max-time 300 "$url" -o "$dest"
}

extract_deb() {
  local deb="$1"
  local dest="$2"
  mkdir -p "$dest"
  if command -v dpkg-deb >/dev/null 2>&1; then
    dpkg-deb -x "$deb" "$dest"
  else
    (
      cd "$dest"
      ar x "$deb"
      local data
      data="$(ls data.tar.* 2>/dev/null | head -n 1 || true)"
      if [ -z "$data" ]; then
        echo "No data.tar.* found inside $deb" >&2
        return 1
      fi
      tar -xf "$data"
    )
  fi
}

package_filename() {
  local packages_file="$1"
  local pkg="$2"
  awk -v pkg="$pkg" '
    BEGIN { RS=""; FS="\n" }
    {
      found = 0; filename = "";
      for (i = 1; i <= NF; i++) {
        if ($i == "Package: " pkg) found = 1;
        if (index($i, "Filename: ") == 1) filename = substr($i, 11);
      }
      if (found && filename != "") { print filename; exit }
    }
  ' "$packages_file"
}

ARCHES=(
  "arm64-v8a:aarch64"
  "armeabi-v7a:arm"
  "x86_64:x86_64"
  "x86:i686"
)

rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR"

for pair in "${ARCHES[@]}"; do
  abi="${pair%%:*}"
  arch="${pair##*:}"
  echo "==> Fetching Termux runtime for $abi ($arch)"
  packages_file="$WORK_DIR/Packages-$arch"
  fetch "$REPO_BASE/dists/stable/main/binary-$arch/Packages" "$packages_file"

  dest_abi="$OUT_DIR/$abi"
  mkdir -p "$dest_abi/bin" "$dest_abi/lib" "$dest_abi/libexec/proot"

  for pkg in proot libtalloc libandroid-shmem; do
    filename="$(package_filename "$packages_file" "$pkg")"
    if [ -z "$filename" ]; then
      echo "Could not find package $pkg in Termux index for $arch" >&2
      exit 1
    fi
    deb="$WORK_DIR/${pkg}-${arch}.deb"
    fetch "$REPO_BASE/$filename" "$deb"
    extract="$WORK_DIR/ext-${pkg}-${arch}"
    extract_deb "$deb" "$extract"
    pfx="$extract/data/data/com.termux/files/usr"

    case "$pkg" in
      proot)
        cp -L "$pfx/bin/proot" "$dest_abi/bin/proot"
        cp -L "$pfx/libexec/proot/loader" "$dest_abi/libexec/proot/loader"
        if [ -e "$pfx/libexec/proot/loader32" ]; then
          cp -L "$pfx/libexec/proot/loader32" "$dest_abi/libexec/proot/loader32"
        else
          # 32-bit-only ABIs use the primary loader for 32-bit guests as well.
          cp -L "$pfx/libexec/proot/loader" "$dest_abi/libexec/proot/loader32"
        fi
        ;;
      libtalloc)
        lib="$(find "$pfx/lib" -maxdepth 1 -name 'libtalloc.so.2*' 2>/dev/null | sort | head -n 1 || true)"
        if [ -z "$lib" ]; then
          lib="$(find "$pfx/lib" -maxdepth 1 -name 'libtalloc.so*' 2>/dev/null | sort | head -n 1 || true)"
        fi
        if [ -z "$lib" ]; then
          echo "libtalloc.so.2 not found in package for $arch" >&2
          exit 1
        fi
        cp -L "$lib" "$dest_abi/lib/libtalloc.so.2"
        ;;
      libandroid-shmem)
        lib="$(find "$pfx/lib" -maxdepth 1 -name 'libandroid-shmem.so*' 2>/dev/null | sort | head -n 1 || true)"
        if [ -z "$lib" ]; then
          echo "libandroid-shmem.so not found in package for $arch" >&2
          exit 1
        fi
        cp -L "$lib" "$dest_abi/lib/libandroid-shmem.so"
        ;;
    esac
  done

  for required in \
    "$dest_abi/bin/proot" \
    "$dest_abi/lib/libtalloc.so.2" \
    "$dest_abi/lib/libandroid-shmem.so" \
    "$dest_abi/libexec/proot/loader" \
    "$dest_abi/libexec/proot/loader32"; do
    if [ ! -s "$required" ]; then
      echo "Missing or empty runtime file: $required" >&2
      exit 1
    fi
  done
  chmod 0755 "$dest_abi/bin/proot" "$dest_abi/libexec/proot/loader" "$dest_abi/libexec/proot/loader32"
  chmod 0644 "$dest_abi/lib/libtalloc.so.2" "$dest_abi/lib/libandroid-shmem.so"
  echo "    OK: $dest_abi"
done

echo "Termux runtime assets fetched into $OUT_DIR"
find "$OUT_DIR" -type f -exec ls -lh {} \;
