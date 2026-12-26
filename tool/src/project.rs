//! chip.toml parsing, pre-checks and packaging of .chip files.
use crate::yosys;
use anyhow::{anyhow, bail, ensure, Context, Result};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use std::io::Write;
use std::path::{Path, PathBuf};

/// Keep these in sync with the mod (chip/Process.java, chip/ChipPackage.java).
const PROCESSES: &[&str] = &["180nm", "90nm", "65nm", "28nm", "7nm", "3nm"];
const PACKAGES: &[(&str, u32)] = &[("DIP8", 8), ("DIP40", 40), ("QFP64", 64), ("QFP144", 144), ("BGA256", 256)];
/// Cell types the in-game simulator can run.
const CELLS: &[&str] = &[
    "$add", "$sub", "$mul", "$div", "$mod", "$divfloor", "$modfloor", "$neg", "$pos", "$not", "$and", "$or", "$xor",
    "$xnor", "$reduce_and", "$reduce_or", "$reduce_xor", "$reduce_xnor", "$reduce_bool", "$logic_not", "$logic_and",
    "$logic_or", "$eq", "$ne", "$eqx", "$nex", "$lt", "$le", "$gt", "$ge", "$shl", "$shr", "$sshl", "$sshr",
    "$shift", "$shiftx", "$mux", "$pmux", "$bmux", "$demux", "$dff", "$dffe", "$adff", "$adffe", "$sdff",
    "$sdffe", "$sdffce", "$mem_v2", "$scopeinfo",
];

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Config {
    name: String,
    top: Option<String>,
    process: String,
    package: String,
    clock: Option<String>,
    sources: Option<Vec<String>>,
    pins: BTreeMap<String, toml::Value>,
    rom: Option<Image>,
    rv32im: Option<Processor>,
    linux: Option<Linux>,
    sv32: Option<Supervisor>,
    dram: Option<Dram>,
    ssd: Option<Ssd>,
    nic: Option<Nic>,
    /// Run at exactly this many cycles per tick, if the chip is that fast.
    cycles: Option<u32>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Supervisor {
    file: String,
    initrd: Option<String>,
    cmdline: Option<String>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Dram {
    ram: u32,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Ssd {
    /// Capacity in MiB.
    size: u32,
}

/// A network chip has nothing to choose.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Nic {}

/// An RV32IM processor: a flat program at address 0, its RAM and optional data.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Processor {
    file: String,
    /// RAM size in MiB.
    ram: Option<u32>,
    data: Option<String>,
    data_address: Option<u32>,
}

/// A processor that boots a NOMMU RV32 Linux kernel, with a terminal for a console.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Linux {
    kernel: String,
    /// RAM size in MiB.
    ram: Option<u32>,
    cmdline: Option<String>,
}

/// A raw byte image for a ROM.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Image {
    file: String,
}

const MAX_ROM_BYTES: usize = 1 << 23;

#[derive(Serialize)]
struct Pin {
    name: String,
    dir: &'static str,
    width: usize,
    /// Package pin number of each bit, least significant first.
    numbers: Vec<u32>,
}

#[derive(Serialize)]
struct Manifest<'a> {
    format: u32,
    name: &'a str,
    top: &'a str,
    process: &'a str,
    package: &'a str,
    clock: Option<&'a str>,
    pins: Vec<Pin>,
    #[serde(skip_serializing_if = "Option::is_none")]
    cycles: Option<u32>,
}

fn identifier(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 64
        && s.chars().next().is_some_and(|c| c.is_ascii_alphabetic() || c == '_')
        && s.chars().all(|c| c.is_ascii_alphanumeric() || c == '_')
}

/// Source paths relative to the project root, with `/` separators.
fn sources(dir: &Path, patterns: Option<&[String]>) -> Result<Vec<String>> {
    let default = ["src/**/*.v".to_string(), "src/**/*.sv".to_string()];
    // Not `canonicalize`: its `\\?\` paths on Windows do not work as glob patterns.
    let root = std::path::absolute(dir)?;
    let mut found = BTreeSet::new();
    for pattern in patterns.unwrap_or(&default) {
        ensure!(!pattern.split(['/', '\\']).any(|part| part == ".."), "sources must stay inside the project");
        let full = format!("{}/{pattern}", glob::Pattern::escape(&root.to_string_lossy()));
        for path in glob::glob(&full)? {
            let path = path?;
            let relative = path
                .strip_prefix(&root)
                .map_err(|_| anyhow!("source {} is outside the project", path.display()))?
                .to_string_lossy()
                .replace('\\', "/");
            // Names end up in a Yosys script, so keep them boring.
            ensure!(
                relative.chars().all(|c| c.is_ascii_alphanumeric() || "_-./".contains(c)),
                "unsupported characters in file name: {relative}"
            );
            found.insert(relative);
        }
    }
    ensure!(!found.is_empty(), "no Verilog sources found (looked for src/**/*.v and *.sv)");
    Ok(found.into_iter().collect())
}

/// `3` or `"10..17"` / `"17..10"`; the first number is the least significant bit.
fn pin_numbers(value: &toml::Value) -> Result<Vec<u32>> {
    let parse = |s: &str| s.trim().parse::<u32>().map_err(|_| anyhow!("bad pin number {s:?}"));
    match value {
        toml::Value::Integer(n) => Ok(vec![u32::try_from(*n)?]),
        toml::Value::String(s) => match s.split_once("..") {
            Some((a, b)) => {
                let (a, b) = (parse(a)?, parse(b)?);
                ensure!(a.abs_diff(b) < 256, "pin range {s} is too large");
                Ok(if a <= b { (a..=b).collect() } else { (b..=a).rev().collect() })
            }
            None => Ok(vec![parse(s)?]),
        },
        toml::Value::Array(list) => Ok(list.iter().map(pin_numbers).collect::<Result<Vec<_>>>()?.concat()),
        other => bail!("bad pin value {other}"),
    }
}

/// Matches the `[pins]` table against the ports of the synthesized top module.
fn map_pins(config: &Config, ports: &serde_json::Map<String, Value>, limit: u32) -> Result<Vec<Pin>> {
    let mut table: BTreeMap<&str, &toml::Value> = BTreeMap::new();
    for (key, value) in &config.pins {
        // `out[7:0]` is accepted as a spelling of `out`.
        let name = key.split('[').next().unwrap_or(key).trim();
        ensure!(table.insert(name, value).is_none(), "pin {name} is listed twice");
    }
    let mut used = BTreeSet::new();
    let mut pins = Vec::new();
    for (name, port) in ports {
        ensure!(identifier(name), "port name {name:?} is not supported");
        let dir = match port["direction"].as_str() {
            Some("input") => "input",
            Some("output") => "output",
            _ => bail!("port {name}: inout ports are not supported"),
        };
        let width = port["bits"].as_array().map_or(0, Vec::len);
        ensure!((1..=64).contains(&width), "port {name}: width must be 1 to 64 bits");
        let value = table.remove(name.as_str()).ok_or_else(|| anyhow!("port {name} is missing from [pins]"))?;
        let numbers = pin_numbers(value).with_context(|| format!("pin {name}"))?;
        ensure!(numbers.len() == width, "pin {name}: {width} bits but {} pin numbers", numbers.len());
        for &n in &numbers {
            ensure!((1..=limit).contains(&n), "pin {name}: {} has pins 1 to {limit}, not {n}", config.package);
            ensure!(used.insert(n), "package pin {n} is used twice");
        }
        pins.push(Pin { name: name.clone(), dir, width, numbers });
    }
    if let Some(extra) = table.keys().next() {
        bail!("[pins] lists {extra}, which is not a port of the top module");
    }
    if let Some(clock) = &config.clock {
        ensure!(
            pins.iter().any(|p| &p.name == clock && p.dir == "input" && p.width == 1),
            "clock {clock} must be a 1-bit input port"
        );
    }
    Ok(pins)
}

/// The optional helper shares the exact slot layout and lowering used by the mod.
fn bitcode(net: &[u8], top: &str, clock: Option<&str>) -> Result<Vec<u8>> {
    let jar = match std::env::var_os("CHIPC_LLVM_JAR") {
        Some(path) => PathBuf::from(path),
        None => std::env::current_exe()?.with_file_name("chipc-llvm.jar"),
    };
    ensure!(jar.is_file(), "missing chipc-llvm.jar; run ./gradlew chipcLlvm and set CHIPC_LLVM_JAR to build/llvm/chipc-llvm.jar");
    let work = tempfile::tempdir()?;
    let input = work.path().join("module.json");
    let output = work.path().join("simulate.bc");
    std::fs::write(&input, net)?;
    let status = std::process::Command::new("java").arg("-jar").arg(jar)
        .arg(input).arg(&output).arg(top).arg(clock.unwrap_or(""))
        .status().context("cannot run the LLVM helper (requires Java 25)")?;
    ensure!(status.success(), "LLVM bitcode generation failed");
    Ok(std::fs::read(output)?)
}

pub fn build(dir: &Path, output: Option<PathBuf>, llvm: bool) -> Result<PathBuf> {
    let toml_text = std::fs::read_to_string(dir.join("chip.toml"))
        .with_context(|| format!("cannot read {}", dir.join("chip.toml").display()))?;
    let config: Config = toml::from_str(&toml_text).context("chip.toml")?;
    let top = config.top.clone().unwrap_or_else(|| config.name.clone());
    ensure!(identifier(&config.name), "name must be a plain identifier");
    ensure!(identifier(&top), "top must be a module name");
    ensure!(
        PROCESSES.contains(&config.process.as_str()),
        "unknown process {}; choose one of {}",
        config.process,
        PROCESSES.join(", ")
    );
    let Some(&(_, limit)) = PACKAGES.iter().find(|(n, _)| *n == config.package) else {
        let names: Vec<_> = PACKAGES.iter().map(|p| p.0).collect();
        bail!("unknown package {}; choose one of {}", config.package, names.join(", "));
    };

    let devices = [config.rv32im.is_some(), config.linux.is_some(), config.sv32.is_some(), config.dram.is_some(), config.ssd.is_some(), config.nic.is_some()];
    ensure!(!llvm || (!devices.contains(&true) && config.rom.is_none()), "--llvm requires a Verilog project");
    ensure!(devices.iter().filter(|&&v| v).count() <= 1, "choose one processor, DRAM, SSD or network chip");
    if config.nic.is_some() {
        return build_processor(dir, output, &config, "nic", serde_json::json!({}), toml_text, limit, vec![]);
    }
    if let Some(ssd) = &config.ssd {
        ensure!((16..=1024).contains(&ssd.size), "an SSD needs 16 to 1024 MiB");
        return build_processor(dir, output, &config, "ssd", serde_json::json!({"size": ssd.size}),
            toml_text, limit, vec![]);
    }
    if let Some(dram) = &config.dram {
        ensure!((4..=256).contains(&dram.ram), "DRAM needs 4 to 256 MiB");
        return build_processor(dir, output, &config, "dram", serde_json::json!({"ram": dram.ram}),
            toml_text, limit, vec![]);
    }
    if let Some(cpu) = &config.sv32 {
        let image = std::fs::read(dir.join(&cpu.file)).with_context(|| format!("cannot read {}", cpu.file))?;
        ensure!((4..=8 << 20).contains(&image.len()), "invalid supervisor image size");
        let cmdline = cpu.cmdline.as_deref().unwrap_or("console=ttyS0");
        ensure!(cmdline.len() <= 512 && cmdline.bytes().all(|b| (b' '..=b'~').contains(&b)), "bad cmdline");
        let mut images = vec![("program.bin", image)];
        if let Some(path) = &cpu.initrd {
            let initrd = std::fs::read(dir.join(path)).with_context(|| format!("cannot read {path}"))?;
            ensure!(!initrd.is_empty() && initrd.len() + images[0].1.len() <= 31 << 20,
                "provide a nonempty initrd and keep the unpacked image pair under 31 MiB");
            images.push(("data.bin", initrd));
        }
        return build_processor(dir, output, &config, "sv32", serde_json::json!({"cmdline": cmdline}),
            toml_text, limit, images);
    }
    if let Some(linux) = &config.linux {
        let kernel = std::fs::read(dir.join(&linux.kernel)).with_context(|| format!("cannot read {}", linux.kernel))?;
        // The RISC-V boot image header has this magic at offset 56.
        ensure!(kernel.get(56..60) == Some(b"RSC\x05".as_slice()), "{} is not an uncompressed RISC-V kernel Image", linux.kernel);
        let ram = linux.ram.unwrap_or(64);
        ensure!(ram <= 256 && kernel.len() as u64 <= u64::from(ram) << 19, "Linux needs RAM of twice the kernel, up to 256 MiB");
        let cmdline = linux.cmdline.as_deref().unwrap_or("console=ttyS0");
        ensure!(cmdline.len() <= 512 && cmdline.bytes().all(|b| (b' '..=b'~').contains(&b)), "bad cmdline");
        let extra = serde_json::json!({"ram": ram, "cmdline": cmdline});
        return build_processor(dir, output, &config, "linux", extra, toml_text, limit, vec![("program.bin", kernel)]);
    }
    if let Some(cpu) = &config.rv32im {
        let program = std::fs::read(dir.join(&cpu.file)).with_context(|| format!("cannot read {}", cpu.file))?;
        ensure!((4..=0xbffe0).contains(&program.len()), "RV32IM needs a flat image of 4 to 786400 bytes");
        let ram = cpu.ram.unwrap_or(1);
        ensure!((1..=2048).contains(&ram), "RV32IM RAM is 1 to 2048 MiB");
        let data = match (&cpu.data, cpu.data_address) {
            (None, None) => None,
            (Some(file), Some(address)) => {
                let bytes = std::fs::read(dir.join(file)).with_context(|| format!("cannot read {file}"))?;
                ensure!(address % 4 == 0 && address >= 1 << 20 && u64::from(address) + bytes.len() as u64 <= u64::from(ram) << 20,
                    "data_address must be a multiple of 4, above the first MiB, with the data inside RAM");
                Some(bytes)
            }
            _ => bail!("data and data_address go together"),
        };
        let mut extra = serde_json::json!({"ram": ram});
        if let Some(address) = cpu.data_address {
            extra["data_address"] = address.into();
        }
        let mut images = vec![("program.bin", program)];
        images.extend(data.map(|d| ("data.bin", d)));
        return build_processor(dir, output, &config, "rv32im", extra, toml_text, limit, images);
    }
    if let Some(rom) = &config.rom {
        return build_rom(dir, output, &config, rom, &toml_text, limit);
    }
    let files = sources(dir, config.sources.as_deref())?;
    let work = tempfile::tempdir()?;
    for file in &files {
        let target = work.path().join(file);
        std::fs::create_dir_all(target.parent().context("bad source path")?)?;
        std::fs::copy(dir.join(file), target)?;
    }
    let reads: String = files.iter().map(|f| format!("read_verilog -sv /work/{f}; ")).collect();
    // Stop at word-level cells: no technology mapping.
    let script = format!(
        "{reads}hierarchy -check -top {top}; proc; flatten; tribuf; opt -nodffe -nosdff; memory_collect; clean; \
         check -assert; write_json /work/netlist.json"
    );
    yosys::run(work.path(), &script)?;

    let netlist: Value = serde_json::from_slice(&std::fs::read(work.path().join("netlist.json"))?)?;
    let module = &netlist["modules"][&top];
    let ports = module["ports"].as_object().context("top module has no ports")?;
    for (name, cell) in module["cells"].as_object().into_iter().flatten() {
        let kind = cell["type"].as_str().unwrap_or("?");
        ensure!(CELLS.contains(&kind), "cell {name}: {kind} is not supported by the game");
    }
    let manifest = Manifest {
        format: 1,
        name: &config.name,
        top: &top,
        process: &config.process,
        package: &config.package,
        clock: config.clock.as_deref(),
        pins: map_pins(&config, ports, limit)?,
        cycles: config.cycles,
    };
    // Only the top module is simulated; drop the rest to keep the file small.
    let trimmed = serde_json::to_vec(&serde_json::json!({ "modules": { top.as_str(): module } }))?;
    let ir = if llvm { Some(bitcode(&trimmed, &top, config.clock.as_deref())?) } else { None };

    let path = output.unwrap_or_else(|| dir.join(format!("{}.chip", config.name)));
    let mut zip = zip::ZipWriter::new(std::fs::File::create(&path)?);
    let options = zip::write::SimpleFileOptions::default();
    let mut add = |name: &str, data: &[u8]| -> Result<()> {
        zip.start_file(name, options)?;
        zip.write_all(data)?;
        Ok(())
    };
    add("manifest.json", &serde_json::to_vec(&manifest)?)?;
    add("netlist.json", &trimmed)?;
    if let Some(ir) = ir {
        add("simulate.bc", &ir)?;
    }
    add("chip.toml", toml_text.as_bytes())?;
    for file in &files {
        add(file, &std::fs::read(dir.join(file))?)?;
    }
    zip.finish()?;
    Ok(path)
}

/// Packages firmware for a processor the mod provides; `extra` goes into the manifest.
#[allow(clippy::too_many_arguments)]
fn build_processor(
    dir: &Path, output: Option<PathBuf>, config: &Config, top: &str, extra: Value, toml_text: String, limit: u32,
    images: Vec<(&str, Vec<u8>)>,
) -> Result<PathBuf> {
    ensure!(config.clock.is_none() && config.sources.is_none() && config.rom.is_none() && config.top.is_none(),
        "a processor chip has no Verilog, external clock or separate ROM");
    let mut ports = serde_json::Map::new();
    for (name, direction, width) in [
        ("gpio_in", "input", 4), ("gpio_out", "output", 4), ("keys", "input", 64),
        ("screen", "output", 41), ("status", "output", 4),
    ] {
        ports.insert(name.into(), serde_json::json!({"direction": direction, "bits": vec![0; width]}));
    }
    if top == "dram" {
        ports.clear();
        ports.insert("dram".into(), serde_json::json!({"direction": "output", "bits": [0]}));
    } else if top == "ssd" || top == "nic" {
        ports.clear();
        ports.insert("bus".into(), serde_json::json!({"direction": "input", "bits": [0]}));
    } else if top == "sv32" {
        ports.insert("dram".into(), serde_json::json!({"direction": "input", "bits": [0]}));
    }
    let mut manifest = serde_json::to_value(Manifest {
        format: 2,
        name: &config.name,
        top,
        process: &config.process,
        package: &config.package,
        clock: None,
        pins: map_pins(config, &ports, limit)?,
        cycles: config.cycles,
    })?;
    for (key, value) in extra.as_object().into_iter().flatten() {
        manifest[key] = value.clone();
    }
    let path = output.unwrap_or_else(|| dir.join(format!("{}.chip", config.name)));
    let mut zip = zip::ZipWriter::new(std::fs::File::create(&path)?);
    let texts = [("manifest.json", serde_json::to_vec(&manifest)?), ("chip.toml", toml_text.into_bytes())];
    for (name, bytes) in texts.into_iter().chain(images) {
        zip.start_file(name, zip::write::SimpleFileOptions::default())?;
        zip.write_all(&bytes)?;
    }
    zip.finish()?;
    Ok(path)
}

fn build_rom(dir: &Path, output: Option<PathBuf>, config: &Config, rom: &Image, toml_text: &str, limit: u32) -> Result<PathBuf> {
    ensure!(config.clock.is_none() && config.sources.is_none(), "a ROM chip has no clock and no sources");
    let data = std::fs::read(dir.join(&rom.file)).with_context(|| format!("cannot read {}", rom.file))?;
    ensure!(!data.is_empty() && data.len() <= MAX_ROM_BYTES, "a ROM holds 1 byte to 8 MiB");
    let needed = (usize::BITS - (data.len() - 1).leading_zeros()).max(1) as usize;
    let width = match config.pins.get("addr") {
        Some(value) => pin_numbers(value)?.len(),
        None => bail!("a ROM chip needs the pins addr and data"),
    };
    ensure!((needed..=32).contains(&width), "addr needs {needed} to 32 pins for {} bytes", data.len());

    let address: Vec<usize> = (2..2 + width).collect();
    let out: Vec<usize> = (2 + width..10 + width).collect();
    let ports = serde_json::json!({
        "addr": { "direction": "input", "bits": address },
        "data": { "direction": "output", "bits": out },
    });
    let ports_map = ports.as_object().context("bad ports")?;
    let manifest = Manifest {
        format: 1,
        name: &config.name,
        top: &config.name,
        process: &config.process,
        package: &config.package,
        clock: None,
        pins: map_pins(config, ports_map, limit)?,
        cycles: config.cycles,
    };
    let netlist = serde_json::json!({ "modules": { config.name.as_str(): {
        "ports": ports,
        "cells": { "rom": {
            "type": "$rom",
            "parameters": { "SIZE": data.len() },
            "connections": { "ADDR": address, "Y": out },
        } },
    } } });

    let path = output.unwrap_or_else(|| dir.join(format!("{}.chip", config.name)));
    let mut zip = zip::ZipWriter::new(std::fs::File::create(&path)?);
    let options = zip::write::SimpleFileOptions::default();
    for (name, bytes) in [
        ("manifest.json", serde_json::to_vec(&manifest)?),
        ("netlist.json", serde_json::to_vec(&netlist)?),
        ("chip.toml", toml_text.as_bytes().to_vec()),
        ("rom.bin", data),
    ] {
        zip.start_file(name, options)?;
        zip.write_all(&bytes)?;
    }
    zip.finish()?;
    Ok(path)
}

pub fn create(name: &str) -> Result<()> {
    ensure!(identifier(name), "name must be a plain identifier");
    let dir = Path::new(name);
    ensure!(!dir.exists(), "{name} already exists");
    std::fs::create_dir_all(dir.join("src"))?;
    std::fs::write(
        dir.join("chip.toml"),
        format!(
            "name = \"{name}\"\ntop = \"{name}\"\nprocess = \"28nm\"\npackage = \"DIP40\"\nclock = \"clk\"\n\n\
             [pins]\nclk = 1\nrst = 2\nout = \"10..13\"\n"
        ),
    )?;
    std::fs::write(
        dir.join(format!("src/{name}.v")),
        format!(
            "// A 4-bit counter that advances about once a second.\n\
             module {name}(input clk, input rst, output [3:0] out);\n    reg [31:0] count = 0;\n    \
             always @(posedge clk)\n        if (rst) count <= 0;\n        else count <= count + 1;\n    \
             assign out = count[19:16];\nendmodule\n"
        ),
    )?;
    println!("created {name}/ - build it with: chipc build {name}");
    Ok(())
}
