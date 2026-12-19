param([string]$Ndk = "$env:LOCALAPPDATA\Android\Sdk\ndk\28.2.13676358")
$ErrorActionPreference = 'Stop'
$clang = Join-Path $Ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin\clang.exe'
$dir = Join-Path $PSScriptRoot '../build/quickjs'
New-Item -ItemType Directory -Force $dir | Out-Null
$env:TEMP = (Resolve-Path $dir).Path
$env:TMP = $env:TEMP
$zip = Join-Path $dir 'quickjs-amalgam.zip'
if (!(Test-Path $zip)) {
    Invoke-WebRequest 'https://github.com/quickjs-ng/quickjs/releases/download/v0.18.0/quickjs-amalgam.zip' -OutFile $zip
}
if ((Get-FileHash $zip).Hash -ne '6c05066a6b62b483e2ba0f83d7a16688c6958182b214bfd693529434cef84a9e') { throw 'Unexpected QuickJS-ng archive' }
Expand-Archive -LiteralPath $zip -DestinationPath $dir -Force
foreach ($abi in 'arm64-v8a','x86_64') {
    $arch = if ($abi -eq 'arm64-v8a') { 'aarch64' } else { 'x86_64' }
    $out = Join-Path $PSScriptRoot "../app/src/main/jniLibs/$abi"
    New-Item -ItemType Directory -Force $out | Out-Null
    & $clang "--target=$arch-linux-android31" -std=gnu11 -Os -shared -fPIC -fvisibility=hidden -fstack-protector-strong -D_FORTIFY_SOURCE=2 -D_GNU_SOURCE -I $dir "$dir/quickjs-amalgam.c" "$PSScriptRoot/engine.c" -lm "-Wl,-z,max-page-size=16384,-z,defs,-soname,libmtquickjs.so" -s -o "$out/libmtquickjs.so"
    if ($LASTEXITCODE) { throw "Build failed for $abi" }
}
