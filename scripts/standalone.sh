# SPDX-License-Identifier: GPL-3.0-or-later
# Shared standalone app identity for scripts: app/standalone.properties is the only place
# the applicationId is configured. Internal Java namespace remains dev.idroid.panel.
_repo_dir="$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)"
_conf="${STANDALONE_CONF:-$_repo_dir/app/standalone.properties}"
_conf_get() { [ -f "$_conf" ] && sed -n "s/^$1=//p" "$_conf" | head -1; }
PROJECT_NAME="$(_conf_get PROJECT_NAME)"
[ -n "$PROJECT_NAME" ] || PROJECT_NAME="F18droid"
APPLICATION_ID="$(_conf_get APPLICATION_ID)"
APP_NAME="$(_conf_get APP_NAME)"
[ -n "$APP_NAME" ] || APP_NAME="$PROJECT_NAME"
[ -n "$APPLICATION_ID" ] || APPLICATION_ID="org.f18droid.panel"
IDROID_PKG="${IDROID_PKG:-$APPLICATION_ID}"
