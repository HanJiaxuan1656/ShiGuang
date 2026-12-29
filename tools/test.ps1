param([string]$Kit="$env:LOCALAPPDATA\ShiGuangDev",[string]$Compile,[switch]$Evaluate,[switch]$Gallery,[string]$RetrievalFixture='out\retrieval.eval')
$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot)
if(!$Compile){$Compile=Join-Path $Kit 'compile'}
$java=if(Test-Path "$env:USERPROFILE\.jdks\openjdk-22.0.1\bin\javac.exe"){"$env:USERPROFILE\.jdks\openjdk-22.0.1\bin"}else{"$env:JAVA_HOME\bin"}
$test=Join-Path $pwd.Path 'out\robolectric'
if(Test-Path -LiteralPath $test){Get-ChildItem -LiteralPath $test -Filter '*.class' -Recurse -File | Remove-Item -Force}
New-Item -ItemType Directory -Force "$test\com\android\tools"|Out-Null
$deps=@('exifinterface-1.4.1','onnxruntime-android-1.22.0','vosk-android-0.3.75','jna-5.18.1')|ForEach-Object{"$Kit\deps\$_\classes.jar"}
$deps+=@("$Kit\core-3.5.3.jar","$Kit\gifencoder-0.10.1.jar")
$cp=(($test,"$Compile\classes","$Kit\testing\*","$Kit\testdeps\monitor-1.7.2\classes.jar","$Kit\testdeps\espresso-idling-resource-3.6.1\classes.jar")+$deps) -join ';'
$apk=([uri](Resolve-Path "$Compile\aligned.apk").Path).AbsoluteUri
$manifest=([uri](Resolve-Path 'app\src\main\AndroidManifest.xml').Path).AbsoluteUri
"android_resource_apk=$apk`nandroid_merged_manifest=$manifest`nandroid_custom_package=cn.shiguang.gallery" | Set-Content "$test\com\android\tools\test_config.properties" -Encoding ascii
$tests=@('cn.shiguang.gallery.FeaturesTest','cn.shiguang.gallery.GalleryTest','cn.shiguang.gallery.PhotoDateTest','cn.shiguang.gallery.BatchDateTest','cn.shiguang.gallery.GalleryAuditTest','cn.shiguang.gallery.RefreshMeasure','cn.shiguang.gallery.OrganizerTest','cn.shiguang.gallery.MoveTest')
$dateFixtures=@()
if ((Test-Path -LiteralPath "$Kit\date-audit\apple_gainmap_old.jpg") -and (Test-Path -LiteralPath "$Kit\date-audit\apple_gainmap_new.jpg")) {
    $dateFixtures=@("-Ddate.samples=$Kit\date-audit")
}
if($Gallery){
    if(!(Test-Path 'out\gallery-eval.json')){throw 'Run tools/prepare_gallery_eval.py first'}
    $tests+='cn.shiguang.gallery.GalleryEval'
}
if($Evaluate){
    if(!(Test-Path -LiteralPath $RetrievalFixture -PathType Leaf)){throw 'Run tools/prepare_retrieval_eval.py first'}
    $tests+='cn.shiguang.gallery.RetrievalEval'
}
& "$java\javac.exe" '-J-Duser.language=en' -proc:none -encoding UTF-8 -cp "$Kit\sdk\platforms\android-35\android.jar;$cp" -d $test tools\FeaturesTest.java tools\GalleryTest.java tools\PhotoDateTest.java tools\BatchDateTest.java tools\GalleryAuditTest.java tools\RefreshMeasure.java tools\OrganizerTest.java tools\MoveTest.java tools\RetrievalEval.java tools\GalleryEval.java
if($LASTEXITCODE){throw 'test compile failed'}
& "$java\java.exe" -Xmx3g '--add-opens=java.base/java.io=ALL-UNNAMED' '--add-opens=java.base/java.net=ALL-UNNAMED' '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' '-Drobolectric.offline=true' "-Drobolectric.dependency.dir=$Kit\testing" "-Dsample=$Kit\sample.jpg" "-Dretrieval.fixture=$RetrievalFixture" @dateFixtures -cp $cp org.junit.runner.JUnitCore @tests
if($LASTEXITCODE){throw 'tests failed'}
