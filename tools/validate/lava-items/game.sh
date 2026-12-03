#!/bin/bash
# One game for the lava-fall and item-light validation (docs/analysis/2026-12-03-lava-falls-and-item-lights.md), told
# what to do through the dev remote (integration.DevRemote), in a game folder of its own, from a chosen build.
#   game.sh start <build root> <label> [name=value,...]   restores the scene world, starts the game at 3840x2160 with those
#                                                         system properties, waits until it is in the world
#   game.sh run <script file>                             runs a script, waits for it, prints what the game logged
#   game.sh stop                                          closes it and copies its stills to results/<label>
# GAME (default E:/Repos/aetheris-run-lava) is the game folder; its saves/Lava Test is restored from "Lava Test pristine"
# when that exists (made once by build.txt and copied by hand).
G="${GAME:-E:/Repos/aetheris-run-lava}"
D="$G/aetheris-dev"
L="$G/game.log"
MARK=gradle-launcher-lava
running() { powershell.exe -NoProfile -Command "@(Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { \$_.CommandLine -match 'wrmark=$MARK' -and \$_.CommandLine -notmatch 'GradleWorkerMain|GradleDaemon' }).Count" | tr -d '\r'; }
case "$1" in
start)
  root="$2"; label="$3"; props="$4"
  others=$(powershell.exe -NoProfile -Command "@(Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { \$_.CommandLine -match 'forgeclientdev|wrmark=|bootstraplauncher' -and \$_.CommandLine -notmatch 'GradleWorkerMain|GradleDaemon' }).Count" | tr -d '\r')
  [ "$others" != "0" ] && { echo "another game is running: not starting"; exit 1; }
  if [ -d "$G/saves/Lava Test pristine" ]; then
    powershell.exe -NoProfile -Command "robocopy '$G/saves/Lava Test pristine' '$G/saves/Lava Test' /MIR /NFL /NDL /NJH /NJS /NP | Out-Null"
  fi
  mkdir -p "$D" "$G/results/$label"; rm -f "$D"/* "$G"/screenshots/lava-*.png "$L"
  echo "$label" > "$G/label.txt"
  echo "$(git -C "$root" rev-parse --short HEAD) $props" > "$G/results/$label/build.txt"
  args=(runClientWorld "-Pworld=Lava Test" -PdevRemote -PdevPrefix=lava "-PdevMark=$MARK" -PdevSize=3840x2160 "-PdevGameDir=$G" --console=plain)
  [ -n "$props" ] && args+=("-PdevProps=$props")
  (cd "$root" && ./gradlew "${args[@]}" > "$L" 2>&1 &)
  # (up when the dev remote, which runs only in a world, answers)
  n=0; ping="$D/0-ping.txt"
  until [ -e "$ping.done" ] || grep -q "BUILD FAILED\|Mod loading has failed\|could not start" "$L" 2>/dev/null || [ $n -ge 120 ]; do
    [ -e "$ping" ] || echo "wait 1" > "$ping"; sleep 5; n=$((n+1)); done
  [ -e "$ping.done" ] && { sleep 10; echo "game is up"; } || { echo "game did NOT come up"; grep -n "BUILD FAILED\|Mod loading has failed\|could not start" "$L" | head -3; exit 1; }
  ;;
run)
  name=$(basename "$2" .txt); f="$D/$(date +%s%N)-$name.txt"
  from=$(wc -l < "$L")
  cp "$2" "$f.tmp"; mv "$f.tmp" "$f"
  n=0
  until [ -e "$f.done" ] || [ $n -ge 7200 ]; do sleep 0.5; n=$((n+1)); [ $((n % 120)) -eq 0 ] && [ "$(running)" = "0" ] && { echo "the game closed"; exit 1; }; done
  [ -e "$f.done" ] || echo "script did not finish"
  tail -n +$((from+1)) "$L" | grep "Aetheris/\]" | grep -v "state scope\|Dev remote: running\|Dev remote: finished" | sed 's/^.*Aetheris\/\]: //' | tee -a "$G/results/$(cat "$G/label.txt")/log.txt" | cut -c1-400
  ;;
stop)
  label=$(cat "$G/label.txt")
  f="$D/$(date +%s%N)-quit.txt"; echo quit > "$f.tmp"; mv "$f.tmp" "$f"
  n=0; until [ "$(running)" = "0" ] || [ $n -ge 60 ]; do sleep 1; n=$((n+1)); done
  powershell.exe -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { \$_.CommandLine -match 'wrmark=$MARK' } | ForEach-Object { Stop-Process -Id \$_.ProcessId -Force }" 2>/dev/null
  cp "$G"/screenshots/lava-*.png "$G/results/$label/" 2>/dev/null
  echo "stopped; stills in $G/results/$label"
  ;;
esac
