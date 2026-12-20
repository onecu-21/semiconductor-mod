//! Fetches the pinned YoWASP Yosys wheel, precompiles yosys.wasm for the target
//! and compresses it so that it can be embedded in the chipc executable.
use sha2::{Digest, Sha256};
use std::{env, fs, io::Read, path::PathBuf};

const WHEEL_URL: &str = "https://files.pythonhosted.org/packages/a7/2a/5b7dadce098d2986fc1a04b9f472f8abd493b8a6b450824fcc38168acdd0/yowasp_yosys-0.72.0.0.post1310-py3-none-any.whl";
const WHEEL_SHA256: &str = "dd1399950a55b71a9e4bbfeeb3b7cc8218019da9a872d9e3204f403ea6f73f38";

fn main() {
    println!("cargo:rerun-if-changed=build.rs");
    println!("cargo:rerun-if-env-changed=CHIPC_YOSYS_WHEEL");
    let out = PathBuf::from(env::var("OUT_DIR").unwrap());
    let wheel = match env::var("CHIPC_YOSYS_WHEEL") {
        Ok(path) => fs::read(path).expect("cannot read CHIPC_YOSYS_WHEEL"),
        Err(_) => ureq::get(WHEEL_URL)
            .call()
            .expect("cannot download Yosys")
            .body_mut()
            .with_config()
            .limit(200 << 20)
            .read_to_vec()
            .expect("cannot download Yosys"),
    };
    let digest: String = Sha256::digest(&wheel).iter().map(|b| format!("{b:02x}")).collect();
    assert_eq!(digest, WHEEL_SHA256, "Yosys wheel checksum mismatch");

    let mut zip = zip::ZipArchive::new(std::io::Cursor::new(wheel)).unwrap();
    let mut wasm = Vec::new();
    zip.by_name("yowasp_yosys/yosys.wasm").unwrap().read_to_end(&mut wasm).unwrap();

    let mut config = wasmtime::Config::new();
    config.wasm_exceptions(true);
    config.target(&env::var("TARGET").unwrap()).unwrap();
    let engine = wasmtime::Engine::new(&config).unwrap();
    let module = engine.precompile_module(&wasm).expect("cannot compile yosys.wasm");
    fs::write(out.join("yosys.cwasm.zst"), zstd::encode_all(&module[..], 19).unwrap()).unwrap();
}
