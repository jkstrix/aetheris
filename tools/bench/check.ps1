# The batch check (docs/engineering-work-list.md, "Batches"): one game at native 3840x2160 in a fresh copy of the test
# world (run/saves/RT Test, copied once to run/bench-pristine/Check World and never written to), visiting fixed places; at each it waits for far terrain to settle, then takes the whole-frame report, a still
# and three timed runs. Run it before a batch and after, then compare the two with check-compare.py.
#
#   powershell -File tools/bench/check.ps1 -Label batch1-before [-Places street-night,street-noon] [-Validation]
#     [-Props aetheris.tlasRefit=false,aetheris.farTopLevel=false] [-Steady]
#   python tools/bench/check-compare.py batch1-before batch1-after
#   python -P tools/bench/steady-compare.py batch14-before batch14-after
#
# Results: run/check-results/<label>/ holds report.txt (every report line, by place), bench.txt (the timed runs) and
# one PNG still a place. -Validation starts the game under Khronos's validation layer (-PvkValidation) and saves the
# layer's messages as validation.txt; its timings are not to be compared with a run without it.
#
# Places in motion (batch 14): street-night-turn and lake-fly are the street at night and the lake, their still taken
# standing as the place's own is, and then the camera turned (the dev remote's turn 30) or flown (fly 6) through each
# timed run and through the report, put back where it started before each run so that every run sees the same. Not in
# the default set; name them with -Places.
#
# A hot air balloon (2026-12-04, the owner): balloon and balloon-flying, named together and in that order, build one over
# the lake (tools/bench/balloon.py) and make it a Sable ship; balloon's still is of it just built, on its platform while the
# burner fills it, balloon-flying's forty seconds later, flying, the camera looking up after it, and its timed runs with
# the ship moving. For Aeronautics' hot-air overlay, levitite on a ship (with -LaunchProps aetheris.levititeLook=true) and
# a ship flying (work list R-10.3). Not in the default set.
#
# -Steady (batch 14): at each place, after its still, sixteen more taken standing (<place>-steady-0 to 15, -SteadyGap
# seconds apart), then the camera turned for two seconds and stopped, a still every frame from the stop
# (<place>-settle-0 to 47) and one once it has settled (<place>-settled). steady-compare.py reports from them how much
# the picture flickers standing still and how many frames it takes to settle after a turn.
param(
	[Parameter(Mandatory = $true)][string]$Label,
	[string[]]$Places = @('street-night', 'street-night-west', 'street-noon', 'high-noon', 'lake', 'hills'),
	[int]$Frames = 600,
	[int]$Repeats = 3,
	[switch]$Validation,
	# system properties read when the tracer is made (name=value, e.g. aetheris.tlasRefit=false): set after the start,
	# then ray tracing switched off and on so the tracer is made again with them
	[string[]]$Props = @(),
	# settings for the whole run (name=value, as in the config file, e.g. tracedFarTerrain=false), set after the common ones
	[string[]]$Sets = @(),
	# system properties given when the game starts (name=value), for switches read only once
	[string[]]$LaunchProps = @(),
	# the steadiness stills at each place (see above), and the seconds between the sixteen taken standing
	[switch]$Steady,
	[double]$SteadyGap = 0.1
)
$LaunchProps = @($LaunchProps | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$Sets = @($Sets | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$Props = @($Props | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$ErrorActionPreference = 'Stop'
$Places = @($Places | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$Root = Resolve-Path "$PSScriptRoot\..\.."
$Run = "$Root\run"
$Dev = "$Run\aetheris-dev"
$Out = "$Run\check-results\$Label"
$Mark = 'gradle-launcher-check'
$World = 'Check World'

# every place starts from the same settings, whatever the config file says: native size, no DLSS, no frame generation,
# every traced feature at its default (on)
$Common = @'
gui off
cmd gamemode spectator
cmd gamerule doDaylightCycle false
cmd gamerule doWeatherCycle false
cmd gamerule doMobSpawning false
cmd weather clear
set showOverlay false
set dlss false
set frameGeneration false
set renderScale 100
set temporalUpscaler false
set jitter true
set motionBlur false
set autoExposure false
view 12
prop aetheris.devClock 6000
'@
# (prop aetheris.devClock holds the clock water, clouds and flicker are timed by, so the stills of two runs can be compared;
# a build from before it leaves the clock running, and its stills differ by the clouds' drift)
# the balloon's lines (tools/bench/balloon.py), made only when it is asked for: its basket's floor 35 blocks north of the
# camera over the lake
$Balloon = if ($Places -contains 'balloon') { (& python -I "$PSScriptRootalloon.py" -100 132 605) -join "`n" } else { '' }
# the street of lights (about -175..-45, 230, 520, running east; 150 lamps, 63 traced, gold, water, stained glass):
# from its west end looking east, from its east end looking west, the same by day, and from high over it; then the lake
# beside it and the hills west of it
$Definitions = [ordered]@{
	'street-night'      = "cmd time set 18000`ncmd tp @s -180.5 231.5 520.5 -90 10"
	'street-night-west' = "cmd time set 18000`ncmd tp @s -40.5 231.5 520.5 90 10"
	'street-noon'       = "cmd time set 6000`ncmd tp @s -180.5 231.5 520.5 -90 10"
	'high-noon'         = "cmd time set 6000`ncmd tp @s -180.5 300 520.5 -90 25"
	# the lake beside the street, from above it at noon: water, its far side's hills, clouds
	'lake'              = "cmd time set 6000`ncmd tp @s -100.5 120 640.5 180 30"
	# hills behind hills west of the street at noon: terrain layered in depth, for overdraw and draw order
	'hills'             = "cmd time set 6000`ncmd tp @s -260.5 110 520.5 -90 15"
	# the same hills at dusk, the sun low behind the camera's left: haze, cloud shadows and far shadows at their longest
	'hills-dusk'        = "cmd time set 12600`ncmd tp @s -260.5 110 520.5 -90 15"
	# a dense dark forest, at noon (2026-12-03, the forest reading for opacity micromaps): from above, and on its floor
	'forest-above'      = "cmd time set 6000`ncmd tp @s -552.5 110 -40.5 90 35"
	'forest-floor'      = "cmd time set 6000`ncmd tp @s -867.5 70 -599.5 90 5"
	# a stone floor in the air under a roof of ice (west half) beside one of light blue stained glass (east half), seen
	# from under the roofs at noon: the light the rays let through each (the owner: lights should not pass ice easily)
	# not in the default set: DLSS Ray Reconstruction switched on and off twice in the street at night, with DLSS on at 67%
	# (DLSS's feature and ray reconstruction's made in turn), the still taken with it on
	'rr-toggles'        = "cmd time set 18000`ncmd tp @s -180.5 231.5 520.5 -90 10`nset dlss true`nset renderScale 67`nwait 8`nset rayReconstruction true`nwait 8`nset rayReconstruction false`nwait 5`nset rayReconstruction true`nwait 8`nset rayReconstruction false`nwait 5`nset rayReconstruction true`nwait 10"
	'ice-noon'          = "cmd time set 6000`ncmd fill -320 240 380 -300 240 400 minecraft:smooth_stone`ncmd fill -319 245 381 -311 245 399 minecraft:ice`ncmd fill -309 245 381 -301 245 399 minecraft:light_blue_stained_glass`ncmd tp @s -310.5 243 372.5 0 25`nwait 40"
	# not in the default set: the lifetimes batch 4 changed, worked through in the street, for a run under -Validation
	# (traced shadows off and on, DLSS with frame generation on and off, presenting off and on, twenty window sizes, the
	# engine off and on twice), then the devices' objects and memory (vkmem) before its report
	# the street at night and the lake in motion (see above; $Motion has where each starts and what moves it)
	'street-night-turn' = 'motion'
	'lake-fly'          = 'motion'
	# a hot air balloon over the lake (see above): built and made a ship, then flying
	'balloon'           = "cmd time set 6000`ncmd tp @s -100.5 140 640.5 180 0`n$Balloon"
	'balloon-flying'    = "cmd tp @s -100.5 140 640.5 180 -25`nwait 40"
	'toggles'           ="cmd time set 18000`ncmd tp @s -180.5 231.5 520.5 -90 10`nwait 5`nset tracedShadows false`nwait 3`nset tracedShadows true`nwait 5`nset dlss true`nset renderScale 67`nwait 8`nset frameGeneration true`nwait 8`nset frameGeneration false`nwait 3`nset dlss false`nset renderScale 100`nwait 3`nset presentThroughVulkan false`nwait 3`nset presentThroughVulkan true`nwait 3`n" + ((1..10 | ForEach-Object { "window 1600 900`nwait 1`nwindow 1920 1080`nwait 1" }) -join "`n") + "`nwindow 3840 2160`nwait 3`nengine off`nwait 3`nengine on`nwait 10`nengine off`nwait 3`nengine on`nwait 10`nvkmem"
}

# the places in motion: the place each starts from, and the dev remote's lines that start and stop the motion
$Motion = @{
	'street-night-turn' = @{ Base = 'street-night'; Start = 'turn 30'; Stop = 'turn 0' }
	'lake-fly'          = @{ Base = 'lake'; Start = 'fly 6'; Stop = 'fly 0' }
}

# The steadiness stills at a place (-Steady): sixteen standing, then a turn, its stop and the frames after it, and the
# picture settled. (The dev remote runs one line a frame, so the stills after the stop are of consecutive frames.)
function Steady-Lines([string]$Place) {
	$gap = $SteadyGap.ToString([cultureinfo]::InvariantCulture)
	$standing = (0..15 | ForEach-Object { "shot $Place-steady-$_`nwait $gap" }) -join "`n"
	$settling = (0..47 | ForEach-Object { "shot $Place-settle-$_" }) -join "`n"
	"$standing`nturn 30`nwait 2`nturn 0`n$settling`nwait 4`nshot $Place-settled"
}

function Game-Process {
	Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -match "wrmark=$Mark" -and $_.CommandLine -notmatch 'GradleWorkerMain|GradleDaemon' } | Select-Object -First 1
}

function Stop-Game {
	if (-not (Game-Process)) { return }
	Set-Content "$Dev\$([DateTime]::Now.Ticks)-quit.txt" 'quit'
	for ($i = 0; $i -lt 60 -and (Game-Process); $i++) { Start-Sleep 1 }
	$p = Game-Process
	if ($p) { Stop-Process -Id $p.ProcessId -Force }
}

function Run-Script([string]$Name, [string]$Text) {
	$file = "$Dev\$([DateTime]::Now.Ticks)-$Name.txt"
	Set-Content "$file.tmp" $Text
	Move-Item "$file.tmp" $file
	for ($i = 0; $i -lt 36000 -and -not (Test-Path "$file.done"); $i++) {
		if (-not (Game-Process)) { throw "the game closed during $Name" }
		Start-Sleep -Milliseconds 100
	}
	if (-not (Test-Path "$file.done")) { throw "script $Name did not finish" }
}

$unknown = @($Places | Where-Object { -not $Definitions.Contains($_) })
if ($unknown) { throw "no such place: $($unknown -join ', ')" }
if (-not (Test-Path "$Run\bench-pristine\$World")) {
	Write-Host "making $World from run/saves/RT Test (once)"
	robocopy "$Run\saves\RT Test" "$Run\bench-pristine\$World" /MIR /XF session.lock /NFL /NDL /NJH /NJS /NP | Out-Null
	if ($LASTEXITCODE -ge 8) { throw "could not copy RT Test" }
}
if (Game-Process) { throw 'a check game is already running' }
New-Item -ItemType Directory -Force $Dev, $Out | Out-Null
Remove-Item "$Out\*" -Force -ErrorAction SilentlyContinue
$backup = "$Out\..\backup"
New-Item -ItemType Directory -Force $backup | Out-Null
Copy-Item "$Run\options.txt" $backup -Force
Copy-Item "$Run\config\aetheris-client.toml" $backup -Force
$log = "$Out\game.log"
$commit = (git -C $Root rev-parse --short HEAD) + $(if (git -C $Root status --porcelain --untracked-files=no) { '+dirty' } else { '' })
Set-Content "$Out\commit.txt" $commit
try {
	robocopy "$Run\bench-pristine\$World" "$Run\saves\$World" /MIR /NFL /NDL /NJH /NJS /NP | Out-Null
	if ($LASTEXITCODE -ge 8) { throw "could not copy $World" }
	Remove-Item "$Dev\*" -Force -ErrorAction SilentlyContinue
	Remove-Item "$Run\screenshots\check-*.png" -Force -ErrorAction SilentlyContinue
	$gradleArgs = @('runClientWorld', "`"-Pworld=$World`"", '-PdevRemote', '-PdevPrefix=check', "-PdevMark=$Mark", '-PdevSize=3840x2160', '--console=plain')
	if ($Validation) { $gradleArgs += '-PvkValidation' }
	if ($LaunchProps.Count -gt 0) {
		$gradleArgs += "`"-PdevProps=$($LaunchProps -join ',')`""
		Set-Content "$Out\launch-props.txt" ($LaunchProps -join "`n")
	}
	Write-Host "starting the game ($commit)"
	Start-Process -FilePath "$Root\gradlew.bat" -ArgumentList $gradleArgs -WorkingDirectory $Root -RedirectStandardOutput $log -RedirectStandardError "$log.err" -WindowStyle Hidden | Out-Null
	$up = $false
	for ($i = 0; $i -lt 120 -and -not $up; $i++) {
		Start-Sleep 5
		$text = Get-Content $log -Raw -ErrorAction SilentlyContinue
		if ($text -match 'Aetheris is on') { $up = $true }
		elseif ($text -match 'BUILD FAILED|Mod loading has failed|could not start') { throw "the game did not start: see $log" }
	}
	if (-not $up) { throw "the game did not come up in ten minutes: see $log" }
	Start-Sleep 8
	Run-Script 'common' $Common
	if ($Sets.Count -gt 0) {
		Run-Script 'sets' (($Sets | ForEach-Object { $kv = $_ -split '=', 2; "set $($kv[0]) $($kv[1])" }) -join "`n")
		Set-Content "$Out\sets.txt" ($Sets -join "`n")
	}
	if ($Props.Count -gt 0) {
		$set = ($Props | ForEach-Object { $kv = $_ -split '=', 2; "prop $($kv[0]) $($kv[1])" }) -join "`n"
		Run-Script 'props' "$set`nset tracedShadows false`nwait 3`nset tracedShadows true`nwait 5"
		Set-Content "$Out\props.txt" ($Props -join "`n")
	}
	foreach ($place in $Places) {
		Write-Host "  $place"
		$steadyLines = if ($Steady) { "`n$(Steady-Lines $place)" } else { '' }
		if ($Motion.ContainsKey($place)) {
			# the still standing, at the start; then each run from that start with the motion going, the first with the
			# report taken in motion before it; and back to the start at the end
			$m = $Motion[$place]
			$from = $Definitions[$m.Base]
			$benches = (1..$Repeats | ForEach-Object { "$from`nwait 3`n$($m.Start)`nwait 2`n$(if ($_ -eq 1) { "report $place`n" })bench $place-r$_ $Frames`n$($m.Stop)" }) -join "`n"
			Run-Script $place "$from`nwaitfarsettled 180`nwait 8`nshot $place$steadyLines`n$benches`n$from"
		} else {
			$benches = (1..$Repeats | ForEach-Object { "bench $place-r$_ $Frames" }) -join "`n"
			Run-Script $place "$($Definitions[$place])`nwaitfarsettled 180`nwait 8`nreport $place`nshot $place$steadyLines`n$benches"
		}
	}
} finally {
	Stop-Game
	Copy-Item "$backup\options.txt" "$Run\options.txt" -Force
	Copy-Item "$backup\aetheris-client.toml" "$Run\config\aetheris-client.toml" -Force
}

Get-ChildItem "$Run\screenshots\check-*.png" -ErrorAction SilentlyContinue | ForEach-Object { Copy-Item $_.FullName "$Out\$($_.Name -replace '^check-', '')" }
$lines = Get-Content $log
$lines | Select-String -Pattern 'At the (\S+) picture: (.*)$|^\S.*Aetheris/\]:   (.*)$' | ForEach-Object { $_.Line -replace '^.*Aetheris/\]: ', '' } | Set-Content "$Out\report.txt"
$lines | Select-String -Pattern 'Bench: (bench=.*)$' | ForEach-Object { $_.Matches[0].Groups[1].Value } | Set-Content "$Out\bench.txt"
if ($Validation) {
	# (written even when there is nothing, so that an empty file says the layer found nothing)
	$found = @($lines | Select-String -Pattern 'Vulkan validation:' | ForEach-Object { $_.Line })
	Set-Content "$Out\validation.txt" ($found -join "`n")
	Write-Host "validation messages: $($found.Count) in $Out\validation.txt"
}
Write-Host "done: $Out"
