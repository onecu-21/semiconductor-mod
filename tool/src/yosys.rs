//! Runs the embedded Yosys (WebAssembly) inside wasmtime.
use anyhow::{anyhow, Context, Result};
use std::path::Path;
use wasmtime::{Config, Engine, Linker, Module, Store};
use wasmtime_wasi::{p1, p2::pipe::MemoryOutputPipe, FsPerms, I32Exit, WasiCtxBuilder};

const MODULE: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/yosys.cwasm.zst"));

/// Runs `yosys` with `work` mounted at `/work`. Returns the log on failure.
pub fn run(work: &Path, script: &str) -> Result<()> {
    let mut config = Config::new();
    config.wasm_exceptions(true);
    let engine = Engine::new(&config)?;
    let bytes = zstd::decode_all(MODULE).context("embedded Yosys is corrupt")?;
    // SAFETY: the bytes were produced by `precompile_module` in build.rs and are
    // part of this executable.
    let module = unsafe { Module::deserialize(&engine, &bytes)? };

    let output = MemoryOutputPipe::new(1 << 20);
    let share = tempfile::tempdir()?;
    let mut builder = WasiCtxBuilder::new();
    builder
        .args(&["yosys", "-Q", "-T", "-q", "-p", script])
        .stdout(output.clone())
        .stderr(output.clone());
    builder.preopened_dir(work, "/work", FsPerms::ReadWrite)?;
    builder.preopened_dir(share.path(), "/share", FsPerms::ReadOnly)?;
    builder.preopened_dir(share.path(), "/tmp", FsPerms::ReadWrite)?;
    let ctx = builder.build_p1();

    let mut linker: Linker<p1::WasiP1Ctx> = Linker::new(&engine);
    p1::add_to_linker_sync(&mut linker, |c| c)?;
    let mut store = Store::new(&engine, ctx);
    let instance = linker.instantiate(&mut store, &module)?;
    let start = instance.get_typed_func::<(), ()>(&mut store, "_start")?;

    let status = start.call(&mut store, ());
    let log = String::from_utf8_lossy(&output.contents()).into_owned();
    match status {
        Ok(()) => Ok(()),
        Err(e) => match e.downcast_ref::<I32Exit>() {
            Some(I32Exit(0)) => Ok(()),
            Some(_) => Err(anyhow!("Yosys failed:\n{}", log.trim())),
            None => Err(anyhow!("Yosys crashed: {e:#}\n{}", log.trim())),
        },
    }
}
