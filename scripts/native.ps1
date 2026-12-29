$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$rev = '4ce0974e706b419540b3b3e94d08210963761654'
$root = Split-Path $PSScriptRoot
$engine = Join-Path $root 'engine-llamacpp'
$src = if ($env:PHONE_ONLY_LLAMA) { $env:PHONE_ONLY_LLAMA } else { Join-Path $HOME ".cache/phone-only/$rev" }
if (!(Test-Path "$src/.git")) {
    git init $src
    git -C $src fetch --depth 1 https://github.com/ggml-org/llama.cpp.git $rev
    git -C $src -c core.autocrlf=false checkout --detach FETCH_HEAD
}
if ((git -C $src rev-parse HEAD) -ne $rev -or (git -C $src status --porcelain)) { throw 'llama.cpp revision mismatch or dirty tree' }
$tools = "$env:ANDROID_HOME/cmake/3.22.1/bin"
$ndk = "$env:ANDROID_HOME/ndk/27.0.12077973"
$build = "$engine/build/native"
$exe = if ($IsWindows) { '.exe' } else { '' }
& "$tools/cmake" -S $engine -B $build -G Ninja "-DCMAKE_MAKE_PROGRAM=$tools/ninja$exe" "-DLLAMA_SRC=$src" "-DCMAKE_TOOLCHAIN_FILE=$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DANDROID_STL=c++_static -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DCMAKE_BUILD_TYPE=Release
& "$tools/cmake" --build $build --target phone --parallel 5
$dest = "$engine/build/jniLibs/arm64-v8a"
New-Item -ItemType Directory -Path $dest -Force | Out-Null
& "$ndk/toolchains/llvm/prebuilt/$(if ($IsWindows) {'windows'} else {'linux'})-x86_64/bin/llvm-strip" --strip-unneeded "$build/libphone.so" -o "$dest/libphone.so"
