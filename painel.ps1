param($Pasta,$Saida,[int]$Cols=6,[int]$Linhas=2,[int]$Larg=330)
Add-Type -AssemblyName System.Drawing
$fs = @(Get-ChildItem $Pasta -Filter *.png | Sort-Object Name)
$por = $Cols*$Linhas; $n=0
for($i=0;$i -lt $fs.Count;$i+=$por){
  $lote=@($fs[$i..([Math]::Min($i+$por,$fs.Count)-1)])
  $im=[Drawing.Image]::FromFile($lote[0].FullName); $alt=[int]($im.Height*$Larg/$im.Width); $im.Dispose()
  $bmp=New-Object Drawing.Bitmap ($Cols*($Larg+8)),($Linhas*($alt+26)); $g=[Drawing.Graphics]::FromImage($bmp)
  $g.Clear([Drawing.Color]::DimGray); $g.InterpolationMode='HighQualityBicubic'; $f=New-Object Drawing.Font 'Arial',11
  for($k=0;$k -lt $lote.Count;$k++){ $x=($k%$Cols)*($Larg+8); $y=[Math]::Floor($k/$Cols)*($alt+26)
    $im=[Drawing.Image]::FromFile($lote[$k].FullName); $g.DrawImage($im,$x,$y+22,$Larg,[int]($im.Height*$Larg/$im.Width)); $im.Dispose()
    $nm=$lote[$k].BaseName; $nm=$nm.Substring(0,2)+' '+$nm.Substring([Math]::Max(2,$nm.Length-36)); $g.DrawString($nm,$f,[Drawing.Brushes]::Yellow,$x,$y+2) }
  $n++; $bmp.Save("$Saida-$n.png"); $g.Dispose(); $bmp.Dispose()
}
"$Saida $n paineis, $($fs.Count) fotos"
