# Cuts the same part out of several screenshots and sets the pieces side by side in one picture, each with a label
# under it. Used to compare one thing (the moon's phases, say) across captures taken from the same viewpoint.
#   -Files   the screenshots, in order
#   -Left, -Top, -Width, -Height   the part to cut out, as fractions of the screenshot (0 to 1)
#   -Out     where to save the result
#   -Columns how many pieces to a row
param([string[]]$Files, [double]$Left, [double]$Top, [double]$Width, [double]$Height, [string]$Out, [int]$Columns = 4, [int]$Tile = 480)
Add-Type -AssemblyName System.Drawing
$rows = [int][Math]::Ceiling($Files.Length / $Columns)
$label = 34
$sheet = New-Object System.Drawing.Bitmap ($Columns * $Tile), ($rows * ($Tile + $label))
$g = [System.Drawing.Graphics]::FromImage($sheet)
$g.Clear([System.Drawing.Color]::Black)
$font = New-Object System.Drawing.Font 'Segoe UI', 16
for ($i = 0; $i -lt $Files.Length; $i++) {
    $source = [System.Drawing.Image]::FromFile($Files[$i])
    $from = New-Object System.Drawing.Rectangle ([int]($source.Width * $Left)), ([int]($source.Height * $Top)), ([int]($source.Width * $Width)), ([int]($source.Height * $Height))
    $x = ($i % $Columns) * $Tile
    $y = [int][Math]::Floor($i / $Columns) * ($Tile + $label)
    $g.DrawImage($source, (New-Object System.Drawing.Rectangle $x, $y, $Tile, $Tile), $from, [System.Drawing.GraphicsUnit]::Pixel)
    $g.DrawString("phase $i", $font, [System.Drawing.Brushes]::White, ($x + 8), ($y + $Tile + 2))
    $source.Dispose()
}
$g.Dispose()
$sheet.Save($Out)
$sheet.Dispose()
"saved $Out"
