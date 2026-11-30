//! Android link fix-up: `libaaudio.so` only exists in the NDK sysroot from API 26, while
//! `cargo ndk` defaults to API 21 unless `--platform` is given (the Gradle hook passes 31, SPEC
//! §17.3). For Android targets this adds the API-31 sysroot library directory (the app's minSdk)
//! to the link search path, so a bare `cargo ndk ... build` links as well. No-op elsewhere.

use std::path::PathBuf;

fn main() {
    println!("cargo:rerun-if-env-changed=ANDROID_NDK_HOME");
    println!("cargo:rerun-if-env-changed=ANDROID_NDK_ROOT");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("android") {
        return;
    }
    let Ok(target) = std::env::var("TARGET") else {
        return;
    };
    let triple = match target.as_str() {
        "armv7-linux-androideabi" => "arm-linux-androideabi",
        t => t,
    }
    .to_owned();
    let Some(ndk) =
        std::env::var_os("ANDROID_NDK_HOME").or_else(|| std::env::var_os("ANDROID_NDK_ROOT"))
    else {
        return;
    };
    let prebuilt = PathBuf::from(ndk).join("toolchains/llvm/prebuilt");
    let Ok(hosts) = std::fs::read_dir(&prebuilt) else {
        return;
    };
    for h in hosts.flatten() {
        let dir = h.path().join("sysroot/usr/lib").join(&triple).join("31");
        if dir.join("libaaudio.so").is_file() {
            println!("cargo:rustc-link-search=native={}", dir.display());
            return;
        }
    }
}
