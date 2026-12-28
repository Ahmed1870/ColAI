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

# --- no automatic external exit (Ahmed, 28 Dec 2026) ---
# Every ACTION_VIEW must sit directly under an EXPLICIT-EXTERNAL-OK marker
# documenting Ahmed's own tap (or a resolve-only query). Navigation code
# must classify through LinkPolicy; the old per-service allowlist handoff
# to Chrome must never return.
if python3 - <<'PYEOF2'
import os,sys
bad=0
for root,dirs,files in os.walk('app/src/main'):
    dirs[:]=[d for d in dirs if d!='build']
    for f in files:
        if not f.endswith('.kt'): continue
        path=os.path.join(root,f)
        lines=open(path,encoding='utf-8',errors='replace').read().splitlines()
        for i,l in enumerate(lines):
            stripped=l.strip()
            if stripped.startswith('//') or stripped.startswith('*'): continue
            if 'ACTION_VIEW' in l or 'CustomTabsIntent' in l:
                window='\n'.join(lines[max(0,i-2):i+1])
                if 'EXPLICIT-EXTERNAL-OK' not in window:
                    print(f'{path}:{i+1}: external view without explicit-tap marker: {l.strip()}')
                    bad=1
sys.exit(bad)
PYEOF2
then echo "OK: no automatic external exit"; else echo "::error::CI guard failed: automatic external exit"; fail=1; fi
check "no per-service external handoff" 'shouldOpenInExternalBrowser|Handing off off-service' app/src/main
if grep -q 'LinkPolicy.classify' app/src/main/kotlin/me/gomaaintelligence/browser/feature/webview/WebSessionViewModel.kt; then
  echo "OK: navigation classified by LinkPolicy"
else
  echo "::error::CI guard failed: LinkPolicy not wired into navigation"; fail=1
fi
# --- proxy activation must not deadlock or fail silently ---
if grep -q 'idempotent' app/src/main/assets/extensions/route-guard/background.js; then
  echo "OK: route re-push idempotent ack"
else
  echo "::error::CI guard failed: route-guard idempotent ack missing"; fail=1
fi
if grep -q 'diagnoseAr' app/src/main/kotlin/me/gomaaintelligence/browser/core/engine/RouteController.kt; then
  echo "OK: route diagnosis surfaced in Arabic"
else
  echo "::error::CI guard failed: diagnoseAr missing"; fail=1
fi
if command -v node >/dev/null 2>&1; then
  if node --test scripts/route-guard.test.js >/dev/null 2>&1; then
    echo "OK: route-guard extension tests"
  else
    echo "::error::CI guard failed: route-guard extension tests"; fail=1
  fi
fi

# --- Chrome-like tabs, direct by default (Ahmed, 28 Dec 2026) ---
# Proxy/country must never return to the product face: direct mode is the
# extension default, the country bar renders only behind advanced routing,
# and direct tabs are never navigation-gated.
if grep -q 'let directMode = true' app/src/main/assets/extensions/route-guard/background.js; then
  echo "OK: route guard direct by default"
else
  echo "::error::CI guard failed: route guard must default to direct"; fail=1
fi
if grep -q 'advancedRoutingEnabled' app/src/main/kotlin/me/gomaaintelligence/browser/MainActivity.kt; then
  echo "OK: country bar behind advanced routing"
else
  echo "::error::CI guard failed: country bar not gated by advanced routing"; fail=1
fi
if grep -q 'tabNavigationBlocked' app/src/main/kotlin/me/gomaaintelligence/browser/feature/webview/WebSessionViewModel.kt; then
  echo "OK: direct tabs never navigation-gated"
else
  echo "::error::CI guard failed: direct-tab gate bypass missing"; fail=1
fi
check "no country bar in tab bottom bar" 'CountryPicker|flagEmoji|دولة الخروج' app/src/main/kotlin/me/gomaaintelligence/browser/feature/tabs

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
