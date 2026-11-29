#!/bin/bash
# One game, started once and told what to do (integration.DevRemote).
#   game.sh start [extra gradle args]   starts it in the test world and waits until it is in the world
#   game.sh run <name> <<'X' ... X      runs the instructions on standard input, waits for them, prints what the game logged
#   game.sh stop                        closes it
S="${AETHERIS_DEV_LOGS:-/tmp}"
R=/e/Repos/WorldRender
L="$S/game.log"
D="$R/run-lead/aetheris-dev"
case "$1" in
start)
  shift
  mkdir -p "$D"; rm -f "$D"/*.txt "$D"/*.done "$L"
  cd "$R"
  (./gradlew runClientWorld "-Pworld=Water Test" -PdevGameDir=run-lead -PdevMark=gradle-launcher-lead -PdevPrefix=lead -PdevRemote "$@" > "$L" 2>&1 &)
  n=0
  until grep -q "Aetheris is on\|BUILD FAILED\|Mod loading has failed\|could not start" "$L" 2>/dev/null || [ $n -ge 30 ]; do sleep 5; n=$((n+1)); done
  grep -q "Aetheris is on" "$L" && { sleep 8; echo "game is up"; } || { echo "game did NOT come up"; grep -n "BUILD FAILED\|Mod loading has failed\|could not start\|unused register" "$L" | head -3; }
  ;;
run)
  name="$2"; f="$D/$(date +%s%N)-$name.txt"
  from=$(wc -l < "$L")
  cat > "$f.tmp"; mv "$f.tmp" "$f"
  n=0
  until [ -e "$f.done" ] || [ $n -ge 600 ]; do sleep 0.5; n=$((n+1)); done
  [ -e "$f.done" ] || echo "script did not finish"
  tail -n +$((from+1)) "$L" | grep "Aetheris/\]" | grep -v "state scope\|Dev remote: running\|Dev remote: finished" | sed 's/^.*Aetheris\/\]: //' | cut -c1-330
  ;;
stop)
  f="$D/$(date +%s%N)-quit.txt"; echo quit > "$f.tmp"; mv "$f.tmp" "$f"; sleep 6
  powershell.exe -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { \$_.CommandLine -match 'wrmark=gradle-launcher-lead' } | ForEach-Object { Stop-Process -Id \$_.ProcessId -Force }" 2>/dev/null
  echo stopped
  ;;
esac
