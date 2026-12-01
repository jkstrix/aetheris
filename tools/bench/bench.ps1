# The benchmark: five scenes, each timed three times over 600 frames by the game itself (integration.DevRemote's
# "bench"), with the game's RAM and video memory sampled from outside while each run is timed.
#
#   powershell -File tools/bench/bench.ps1 -Label baseline [-Scenes empty,typical] [-Frames 600] [-Repeats 3]
#
# Results: run/bench-results/<label>.csv, one row a run, and a table of each scene's median printed at the end.
# The worlds come from run/bench-pristine (python tools/bench/make-worlds.py) and are copied afresh before each pass,
# so every pass starts from the same world; run/options.txt and the client config are put back afterwards.
param(
	[Parameter(Mandatory = $true)][string]$Label,
	[string[]]$Scenes = @('empty', 'typical', 'lights64', 'longdraw', 'stress'),
	[int]$Frames = 600,
	[int]$Repeats = 3,
	# more Gradle arguments for the game, e.g. -GradleArgs '-PdevJfr=E:/flight.jfr'
	[string[]]$GradleArgs = @()
)
$ErrorActionPreference = 'Stop'
# (through -File a list arrives as one string)
$Scenes = @($Scenes | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$Root = Resolve-Path "$PSScriptRoot\..\.."
$Run = "$Root\run"
$Dev = "$Run\aetheris-dev"
$Results = "$Run\bench-results"
$Mark = 'gradle-launcher-bench'
New-Item -ItemType Directory -Force $Dev, $Results | Out-Null

# every scene starts from the same settings, whatever the config file says
$Common = @'
window 2560 1440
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
'@
$Street = 'cmd tp @s -165.5 231 520.5 -90 15'
# 64 lamps in an eight by eight grid in front of the camera at the street, four blocks apart
$Lamps = (0..7 | ForEach-Object { $x = -160 + 4 * $_; 0..7 | ForEach-Object { "cmd setblock $x 233 $(506 + 4 * $_) minecraft:glowstone" } }) -join "`n"
# 512 cows that do not move, on a fixed grid in front of the camera (16 by 16, two blocks apart, in two layers): each
# command summons one beside every cow there is, doubling them
$Cows = (@('cmd summon minecraft:cow -150 235 505 {NoAI:1b}') +
	(@('~2 ~ ~', '~4 ~ ~', '~8 ~ ~', '~16 ~ ~', '~ ~ ~2', '~ ~ ~4', '~ ~ ~8', '~ ~ ~16', '~ ~3 ~') |
		ForEach-Object { "cmd execute as @e[type=minecraft:cow] at @s run summon minecraft:cow $_ {NoAI:1b}" })) -join "`n"
$RescaleEach = ((1..5 | ForEach-Object { "set renderScale 50`nwait 2`nset renderScale 67`nwait 2`nwaitfarsettled 180" }) -join "`n")
$Definitions = [ordered]@{
	empty    = @{ World = 'Bench Empty'; Setup = "view 12`ncmd time set 6000`ncmd tp @s 0.5 100 0.5 0 0`nwaitfarsettled 120" }
	typical  = @{ World = 'Bench World'; Setup = "view 12`ncmd time set 6000`n$Street`nwaitfarsettled 180" }
	lights64 = @{ World = 'Bench World'; Setup = "view 12`ncmd time set 18000`n$Street`n$Lamps`nwaitfarsettled 180" }
	longdraw = @{ World = 'Bench World'; Setup = "view 32`ncmd time set 6000`ncmd tp @s -165.5 300 520.5 -90 5`nwaitfarsettled 300" }
	# not one of the five: the typical scene with DLSS on, run long, for memory that grows while DLSS runs (VK1)
	dlss     = @{ World = 'Bench World'; Setup = "view 12`ncmd time set 6000`n$Street`nset dlss true`nset renderScale 67`nwaitfarsettled 180"; After = "set dlss false`nset renderScale 100" }
	# not one of the five: flying east at 100 blocks a second at a 32-chunk view, from a settled start each run, for the
	# frames that pay for chunks and far terrain streaming in (TR3, TR5, FAR13, FAR14): read 1% low and worst, not the mean
	flight   = @{ World = 'Bench World'; Setup = "view 32`ncmd time set 6000"; Each = "fly 0`ncmd tp @s -165.5 260 520.5 -90 10`nwaitfarsettled 300"; Start = "fly 100"; After = "fly 0" }
	# not one of the five: DLSS on, the render scale changed back and forth five times before each run, for video memory
	# kept by what is made again at each change (VK8)
	rescale  = @{ World = 'Bench World'; Setup = "view 12`ncmd time set 6000`n$Street`nset dlss true`nset renderScale 67`nwaitfarsettled 180"; Each = $RescaleEach; After = "set dlss false`nset renderScale 100" }
	# the same with the engine's own upscaler in DLSS's place, and with DLSS but no ray tracing: which of them keeps it (VK8)
	'rescale-taa' = @{ World = 'Bench World'; Setup = "view 12`ncmd time set 6000`n$Street`nset temporalUpscaler true`nset renderScale 67`nwaitfarsettled 180"; Each = $RescaleEach; After = "set temporalUpscaler false`nset renderScale 100" }
	# with no Vulkan at all (no rays, no DLSS, presenting by OpenGL): whether OpenGL's own resizing keeps memory (VK8)
	'rescale-gl' = @{ World = 'Bench World'; Setup = "view 12`ncmd time set 6000`n$Street`nset tracedShadows false`nset presentThroughVulkan false`nset temporalUpscaler true`nset renderScale 67`nwaitfarsettled 180"; Each = $RescaleEach; After = "set temporalUpscaler false`nset renderScale 100`nset tracedShadows true" }
	'rescale-plain' = @{ World = 'Bench World'; Setup = "view 12`ncmd time set 6000`n$Street`nset tracedShadows false`nset presentThroughVulkan false`nset renderScale 67`nwaitfarsettled 180"; Each = $RescaleEach; After = "set renderScale 100`nset tracedShadows true" }
	'rescale-notrace' = @{ World = 'Bench World'; Setup = "view 12`ncmd time set 6000`n$Street`nset tracedShadows false`nset dlss true`nset renderScale 67`nwaitfarsettled 180"; Each = $RescaleEach; After = "set dlss false`nset renderScale 100`nset tracedShadows true" }
	stress   = @{ World = 'Bench World'; Setup = "view 12`ncmd time set 18000`n$Street`n$Lamps`n$Cows`nset dlss true`nset renderScale 67`nwaitfarsettled 180"; After = "cmd kill @e[type=minecraft:cow]`nset dlss false`nset renderScale 100" }
}

function Sample-VramMb([int]$GamePid) {
	try {
		return [math]::Round(((Get-Counter "\GPU Process Memory(pid_$GamePid)_*)\Dedicated Usage" -ErrorAction Stop).CounterSamples | Measure-Object CookedValue -Sum).Sum / 1MB)
	} catch { return '' }
}

function Poll-FarSettleVram([string]$LogPath, [ref]$Offset, [string]$Scene, [string]$Script, [int]$GamePid, $Events) {
	if (-not $LogPath -or -not (Test-Path $LogPath)) { return }
	$raw = Get-Content $LogPath -Raw -ErrorAction SilentlyContinue
	if (-not $raw -or $raw.Length -le $Offset.Value) { return }
	$chunk = $raw.Substring($Offset.Value)
	$Offset.Value = $raw.Length
	foreach ($m in [regex]::Matches($chunk, 'Far settle: (ok in ([0-9.]+) s|TIMEOUT after ([0-9.]+) s)')) {
		$lineM = [regex]::Match($chunk.Substring([math]::Max(0, $m.Index - 0), [math]::Min(400, $chunk.Length - $m.Index)), 'Far settle:[^\r\n]+')
		$ok = $m.Groups[1].Value.StartsWith('ok')
		$sec = if ($ok) { $m.Groups[2].Value } else { $m.Groups[3].Value }
		Start-Sleep -Milliseconds 80
		[void]$Events.Add([pscustomobject]@{
			label = $Label; scene = $Scene; script = $Script; settled = $(if ($ok) { 1 } else { 0 }); farSettleSec = $sec
			vramMb = (Sample-VramMb $GamePid); note = $(if ($lineM.Success) { $lineM.Value.Trim() } else { '' })
		})
	}
}

function Game-Process {
	Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -match "wrmark=$Mark" -and $_.CommandLine -notmatch 'GradleWorkerMain|GradleDaemon' } | Select-Object -First 1
}

function Stop-Game {
	$p = Game-Process
	if (-not $p) { return }
	Set-Content "$Dev\$([DateTime]::Now.Ticks)-quit.txt" 'quit'
	for ($i = 0; $i -lt 60 -and (Game-Process); $i++) { Start-Sleep 1 }
	$p = Game-Process
	if ($p) { Stop-Process -Id $p.ProcessId -Force }
}

function Start-Game([string]$World, [string]$Log) {
	Remove-Item "$Dev\*" -Force -ErrorAction SilentlyContinue
	$gradleArgs = @('runClientWorld', "`"-Pworld=$World`"", '-PdevRemote', '-PdevPrefix=bench', "-PdevMark=$Mark", '--console=plain') + $GradleArgs
	Start-Process -FilePath "$Root\gradlew.bat" -ArgumentList $gradleArgs -WorkingDirectory $Root -RedirectStandardOutput $Log -RedirectStandardError "$Log.err" -WindowStyle Hidden | Out-Null
	for ($i = 0; $i -lt 120; $i++) {
		Start-Sleep 5
		$text = Get-Content $Log -Raw -ErrorAction SilentlyContinue
		if ($text -match 'Aetheris is on') { Start-Sleep 8; return }
		if ($text -match 'BUILD FAILED|Mod loading has failed|could not start') { throw "the game did not start: see $Log" }
	}
	throw "the game did not come up in ten minutes: see $Log"
}

# one script run by the game; RAM and video memory sampled once as each bench ends, not while it is timed (asking
# Windows for a process's video memory makes frames stutter)
function Run-Script([string]$Name, [string]$Text, [int]$GamePid, [string]$LogPath, [string]$Scene, $VramEvents) {
	$file = "$Dev\$([DateTime]::Now.Ticks)-$Name.txt"
	Set-Content "$file.tmp" $Text
	Move-Item "$file.tmp" $file
	$samples = @()
	$timing = $null
	$logOffset = 0
	for ($i = 0; $i -lt 18000 -and -not (Test-Path "$file.done"); $i++) {
		Poll-FarSettleVram $LogPath ([ref]$logOffset) $Scene $Name $GamePid $VramEvents
		$active = Get-Content "$Dev\bench-active" -ErrorAction SilentlyContinue | Select-Object -First 1
		if ($active) {
			$timing = $active
		} elseif ($timing) {
			$proc = Get-Process -Id $GamePid -ErrorAction SilentlyContinue
			$vram = 0
			try {
				$vram = ((Get-Counter "\GPU Process Memory(pid_$($GamePid)_*)\Dedicated Usage" -ErrorAction Stop).CounterSamples | Measure-Object CookedValue -Sum).Sum
			} catch {}
			if ($proc) { $samples += [pscustomobject]@{ bench = $timing; ram = $proc.PrivateMemorySize64; vram = $vram } }
			$timing = $null
		}
		Start-Sleep -Milliseconds 50
	}
	if (-not (Test-Path "$file.done")) { throw "script $Name did not finish" }
	return $samples
}

function Restore {
	foreach ($w in 'Bench World', 'Bench Empty') {
		robocopy "$Run\bench-pristine\$w" "$Run\saves\$w" /MIR /NFL /NDL /NJH /NJS /NP | Out-Null
		if ($LASTEXITCODE -ge 8) { throw "could not copy $w" }
	}
}

$unknown = @($Scenes | Where-Object { -not $Definitions.Contains($_) })
if ($unknown) { throw "no such scene: $($unknown -join ', ')" }
if (-not (Test-Path "$Run\bench-pristine\Bench World")) { throw 'run python tools/bench/make-worlds.py first' }
if (Game-Process) { throw 'a benchmark game is already running' }
$backup = "$Results\backup"
New-Item -ItemType Directory -Force $backup | Out-Null
Copy-Item "$Run\options.txt" $backup -Force
Copy-Item "$Run\config\aetheris-client.toml" $backup -Force

$rows = @()
$vramSettles = [System.Collections.Generic.List[object]]::new()
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$commit = (git -C $Root rev-parse --short HEAD) + $(if (git -C $Root status --porcelain --untracked-files=no) { '+dirty' } else { '' })
try {
	Restore
	$worlds = $Scenes | ForEach-Object { $Definitions[$_].World } | Select-Object -Unique
	foreach ($world in $worlds) {
		$log = "$Results\$Label-$stamp-$($world -replace ' ', '_').log"
		Write-Host "starting the game in $world"
		Start-Game $world $log
		$game = Game-Process
		if (-not $game) { throw 'the game process was not found' }
		Run-Script 'common' $Common $game.ProcessId $log '' $vramSettles | Out-Null
		foreach ($scene in ($Scenes | Where-Object { $Definitions[$_].World -eq $world })) {
			$d = $Definitions[$scene]
			Write-Host "  $scene"
			Run-Script "$scene-setup" $d.Setup $game.ProcessId $log $scene $vramSettles | Out-Null
			$benches = (1..$Repeats | ForEach-Object {
				if ($d.Each) { "$($d.Each)`nwaitfarsettled 180" }
				'waitfarsettled 180'
				# (Start: what is to be going on while the run is timed, begun only once everything has settled)
				if ($d.Start) { $d.Start }
				"bench $scene-r$_ $Frames"
				'wait 3'
			}) -join "`n"
			$samples = Run-Script "$scene-bench" $benches $game.ProcessId $log $scene $vramSettles
			if ($d.After) { Run-Script "$scene-after" $d.After $game.ProcessId $log $scene $vramSettles | Out-Null }
			$lines = Select-String -Path $log -Pattern "Bench: (bench=$scene-r\d+ .*)$" | ForEach-Object { $_.Matches[0].Groups[1].Value }
			foreach ($line in $lines) {
				$row = [ordered]@{ label = $Label; commit = $commit; scene = $scene }
				foreach ($pair in $line -split ' ') { $k, $v = $pair -split '=', 2; $row[$k] = $v }
				$own = $samples | Where-Object bench -eq $row.bench
				$row.ramMb = if ($own) { [math]::Round((($own | Measure-Object ram -Average).Average) / 1MB) } else { '' }
				$row.vramMb = if ($own) { [math]::Round((($own | Measure-Object vram -Average).Average) / 1MB) } else { '' }
				$rows += [pscustomobject]$row
			}
		}
		Stop-Game
	}
} finally {
	Stop-Game
	Copy-Item "$backup\options.txt" "$Run\options.txt" -Force
	Copy-Item "$backup\aetheris-client.toml" "$Run\config\aetheris-client.toml" -Force
}

$csv = "$Results\$Label.csv"
$rows | Export-Csv -NoTypeInformation -Path $csv
Write-Host "wrote $csv"
$vramCsv = "$Results\$Label-vram-settle.csv"
if ($vramSettles.Count -gt 0) {
	$vramSettles | Export-Csv -NoTypeInformation -Path $vramCsv
	Write-Host "wrote $vramCsv ($($vramSettles.Count) settle samples)"
}
function Median($values) {
	$s = @($values | Where-Object { $_ -ne '' -and $_ -ne 'NaN' } | ForEach-Object { [double]$_ } | Sort-Object)
	if ($s.Count -eq 0) { return '' }
	$s[[int][math]::Floor(($s.Count - 1) / 2)]
}
$rows | Group-Object scene | ForEach-Object {
	$g = $_.Group
	[pscustomobject]@{
		scene = $_.Name; runs = $g.Count
		avgFps = Median $g.avgFps; low1Fps = Median $g.low1Fps; p99Ms = Median $g.p99Ms; worstMs = Median $g.worstMs
		cpuMs = Median $g.cpuMs; gpuMs = Median $g.gpuMs; vramMb = Median $g.vramMb; ramMb = Median $g.ramMb
	}
} | Format-Table -AutoSize
