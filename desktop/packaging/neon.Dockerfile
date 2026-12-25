# KDE neon User Edition, put together the way neon is: Ubuntu 24.04 with KDE's own archive on top.
FROM ubuntu:24.04
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update -qq && apt-get install -y -qq ca-certificates curl gnupg \
 && curl -fsSL https://archive.neon.kde.org/public.key | gpg --dearmor -o /usr/share/keyrings/neon.gpg \
 && echo "deb [signed-by=/usr/share/keyrings/neon.gpg] https://archive.neon.kde.org/user noble main" > /etc/apt/sources.list.d/neon.list \
 && printf 'Package: *\nPin: origin archive.neon.kde.org\nPin-Priority: 700\n' > /etc/apt/preferences.d/neon \
 && apt-get update -qq && apt-get dist-upgrade -y -qq -o Dpkg::Options::=--force-overwrite \
 && apt-get install -y -qq --no-install-recommends -o Dpkg::Options::=--force-overwrite kwin-wayland kwin-x11 breeze-icon-theme xwayland dbus dbus-user-session
