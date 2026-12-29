param([string]$Kit="$env:LOCALAPPDATA\ShiGuangDev",[switch]$Quick)
$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot)
$root=$PWD.Path
$version=([xml](Get-Content 'app/src/main/AndroidManifest.xml' -Raw -Encoding utf8)).manifest.versionName
$versionCode=([xml](Get-Content 'app/src/main/AndroidManifest.xml' -Raw -Encoding utf8)).manifest.versionCode
if($version -notmatch '^\d+\.\d+\.\d+$'){throw 'Invalid version name'}
$gradle=Get-Content 'app/build.gradle' -Raw -Encoding utf8
if($gradle -notmatch "versionName '$version'" -or $gradle -notmatch "versionCode $versionCode\b"){throw 'Version mismatch between AndroidManifest.xml and app/build.gradle'}
$sdk="$Kit\sdk"
$bt="$sdk\build-tools\35.0.0"
if(!(Test-Path $bt)){ $bt="$sdk\build-tools\android-15" }
$jar="$sdk\platforms\android-35\android.jar"
$env:JAVA_HOME=if(Test-Path "$env:USERPROFILE\.jdks\openjdk-22.0.1\bin\javac.exe"){"$env:USERPROFILE\.jdks\openjdk-22.0.1"}else{$env:JAVA_HOME}
$env:PATH="$env:JAVA_HOME\bin;$bt;$env:PATH"
function Assert-BuildStep($step){ if($LASTEXITCODE -ne 0){throw "$step failed (exit $LASTEXITCODE)"} }
$out=[IO.Path]::GetFullPath((Join-Path $Kit "compile"))
New-Item -ItemType Directory -Force $out,'out' | Out-Null
foreach($sub in 'classes','gen','dex','lib'){
 $p=Join-Path $out $sub
 if(Test-Path -LiteralPath $p){Remove-Item -LiteralPath $p -Recurse -Force}
 New-Item -ItemType Directory -Force $p | Out-Null
}
Get-ChildItem -LiteralPath $out -Filter 'classes*.dex' -File -ErrorAction SilentlyContinue | Remove-Item -Force
$deps=@('exifinterface-1.4.1','onnxruntime-android-1.22.0','vosk-android-0.3.75','jna-5.18.1')
$aarHashes=@{
    'exifinterface-1.4.1'='17E17A6B86BB54074D3A7ECFA695AB920EAFF4CF667A8371ED82E377580CFCF6'
    'onnxruntime-android-1.22.0'='04A4617A9C797CF49225595E45B5546081CB34C86AC817581141577D3B7DBFE2'
    'vosk-android-0.3.75'='AB2F8B91AC8051561AA325546B35FED9A68B36B8121BAC5C6FB927525C4ADFAD'
    'jna-5.18.1'='7F053E3EC99E14DD71259C82C1C8A02738D64A13C31226B2ACC170F3060951E0'
}
# 与 Gradle 保持相同依赖。首次下载后每次构建仍校验文件，避免缓存损坏。
$libs=@()
foreach ($item in @(
    @{path='com/google/zxing/core/3.5.3/core-3.5.3.jar';hash='8D8064C1636FDAEF7189DD9055C7D59950A8940A12F2293956446EC3C109FD82'},
    @{path='com/squareup/gifencoder/0.10.1/gifencoder-0.10.1.jar';hash='EE1A938B897EA68B9CFA6813EDF361F0AA69ED363EED96F91BF3811EACD2053E'}
)){
    $file=Join-Path $Kit (Split-Path $item.path -Leaf)
    if(!(Test-Path -LiteralPath $file)){
        Invoke-WebRequest -Uri ("https://repo.maven.apache.org/maven2/"+$item.path) -OutFile $file
    }
    if((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash -ne $item.hash){throw "Dependency verification failed: $file"}
    $libs+=$file
}
foreach ($lib in $deps){
 $aar="$Kit\$lib.aar"
 if((Get-FileHash -LiteralPath $aar -Algorithm SHA256).Hash -ne $aarHashes[$lib]){throw "Dependency verification failed: $aar"}
 $dir="$Kit\deps\$lib"
 if(!(Test-Path "$dir\classes.jar")){
  New-Item -ItemType Directory -Force $dir|Out-Null
  tar.exe -xf $aar -C $dir
  Assert-BuildStep "extract $lib"
 }
 $libs+="$dir\classes.jar"
 foreach($arch in 'arm64-v8a','armeabi-v7a','x86_64'){
  if (Test-Path "$dir\jni\$arch"){
   New-Item -ItemType Directory -Force "$out\lib\$arch"|Out-Null
   Copy-Item "$dir\jni\$arch\*.so" "$out\lib\$arch" -Force
  }
 }
}
aapt2.exe compile --dir app/src/main/res -o "$out\res.zip"
Assert-BuildStep 'resources'
$assets=@()
if(!$Quick){
 foreach($pattern in 'visual.onnx','text.onnx','vocab.txt','vosk.zip','sface.onnx','det.onnx','rec.onnx','ppocr_keys_v1.txt'){
  if(!(Test-Path "app\src\main\assets\$pattern")){throw "missing $pattern"}
 }
 $assets=@('-A','app/src/main/assets','-0','onnx','-0','zip')
}
aapt2.exe link -I $jar --manifest app/src/main/AndroidManifest.xml --java "$out\gen" -o "$out\app.apk" --min-sdk-version 29 --target-sdk-version 35 @assets "$out\res.zip"
Assert-BuildStep 'link'
$sources=(Get-ChildItem -Path 'app/src/main/java/',"$out\gen" -File -Recurse -Filter *.java).FullName
javac.exe '-J-Duser.language=en' -encoding UTF-8 -source 8 -target 8 -Xlint:-options -bootclasspath "$jar;$bt\core-lambda-stubs.jar" -classpath ($libs -join ';') -d "$out\classes" @sources
Assert-BuildStep 'compile'
Push-Location $out
try{
 jar.exe cf own.jar -C classes .
 java.exe -Xmx3g -cp "$bt\lib\d8.jar" com.android.tools.r8.D8 --min-api 29 --lib $jar --output dex own.jar @libs
 Assert-BuildStep 'dex'
 Copy-Item dex/classes*.dex . -Force
 $files=@((Get-ChildItem -Filter 'classes*.dex').Name)+@((Get-ChildItem ./lib -Recurse -Filter *.so -File).FullName|ForEach-Object{$_.Substring($out.Length+1).Replace('\','/')})
 if(!$Quick){
  foreach($abi in 'arm64-v8a','armeabi-v7a','x86_64'){
    foreach($name in 'libonnxruntime.so','libonnxruntime4j_jni.so','libvosk.so','libjnidispatch.so'){
     if(!(Test-Path "lib\$abi\$name")){throw "missing $abi $name"}
    }
  }
 }
 aapt.exe add app.apk @files
 Assert-BuildStep 'apk'
 zipalign.exe -f -P 16 4 app.apk aligned.apk
 Assert-BuildStep 'zipalign'
 $key="$Kit\shiguang.p12"
 $pwFile="$Kit\signing.dpapi"
 if(!(Test-Path $key)){
  $bytes=New-Object 'byte[]' 40
  [System.Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
  $env:SG_SIGN=[Convert]::ToBase64String($bytes)
  ConvertTo-SecureString $env:SG_SIGN -AsPlainText -Force |ConvertFrom-SecureString|Set-Content $pwFile
  keytool.exe -genkeypair -storetype PKCS12 -keystore $key -storepass:env SG_SIGN -alias shiguang -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=ShiGuang Local Android'
  Assert-BuildStep 'keytool'
 }elseif([string]::IsNullOrEmpty($env:SG_SIGN)){
  if(!(Test-Path -LiteralPath $pwFile)){throw 'missing signing.dpapi; set env SG_SIGN to sign with existing keystore'}
  $pw=Get-Content $pwFile | ConvertTo-SecureString
  $env:SG_SIGN=[System.Net.NetworkCredential]::new('', $pw).Password
 }
 $output=if($Quick){"$out\test.apk"}else{"$root\out\ShiGuang-$version.apk"}
 java.exe -jar "$bt\lib\apksigner.jar" sign --ks $key --ks-pass env:SG_SIGN --v4-signing-enabled false --out $output aligned.apk
 Assert-BuildStep 'signing'
 java.exe -jar "$bt\lib\apksigner.jar" verify --verbose --print-certs $output
 Assert-BuildStep 'verify'
 zipalign.exe -c -P 16 4 $output
 Assert-BuildStep 'verify alignment'
 $sha=(Get-FileHash -LiteralPath $output -Algorithm SHA256).Hash.ToLowerInvariant()
 "$sha  $(Split-Path -Leaf $output)" | Set-Content -LiteralPath "$output.sha256" -Encoding ascii
 Get-FileHash $output | Format-List
}finally{Remove-Item Env:\SG_SIGN -ErrorAction SilentlyContinue; Pop-Location}
