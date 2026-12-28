#!/usr/bin/env bash
# CI guard: ads/tracking/shared-container/silent-signing must never return.
set -u
fail=0
check() { # label, pattern, paths...
  local label="$1"; local pattern="$2"; shift 2
  if grep -rInE "$pattern" "$@" --exclude-dir=.git --exclude-dir=build 2>/dev/null | grep -v 'scripts/ci-guard.sh'; then
    echo "::error::CI guard failed: $label"; fail=1
  else
    echo "OK: $label"
  fi
}
check "no ad networks" 'adsterra|effectivecpmnetwork|highperformanceformat|api3\.adsterratools|buymemomo' app/src app/build.gradle.kts gradle
check "no analytics/tracking SDKs" 'firebase|crashlytics|mixpanel|amplitude\.|sentry|google-analytics' app/build.gradle.kts gradle/libs.versions.toml app/src/main
check "no shared container / Share SSO" 'shared_personal_container|SHARED_PERSONAL|isSharedPersonalCookies|Share SSO' app/src
check "no destructive Room migration" 'fallbackToDestructiveMigration' app/src
check "no silent debug signing fallback" 'findByName\("release"\) \?:' app/build.gradle.kts
check "no Arena/ad gate" 'feature\.arena|feature\.ad\.|AdsterraAd|ArenaUnlock' app/src
check "no plaintext PIN storage" 'getSessionPin|getAppLockPin\(\)|getMasterRecoveryKey\(\)' app/src/main
check "no removed shared-container function refs" 'UsingSharedContainer|markSessionUsing|unmarkSession' app/src
# duplicate consecutive annotations (annotation not repeatable compile errors)
if python3 - <<'PYEOF'
import os,re,sys
bad=0
for root,dirs,files in os.walk('app/src'):
    dirs[:]=[d for d in dirs if d!='build']
    for f in files:
        if not f.endswith('.kt'): continue
        p=os.path.join(root,f); prev=None
        for i,l in enumerate(open(p,encoding='utf-8',errors='replace'),1):
            s=l.strip()
            if re.match(r'^@\w+(\(.*\))?$',s):
                if s==prev: print(f'{p}:{i}: duplicate {s}'); bad=1
                prev=s
            elif s!='':
                prev=None
sys.exit(bad)
PYEOF
then echo "OK: no duplicate annotations"; else echo "::error::CI guard failed: duplicate annotations"; fail=1; fi
# permissions allowlist
perms=$(grep -oE 'android\.permission\.[A-Z_]+' app/src/main/AndroidManifest.xml | sort -u)
echo "Permissions:"; echo "$perms"
for p in $perms; do
  case "$p" in
    android.permission.INTERNET|android.permission.ACCESS_NETWORK_STATE|android.permission.CAMERA|android.permission.RECORD_AUDIO|android.permission.MODIFY_AUDIO_SETTINGS|android.permission.READ_MEDIA_IMAGES|android.permission.POST_NOTIFICATIONS|android.permission.CREDENTIAL_MANAGER_SET_ORIGIN) ;;
    *) echo "::error::CI guard failed: unapproved permission $p"; fail=1 ;;
  esac
done
exit $fail
