mod project;
mod yosys;

use anyhow::{bail, Result};
use std::path::PathBuf;

const USAGE: &str = "chipc - build Verilog projects into .chip files

USAGE:
    chipc build [DIR] [-o FILE] [--llvm]    synthesize Verilog and optionally embed LLVM bitcode
    chipc new NAME                 create an example project
    chipc --version";

fn main() {
    if let Err(e) = run(std::env::args().skip(1).collect()) {
        eprintln!("error: {e:#}");
        std::process::exit(1);
    }
}

fn run(args: Vec<String>) -> Result<()> {
    let args: Vec<&str> = args.iter().map(String::as_str).collect();
    match args.as_slice() {
        ["build", rest @ ..] => {
            let mut dir = PathBuf::from(".");
            let mut out = None;
            let mut llvm = false;
            let mut rest = rest.iter();
            while let Some(&arg) = rest.next() {
                match arg {
                    "--llvm" => llvm = true,
                    "-o" | "--output" => match rest.next() {
                        Some(&path) => out = Some(PathBuf::from(path)),
                        None => bail!("-o needs a file name"),
                    },
                    _ if arg.starts_with('-') => bail!("unknown option {arg}"),
                    _ => dir = PathBuf::from(arg),
                }
            }
            let path = project::build(&dir, out, llvm)?;
            println!("wrote {}", path.display());
            Ok(())
        }
        ["new", name] => project::create(name),
        ["--version" | "-V"] => {
            println!("chipc {}", env!("CARGO_PKG_VERSION"));
            Ok(())
        }
        _ => {
            println!("{USAGE}");
            Ok(())
        }
    }
}
