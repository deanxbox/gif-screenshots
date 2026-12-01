# Bounded hardware check: resolve real NVENC indices, prove the target in verbose logs, then GIF/decode.
# Requires FFmpeg and a JDK on PATH. No Minecraft/performance claim.
param([string]$Ffmpeg = "ffmpeg")
$ErrorActionPreference = "Stop"
$oldOrder = $env:CUDA_DEVICE_ORDER
$work = Join-Path ([IO.Path]::GetTempPath()) ("gif-devices-" + [guid]::NewGuid())
$video = Join-Path $work "clip.mkv"
$gif = "$video.gif"
try {
    New-Item -ItemType Directory -Path $work | Out-Null
    $root = Split-Path -Parent $PSScriptRoot
    & javac -d $work (Join-Path $root "src/main/java/io/github/dean/gifscreenshots/GpuDevices.java") (Join-Path $PSScriptRoot "GpuDevicesCheck.java")
    if ($LASTEXITCODE -ne 0) { throw "GPU test compilation failed" }
    & java -cp $work io.github.dean.gifscreenshots.GpuDevicesCheck
    if ($LASTEXITCODE -ne 0) { throw "GPU mapping regression checks failed" }
    $env:CUDA_DEVICE_ORDER = "PCI_BUS_ID"
    $cards = @()
    if (Get-Command nvidia-smi -ErrorAction SilentlyContinue) {
        $rows = @(nvidia-smi --query-gpu=pci.bus_id,name --format=csv,noheader)
        if ($LASTEXITCODE -eq 0) { $cards = @($rows | Sort-Object) }
    }
    $names = @($cards | ForEach-Object { $_.Substring($_.IndexOf(',') + 1).Trim() })
    $devices = @(-1)
    for ($i = 0; $i -lt $cards.Count; $i++) { $devices += $i }
    foreach ($device in $devices) {
        if ($device -lt 0) {
            $label = "CPU"
            $encoder = @("-c:v", "libx264", "-preset", "ultrafast", "-crf", "10", "-threads", "2")
        } else {
            $indexText = & java -cp $work io.github.dean.gifscreenshots.GpuDevicesCheck $Ffmpeg $device @names
            if ($LASTEXITCODE -ne 0) { throw "NVENC discovery failed for UI device $device" }
            $index = [int]$indexText
            if ($index -lt 0) { throw "Unprovable GPU mapping for UI $device ($($names[$device])); application must use CPU" }
            $label = "UI $device -> NVENC $index`: $($names[$device])"
            $encoder = @("-c:v", "h264_nvenc", "-gpu", "$index", "-preset", "p1", "-rc", "constqp", "-qp", "10")
        }
        $ErrorActionPreference = "Continue"; $encodeLog = @(& $Ffmpeg -y -hide_banner -loglevel verbose -f lavfi -i "testsrc2=s=640x360:r=15:d=1" -vf "scale=320:-2:flags=bicubic" -pix_fmt yuv444p @encoder $video 2>&1); $ErrorActionPreference = "Stop"
        if ($LASTEXITCODE -ne 0) { throw "Video encoding failed: $label`n$($encodeLog -join "`n")" }
        if ($device -ge 0) {
            $chosenIndex = -1
            $chosenName = ""
            $confirmed = $false
            foreach ($line in $encodeLog) {
                if ("$line" -match '\[ GPU #(\d+) - < (.*?) >') {
                    $chosenIndex = [int]$Matches[1]
                    $chosenName = $Matches[2].Trim()
                }
                if ("$line" -match '\bsupports NVENC\b') {
                    if ($chosenIndex -ne $index -or $chosenName -cne $names[$device]) {
                        throw "WRONG GPU: expected $label, observed NVENC $chosenIndex`: $chosenName"
                    }
                    $confirmed = $true
                }
            }
            if (-not $confirmed) { throw "NVENC log did not prove selected device: $label" }
            Write-Output "VERIFIED TARGET: $label (supports NVENC + completed encode)"
        }
        & $Ffmpeg -y -loglevel error -i $video -vf "split[a][b];[a]palettegen=stats_mode=diff[p];[b][p]paletteuse=dither=sierra2_4a:diff_mode=rectangle" -loop 0 $gif
        if ($LASTEXITCODE -ne 0 -or (Get-Item -LiteralPath $gif).Length -eq 0) { throw "GIF conversion failed: $label" }
        & $Ffmpeg -v error -i $gif -f null -
        if ($LASTEXITCODE -ne 0) { throw "GIF decoding failed: $label" }
        Write-Output "PASS: $label -> video -> GIF -> decode"
    }
} finally {
    $env:CUDA_DEVICE_ORDER = $oldOrder
    if (Test-Path -LiteralPath $work) {
        $resolved = (Resolve-Path -LiteralPath $work).Path
        $temp = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
        if (-not $resolved.StartsWith($temp, [StringComparison]::OrdinalIgnoreCase)) { throw "Unsafe cleanup path: $resolved" }
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
