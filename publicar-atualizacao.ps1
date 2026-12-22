# Compila e publica uma nova versão: os celulares com o app recebem o aviso de atualização.
# Uso: .\publicar-atualizacao.ps1 -Notas "O que mudou"   (antes, suba o versionCode em app\build.gradle.kts)
param([string]$Notas = "Melhorias no Bravo Office.")
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot'
$g = Get-Content app\build.gradle.kts -Raw
$code = [int]([regex]::Match($g, 'versionCode = (\d+)').Groups[1].Value)
$name = [regex]::Match($g, 'versionName = "([^"]+)"').Groups[1].Value
.\gradlew.bat assembleRelease --console=plain -q
if ($LASTEXITCODE -ne 0) { throw "build falhou" }
New-Item -ItemType Directory -Force dist | Out-Null
$apk = "dist\bravo-office.apk"; Copy-Item app\build\outputs\apk\release\app-release.apk dist\leitor-docs.apk -Force; Copy-Item app\build\outputs\apk\release\app-release.apk $apk -Force
$json = @{ versionCode = $code; versionName = $name; notes = $Notas
   apkUrl = "https://github.com/thiagosann/bravo-office/releases/download/v$name/bravo-office.apk" } | ConvertTo-Json
[IO.File]::WriteAllText("$PSScriptRoot\dist\version.json", $json, (New-Object Text.UTF8Encoding $false))
gh release create "v$name" $apk dist\version.json --repo thiagosann/bravo-office --title "Bravo Office $name" --notes $Notas
Write-Host "Publicado v$name (code $code)."
