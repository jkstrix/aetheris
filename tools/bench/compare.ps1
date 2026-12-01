# Two benchmark results side by side: each scene's median before and after, the change, and how far apart the runs on
# each side were (the spread, max - min over the median), which is the noise the change has to stand out of.
#
#   powershell -File tools/bench/compare.ps1 -Before baseline -After vk1-after
param(
	[Parameter(Mandatory = $true)][string]$Before,
	[Parameter(Mandatory = $true)][string]$After
)
$Results = Resolve-Path "$PSScriptRoot\..\..\run\bench-results"
$b = Import-Csv "$Results\$Before.csv"
$a = Import-Csv "$Results\$After.csv"

function Values($rows, $metric) { @($rows | ForEach-Object { $_.$metric } | Where-Object { $_ -ne '' -and $_ -ne 'NaN' } | ForEach-Object { [double]$_ } | Sort-Object) }
function Median($v) { if ($v.Count -eq 0) { return [double]::NaN }; $v[[int][math]::Floor(($v.Count - 1) / 2)] }
function Spread($v) { $m = Median $v; if ($v.Count -lt 2 -or $m -eq 0) { return '' }; '{0:N1}%' -f (100 * ($v[-1] - $v[0]) / $m) }

$metrics = 'avgFps', 'low1Fps', 'p99Ms', 'cpuMs', 'gpuMs', 'vramMb', 'ramMb'
foreach ($scene in ($b.scene + $a.scene | Select-Object -Unique)) {
	$sb = $b | Where-Object scene -eq $scene
	$sa = $a | Where-Object scene -eq $scene
	Write-Host "`n$scene ($($sb.Count) runs before, $($sa.Count) after)"
	$metrics | ForEach-Object {
		$vb = Values $sb $_; $va = Values $sa $_
		$mb = Median $vb; $ma = Median $va
		[pscustomobject]@{
			metric = $_
			before = '{0:N2}' -f $mb
			after = '{0:N2}' -f $ma
			change = if ($mb -and -not [double]::IsNaN($mb) -and -not [double]::IsNaN($ma)) { '{0:+0.0;-0.0}%' -f (100 * ($ma - $mb) / $mb) } else { '' }
			'spread before' = Spread $vb
			'spread after' = Spread $va
		}
	} | Format-Table -AutoSize | Out-String -Width 160 | Write-Host
}
