# ModMusic: читает «что сейчас играет» из Windows (System Media Transport Controls)
# и выводит JSON-строку каждые ~400 мс. Команды берёт из файла, путь к которому передан аргументом.
# Работает с любым плеером, который показывает себя в системном оверлее громкости:
# Spotify (в т.ч. бесплатный), Яндекс Музыка, браузеры, VLC, AIMP и т.д.
param([string]$CommandFile = "")

$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

Add-Type -AssemblyName System.Runtime.WindowsRuntime
$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]

function Await($op, [Type]$type) {
    $t = $asTaskGeneric.MakeGenericMethod($type).Invoke($null, @($op))
    $null = $t.Wait(3000)
    return $t.Result
}

$null = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType = WindowsRuntime]
$mgrType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]
$propsType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties]
$mgr = Await ($mgrType::RequestAsync()) $mgrType

function Pick-Session {
    # предпочитаем то, что сейчас играет; иначе — текущую сессию системы
    $sessions = @($mgr.GetSessions())
    foreach ($s in $sessions) {
        if ($s.GetPlaybackInfo().PlaybackStatus.ToString() -eq 'Playing') { return $s }
    }
    return $mgr.GetCurrentSession()
}

while ($true) {
    try {
        $s = Pick-Session
        if ($CommandFile -ne "" -and (Test-Path -LiteralPath $CommandFile)) {
            $cmd = (Get-Content -LiteralPath $CommandFile -Raw).Trim()
            Remove-Item -LiteralPath $CommandFile -Force
            if ($s -ne $null) {
                switch ($cmd) {
                    'toggle' { $null = Await ($s.TryTogglePlayPauseAsync()) ([bool]) }
                    'next'   { $null = Await ($s.TrySkipNextAsync()) ([bool]) }
                    'prev'   { $null = Await ($s.TrySkipPreviousAsync()) ([bool]) }
                }
                Start-Sleep -Milliseconds 300
                $s = Pick-Session
            }
        }
        if ($s -eq $null) {
            [Console]::Out.WriteLine('{"none":true}')
        } else {
            $p = Await ($s.TryGetMediaPropertiesAsync()) $propsType
            $tl = $s.GetTimelineProperties()
            $pi = $s.GetPlaybackInfo()
            $o = [ordered]@{
                app      = $s.SourceAppUserModelId
                title    = $p.Title
                artist   = $p.Artist
                album    = $p.AlbumTitle
                status   = $pi.PlaybackStatus.ToString()
                position = [long]$tl.Position.TotalMilliseconds
                duration = [long]($tl.EndTime - $tl.StartTime).TotalMilliseconds
                updated  = $tl.LastUpdatedTime.ToUnixTimeMilliseconds()
                now      = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
            }
            [Console]::Out.WriteLine(($o | ConvertTo-Json -Compress))
        }
        [Console]::Out.Flush()
    } catch {
        [Console]::Out.WriteLine((@{ error = $_.Exception.Message } | ConvertTo-Json -Compress))
        [Console]::Out.Flush()
    }
    Start-Sleep -Milliseconds 400
}
