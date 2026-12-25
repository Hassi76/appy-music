#!/bin/bash
# Installs the .deb on the system it runs on and uses the app as a person would: started from its menu entry, under KDE's
# own window manager, on X11 and on Wayland, without --no-sandbox. Leaves screenshots and logs in $2.
#   test-linux.sh <package.deb> <results dir> [AppImage]      as root
set -u
deb=$(realpath "$1"); final=$(realpath -m "$2"); out=/tmp/appy-results; image=${3:+$(realpath "$3")}; rm -rf "$out"; mkdir -p "$out"; chmod 777 "$out"
trap 'mkdir -p "$final"; cp -r "$out/." "$final/"; chmod -R a+rwX "$final"' EXIT
fail=0; ok(){ echo "PASS  $*"; }; no(){ echo "FAIL  $*"; fail=1; }
. /etc/os-release; echo "== $PRETTY_NAME"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq "$deb" > "$out/install.log" 2>&1 && ok "installs with apt" || { no "install"; tail -20 "$out/install.log"; exit 1; }
apt-get install -y -qq fuse3 xvfb dbus-x11 imagemagick x11-utils xdotool desktop-file-utils procps > "$out/tools.log" 2>&1 || no "test tools"
apt-get install -y -qq kwin-x11 >> "$out/tools.log" 2>&1 || true
app=/opt/appy-music
entry=/usr/share/applications/appy-music.desktop
[ -f "$entry" ] && desktop-file-validate "$entry" && ok "menu entry is valid" || no "menu entry"
cat "$entry"
n=$(ls /usr/share/icons/hicolor/{16x16,22x22,32x32,48x48,64x64,128x128,256x256,512x512}/apps/appy-music.png 2>/dev/null | wc -l); [ "$n" = 8 ] && ok "icon is in the theme at every size" || { no "icon"; find /usr/share/icons -name 'appy-music*'; }
missing=$(ldd "$app/appy-music" | grep 'not found'); [ -z "$missing" ] && ok "every library is there" || no "missing: $missing"
command -v appy-music > /dev/null && ok "appy-music command" || no "command"
[ "$(stat -c %a:%U "$app/chrome-sandbox")" = 4755:root ] && ok "sandbox helper is set up" || no "sandbox helper"
case "$(sed -n "s/^Exec=//p" "$entry")" in *"$app/appy-music"*) ok "menu entry starts the right program";; *) no "menu entry program";; esac
grep -qx "Name=Appy Music" "$entry" && ok "menu shows Appy Music" || no "menu name"
id tester > /dev/null 2>&1 || useradd -m tester
cat > /tmp/session.sh <<'S'
mode=$1; out=$2; shift 2
unset XDG_CONFIG_HOME XDG_DATA_HOME XDG_CACHE_HOME XDG_STATE_HOME
export XDG_RUNTIME_DIR=/tmp/run-tester XDG_CURRENT_DESKTOP=KDE KDE_SESSION_VERSION=6 KDE_FULL_SESSION=true DESKTOP_SESSION=plasma LIBGL_ALWAYS_SOFTWARE=1 QT_QUICK_BACKEND=software
mkdir -p $XDG_RUNTIME_DIR; chmod 700 $XDG_RUNTIME_DIR; cd ~
if [ "$mode" = x11 ]; then
  export XDG_SESSION_TYPE=x11
  command -v kwin_x11 > /dev/null && { kwin_x11 > "$out/kwin-x11.log" 2>&1 & sleep 4; }
  # The whole desktop where it is installed, for the taskbar and the tray.
  command -v plasmashell > /dev/null && { kded6 > /dev/null 2>&1 & plasmashell > "$out/plasmashell.log" 2>&1 & sleep 15; }
else
  export XDG_SESSION_TYPE=wayland; unset DISPLAY
  kwin_wayland --virtual --width 1400 --height 900 --no-lockscreen --socket wayland-appy > "$out/kwin-wayland.log" 2>&1 &
  sleep 5
  [ -S $XDG_RUNTIME_DIR/wayland-appy ] || { KWIN_COMPOSE=Q kwin_wayland --virtual --width 1400 --height 900 --no-lockscreen --socket wayland-appy >> "$out/kwin-wayland.log" 2>&1 & sleep 5; }
  export WAYLAND_DISPLAY=wayland-appy
  [ -S $XDG_RUNTIME_DIR/wayland-appy ] || { echo "NOKWIN" > "$out/$mode.state"; exit; }
fi
"$@" > "$out/$mode.log" 2>&1 & pid=$!
sleep 25
{ kill -0 $pid 2>/dev/null && echo ALIVE || echo DEAD
  echo "windows: $(pgrep -u tester -fc 'type=renderer')"
  pgrep -u tester -fa -- '--no-sandbox' | grep -v session.sh | head -1 | sed 's/^/NOSANDBOX /' ; } > "$out/$mode.state"
if [ "$mode" = x11 ]; then
  w=$(xdotool search --onlyvisible --name 'Appy Music' | tail -1)
  { echo "id $w"; xprop -id ${w:-none} WM_CLASS _NET_WM_NAME _KDE_NET_WM_DESKTOP_FILE _GTK_APPLICATION_ID 2>&1; xdotool getwindowgeometry $w; } > "$out/$mode.window"
  import -window root "$out/$mode.png"
  gdbus call --session --dest org.kde.StatusNotifierWatcher --object-path /StatusNotifierWatcher --method org.freedesktop.DBus.Properties.Get org.kde.StatusNotifierWatcher RegisteredStatusNotifierItems > "$out/$mode.tray" 2>&1
  xdotool windowsize $w 900 650; sleep 2; import -window root "$out/$mode-small.png"
fi
kill $pid; sleep 3; kill -0 $pid 2>/dev/null && echo "STUCK" >> "$out/$mode.state"; pkill -u tester plasmashell; pkill -u tester kded6; pkill -u tester kwin; true
S
chmod 755 /tmp/session.sh
check(){ local s="$out/$1.state"; cat "$s"; grep -q ALIVE "$s" && grep -qE 'windows: [1-9]' "$s" && ok "$2" || { no "$2"; tail -25 "$out/$1.log"; }; grep -q NOSANDBOX "$s" && no "$1 ran without its sandbox"; grep -q STUCK "$s" && no "$1 did not close"; true; }
su - tester -c "cd ~; xvfb-run -a -s '-screen 0 1400x900x24' dbus-run-session -- bash /tmp/session.sh x11 '$out' appy-music"
check x11 "runs on X11"; cat "$out/x11.window"
command -v plasmashell > /dev/null && { cat "$out/x11.tray"; grep -q 'StatusNotifierItem' "$out/x11.tray" && ok "tray icon is in Plasma" || no "tray icon"; }
grep -q 'appy-music' "$out/x11.window" && ok "window belongs to its menu entry" || no "window class"
if command -v kwin_wayland > /dev/null; then
  su - tester -c "dbus-run-session -- bash /tmp/session.sh wayland '$out' appy-music --ozone-platform=wayland"
  if grep -q NOKWIN "$out/wayland.state"; then echo "SKIP  KWin would not start here"; tail -5 "$out/kwin-wayland.log"; else check wayland "runs on Wayland under KWin"; fi
else echo "SKIP  no kwin_wayland on this system"; fi
if [ -n "$image" ]; then
  mkdir -p "$out/appimage"; chmod 777 "$out/appimage"
  cp "$image" /tmp/appy.AppImage; chmod 755 /tmp/appy.AppImage
  su - tester -c "cd ~; xvfb-run -a -s '-screen 0 1400x900x24' dbus-run-session -- bash /tmp/session.sh x11 '$out/appimage' /tmp/appy.AppImage" 2>/dev/null || true
  mv "$out/appimage/x11.state" "$out/appimage.state" 2>/dev/null; cp "$out/appimage/x11.log" "$out/appimage.log" 2>/dev/null; cat "$out/appimage.state"; grep -q ALIVE "$out/appimage.state" && ok "AppImage runs" || { no "AppImage"; tail -15 "$out/appimage.log"; }
fi
apt-get remove -y -qq appy-music > /dev/null 2>&1; [ ! -e "$app" ] && [ ! -e "$entry" ] && ok "removes cleanly" || no "left something behind"
[ $fail = 0 ] && echo "ALL PASSED" || echo "SOMETHING FAILED"; exit $fail
