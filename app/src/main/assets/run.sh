#!/system/bin/sh
# Runs a command inside Si's private Linux folder. Mounts live in their own namespace and vanish when it exits.
R="${SI_ROOT:-/data/local/si/linux}"
if [ "$1" != "--inside" ]; then exec unshare -m sh "$0" --inside "$@"; fi
shift
mount -o rprivate none / 2>/dev/null || mount --make-rprivate / 2>/dev/null || mount -o rslave none / 2>/dev/null || { echo "si: could not isolate mounts" >&2; exit 90; }
mount -t proc proc "$R/proc" && mount -o bind /dev "$R/dev" || { echo "si: could not mount" >&2; exit 91; }
mount -o bind /dev/pts "$R/dev/pts" 2>/dev/null
exec chroot "$R" /usr/bin/env -i HOME=/root TERM="${TERM:-xterm-256color}" LANG=C.UTF-8 TMPDIR=/tmp \
  PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
  MCP_TOOL_TIMEOUT=600000 MCP_TIMEOUT=30000 USE_BUILTIN_RIPGREP=0 DISABLE_AUTOUPDATER=1 \
  /bin/sh -c 'cd /root && exec "$@"' sh "$@"
