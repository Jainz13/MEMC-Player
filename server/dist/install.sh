#!/bin/sh
# Installs (or updates) MEMC Media Server on an OpenWrt router.
#   wget -O- https://github.com/Jainz13/MEMC-Player/releases/download/server/install.sh | sh
set -e
BASE="https://github.com/Jainz13/MEMC-Player/releases/download/server"

case "$(uname -m)" in
	aarch64|arm64) BIN=memc-server-linux-arm64 ;;
	armv7*|armv6*) BIN=memc-server-linux-armv7 ;;
	x86_64|amd64) BIN=memc-server-linux-amd64 ;;
	mips*) BIN=memc-server-linux-mipsle ;;
	*) echo "This router's processor ($(uname -m)) isn't supported."; exit 1 ;;
esac

fetch() {
	if command -v uclient-fetch >/dev/null 2>&1; then uclient-fetch -q -O "$2" "$1"
	elif command -v curl >/dev/null 2>&1; then curl -fsSL -o "$2" "$1"
	else wget -q -O "$2" "$1"; fi
}

echo "Downloading $BIN…"
fetch "$BASE/$BIN" /tmp/memc-server.new
chmod +x /tmp/memc-server.new
/tmp/memc-server.new -version >/dev/null
[ -x /etc/init.d/memc-server ] && /etc/init.d/memc-server stop 2>/dev/null || true
mv /tmp/memc-server.new /usr/bin/memc-server

if [ ! -f /etc/memc-server.json ]; then
	# First install: index the first USB drive found under /mnt.
	DRIVE=$(awk '$2 ~ "^/mnt/" {print $2; exit}' /proc/mounts)
	if [ -n "$DRIVE" ]; then
		cat > /etc/memc-server.json <<JSON
{
  "name": "MEMC Media Server",
  "port": 8642,
  "media": ["$DRIVE"],
  "dataDir": "$DRIVE/.memc-server",
  "language": "en-US",
  "scanMinutes": 30,
  "transmission": { "url": "http://127.0.0.1:9091/transmission/rpc" }
}
JSON
		echo "Indexing $DRIVE"
	else
		echo '{ "port": 8642, "transmission": { "url": "http://127.0.0.1:9091/transmission/rpc" } }' > /etc/memc-server.json
		echo "No USB drive mounted under /mnt yet: add your media folder on the settings page."
	fi
	chmod 600 /etc/memc-server.json
fi

fetch "$BASE/memc-server.init" /etc/init.d/memc-server
chmod +x /etc/init.d/memc-server
/etc/init.d/memc-server enable
/etc/init.d/memc-server start

# Keep the settings through firmware upgrades.
grep -qx /etc/memc-server.json /etc/sysupgrade.conf 2>/dev/null || echo /etc/memc-server.json >> /etc/sysupgrade.conf

IP=$(uci -q get network.lan.ipaddr 2>/dev/null || echo "router-ip")
IP=${IP%%/*}
echo
echo "MEMC Media Server is running: http://$IP:8642"
echo "Open that page to add your TMDB key; MEMC Player finds the server by itself."
