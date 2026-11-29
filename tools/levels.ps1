# Brightness levels of two screenshots of the same view, for comparing the engine's picture with vanilla's.
# Looks at the lower two thirds of each picture (the ground and what stands on it, not the sky) and leaves out the
# top-left overlay and the hotbar. Prints the mean and the 10th, 50th and 90th percentile of brightness, 0 to 255.
param([string]$Label, [string]$Engine, [string]$Vanilla)
Add-Type -AssemblyName System.Drawing
function Get-Levels([string]$path) {
    $image = [System.Drawing.Bitmap]::FromFile($path)
    $values = New-Object System.Collections.Generic.List[double]
    $top = [int]($image.Height / 3); $bottom = [int]($image.Height * 0.88)
    for ($y = $top; $y -lt $bottom; $y += 3) {
        for ($x = 0; $x -lt $image.Width; $x += 3) {
            $p = $image.GetPixel($x, $y)
            $values.Add(0.2126 * $p.R + 0.7152 * $p.G + 0.0722 * $p.B)
        }
    }
    $image.Dispose()
    $sorted = $values.ToArray(); [Array]::Sort($sorted)
    $n = $sorted.Length
    [pscustomobject]@{ Mean = ($sorted | Measure-Object -Average).Average; P10 = $sorted[[int]($n * 0.10)]; P50 = $sorted[[int]($n * 0.50)]; P90 = $sorted[[int]($n * 0.90)] }
}
$e = Get-Levels $Engine; $v = Get-Levels $Vanilla
"{0,-8} engine  mean {1,5:N0}  p10 {2,5:N0}  p50 {3,5:N0}  p90 {4,5:N0}" -f $Label, $e.Mean, $e.P10, $e.P50, $e.P90
"{0,-8} vanilla mean {1,5:N0}  p10 {2,5:N0}  p50 {3,5:N0}  p90 {4,5:N0}" -f $Label, $v.Mean, $v.P10, $v.P50, $v.P90
"{0,-8} ratio   mean {1,5:N2}  p10 {2,5:N2}  p50 {3,5:N2}  p90 {4,5:N2}" -f $Label, ($e.Mean / $v.Mean), ($e.P10 / [Math]::Max(1, $v.P10)), ($e.P50 / [Math]::Max(1, $v.P50)), ($e.P90 / [Math]::Max(1, $v.P90))
