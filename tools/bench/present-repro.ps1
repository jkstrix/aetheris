# Reproduces the owner's frozen picture after the engine is switched off and on (presenting through Vulkan: the screen
# keeps OpenGL's last picture, the game running underneath, until switching away and back), and tries the ways of
# nudging Windows to show the presenting window (-Daetheris.presentNudge, PresentWindow.nudge).
#
#   powershell -File tools/bench/present-repro.ps1 [-Modes none,parentframe,childcycle,redraw,dwmflush] [-Repeats 2]
#   python tools/bench/present-repro.py
#
# For each mode and repeat: the camera looks one way, the engine goes off and on, the camera turns to look straight up,
# and then the real screen is captured (what Windows shows, not the game's own screenshot) beside the game's screenshot.
# A screen that still shows the first view froze. Results: run/check-results/present-repro/.
param(
	[string[]]$Modes = @('none', 'parentframe', 'childcycle', 'redraw', 'dwmflush'),
	[int]$Repeats = 2
)
$ErrorActionPreference = 'Stop'
$Modes = @($Modes | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$Root = Resolve-Path "$PSScriptRoot\..\.."
$Run = "$Root\run"
$Dev = "$Run\aetheris-dev"
$Out = "$Run\check-results\present-repro"
$Mark = 'gradle-launcher-repro'
$World = 'Check World'

Add-Type -AssemblyName System.Windows.Forms, System.Drawing
Add-Type -Namespace Native -Name Dpi -MemberDefinition '[DllImport("user32.dll")] public static extern bool SetProcessDPIAware();'
[void][Native.Dpi]::SetProcessDPIAware()

function Game-Process {
	Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -match "wrmark=$Mark" -and $_.CommandLine -notmatch 'GradleWorkerMain|GradleDaemon' } | Select-Object -First 1
}

function Run-Script([string]$Name, [string]$Text) {
	$file = "$Dev\$([DateTime]::Now.Ticks)-$Name.txt"
	Set-Content "$file.tmp" $Text
	Move-Item "$file.tmp" $file
	for ($i = 0; $i -lt 6000 -and -not (Test-Path "$file.done"); $i++) {
		if (-not (Game-Process)) { throw "the game closed during $Name" }
		Start-Sleep -Milliseconds 100
	}
	if (-not (Test-Path "$file.done")) { throw "script $Name did not finish" }
}

function Capture-Screen([string]$Path) {
	$bounds = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
	$bitmap = New-Object System.Drawing.Bitmap $bounds.Width, $bounds.Height
	$graphics = [System.Drawing.Graphics]::FromImage($bitmap)
	$graphics.CopyFromScreen($bounds.Location, [System.Drawing.Point]::Empty, $bounds.Size)
	$bitmap.Save($Path, [System.Drawing.Imaging.ImageFormat]::Png)
	$graphics.Dispose()
	$bitmap.Dispose()
}

if (Game-Process) { throw 'a repro game is already running' }
if (-not (Test-Path "$Run\bench-pristine\$World")) { throw "no ${World}: run check.ps1 once first" }
New-Item -ItemType Directory -Force $Dev, $Out | Out-Null
Remove-Item "$Out\*" -Force -ErrorAction SilentlyContinue
$backup = "$Run\bench-results\backup"
New-Item -ItemType Directory -Force $backup | Out-Null
Copy-Item "$Run\options.txt" "$backup\options.txt" -Force
Copy-Item "$Run\config\aetheris-client.toml" "$backup\aetheris-client.toml" -Force
$log = "$Out\game.log"
try {
	robocopy "$Run\bench-pristine\$World" "$Run\saves\$World" /MIR /NFL /NDL /NJH /NJS /NP | Out-Null
	Remove-Item "$Dev\*" -Force -ErrorAction SilentlyContinue
	Remove-Item "$Run\screenshots\repro-*.png" -Force -ErrorAction SilentlyContinue
	$gradleArgs = @('runClientWorld', "`"-Pworld=$World`"", '-PdevRemote', '-PdevPrefix=repro', "-PdevMark=$Mark", '-PdevSize=3840x2160', '--console=plain')
	Write-Host 'starting the game'
	Start-Process -FilePath "$Root\gradlew.bat" -ArgumentList $gradleArgs -WorkingDirectory $Root -RedirectStandardOutput $log -RedirectStandardError "$log.err" -WindowStyle Hidden | Out-Null
	$up = $false
	for ($i = 0; $i -lt 120 -and -not $up; $i++) {
		Start-Sleep 5
		$text = Get-Content $log -Raw -ErrorAction SilentlyContinue
		if ($text -match 'Aetheris is on') { $up = $true }
		elseif ($text -match 'BUILD FAILED|Mod loading has failed|could not start') { throw "the game did not start: see $log" }
	}
	if (-not $up) { throw "the game did not come up: see $log" }
	Start-Sleep 8
	Run-Script 'common' "gui off`ncmd gamemode spectator`ncmd gamerule doDaylightCycle false`ncmd weather clear`ncmd time set 6000`nset presentThroughVulkan true`nview 16`nprop aetheris.devClock 6000`ncmd tp @s -180.5 231.5 520.5 -90 10`nwait 10"
	# the first view, as Windows shows it while Vulkan presents normally
	Capture-Screen "$Out\first-view-screen.png"
	foreach ($mode in $Modes) {
		for ($r = 1; $r -le $Repeats; $r++) {
			$name = "$mode-$r"
			Write-Host "  $name"
			Run-Script "$name-a" "prop aetheris.presentNudge $mode`ncmd tp @s -180.5 231.5 520.5 -90 10`nwait 2`nengine off`nwait 3`nengine on`nwait 3`ncmd tp @s -180.5 231.5 520.5 -90 -85`nwait 3"
			Capture-Screen "$Out\$name-screen.png"
			Run-Script "$name-b" "shot $name"
		}
	}
	Run-Script 'quit' 'quit'
	for ($i = 0; $i -lt 60 -and (Game-Process); $i++) { Start-Sleep 1 }
} finally {
	$p = Game-Process
	if ($p) { Stop-Process -Id $p.ProcessId -Force }
	Copy-Item "$backup\options.txt" "$Run\options.txt" -Force
	Copy-Item "$backup\aetheris-client.toml" "$Run\config\aetheris-client.toml" -Force
}
Get-ChildItem "$Run\screenshots\repro-*.png" -ErrorAction SilentlyContinue | ForEach-Object { Copy-Item $_.FullName "$Out\$($_.Name -replace '^repro-', '')" }
Write-Host "done: $Out"
