use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};

pub fn should_skip_arg(arg: &str) -> bool {
    let trimmed = arg.trim();
    if trimmed.is_empty() {
        return true;
    }
    const PREFIXES: &[&str] = &[
        "-Djava.library.path=",
        "-Djna.tmpdir=",
        "-Dorg.lwjgl.system.SharedLibraryExtractPath=",
        "-Dorg.lwjgl.librarypath=",
        "-Dio.netty.native.workdir=",
        "-Djava.class.path=",
    ];
    if PREFIXES.iter().any(|p| arg.starts_with(p)) {
        return true;
    }
    matches!(arg, "-cp" | "-classpath" | "--class-path" | "${classpath}")
        || arg.starts_with("-cp=")
        || arg.starts_with("-classpath=")
        || arg.starts_with("--class-path=")
        || arg.starts_with("${classpath")
}

pub fn tokenize_line(line: &str) -> Vec<String> {
    let mut tokens = Vec::new();
    let mut current = String::new();
    let mut in_quotes = false;
    let mut quote_char = '\0';
    let mut escaped = false;

    for c in line.chars() {
        if escaped {
            current.push(c);
            escaped = false;
        } else if c == '\\' {
            escaped = true;
        } else if in_quotes {
            if c == quote_char {
                in_quotes = false;
            } else {
                current.push(c);
            }
        } else if c == '"' || c == '\'' {
            in_quotes = true;
            quote_char = c;
        } else if c.is_whitespace() {
            if !current.is_empty() {
                tokens.push(std::mem::take(&mut current));
            }
        } else {
            current.push(c);
        }
    }
    if !current.is_empty() {
        tokens.push(current);
    }
    tokens
}

fn add_if_missing(args: &mut Vec<String>, candidate: &str) {
    let key = candidate.split('=').next().unwrap_or(candidate);
    if !args.iter().any(|a| a == candidate || a.starts_with(&format!("{key}="))) {
        args.push(candidate.to_string());
    }
}

pub fn ensure_forge_neoforge_args(args: &mut Vec<String>, version_id: &str, target_java: i32) {
    let v_lower = version_id.to_lowercase();
    let is_forge_or_neo = v_lower.contains("forge")
        || v_lower.contains("neoforge")
        || v_lower.contains("fml")
        || args.iter().any(|a| {
            a.contains("cpw.mods")
                || a.contains("bootstraplauncher")
                || a.contains("modlauncher")
                || a.contains("neoforge")
        });

    if !is_forge_or_neo {
        return;
    }

    const COMMON: &[&str] = &[
        "-Dterminal.ansi=true",
        "-Dterminal.jline=false",
        "-Djline.terminal=none",
        "-Dfml.earlyprogresswindow=false",
        "-Dfml.disableEarlyDisplay=true",
        "-Dneoforge.earlyprogresswindow=false",
        "-Dneoforge.disableEarlyDisplay=true",
        "-Dforge.earlyprogresswindow=false",
        "-Dforge.forceNoStencil=true",
    ];
    for flag in COMMON {
        add_if_missing(args, flag);
    }

    if target_java >= 16 {
        const JAVA16_PLUS: &[&str] = &[
            "--add-modules=ALL-MODULE-PATH",
            "--add-opens=java.base/java.util.jar=ALL-UNNAMED",
            "--add-opens=java.base/java.lang.invoke=ALL-UNNAMED",
            "--add-opens=java.base/java.lang=ALL-UNNAMED",
            "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
            "--add-opens=java.base/java.util=ALL-UNNAMED",
            "--add-opens=java.base/java.io=ALL-UNNAMED",
            "--add-opens=java.base/java.net=ALL-UNNAMED",
            "--add-opens=java.base/java.nio=ALL-UNNAMED",
            "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
            "--add-opens=java.base/jdk.internal.loader=ALL-UNNAMED",
            "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
            "--add-exports=jdk.naming.dns/com.sun.jndi.dns=java.naming",
        ];
        for flag in JAVA16_PLUS {
            add_if_missing(args, flag);
        }
        if target_java < 25 {
            add_if_missing(args, "--add-opens=java.base/sun.security.action=ALL-UNNAMED");
            add_if_missing(args, "--add-exports=java.base/sun.security.action=ALL-UNNAMED");
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_tokenizeLineJson(
    mut env: JNIEnv,
    _class: JClass,
    line: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let Ok(line_str) = env.get_string(&line).map(String::from) else {
            return std::ptr::null_mut();
        };
        let json = serde_json::to_string(&tokenize_line(&line_str)).unwrap_or_else(|_| "[]".to_string());
        env.new_string(json).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
    }))
    .unwrap_or_else(|_| std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_ensureForgeNeoForgeArgsJson(
    mut env: JNIEnv,
    _class: JClass,
    args_json: JString,
    version_id: JString,
    target_java: jni::sys::jint,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let Ok(raw_args) = env.get_string(&args_json).map(String::from) else {
            return std::ptr::null_mut();
        };
        let Ok(ver) = env.get_string(&version_id).map(String::from) else {
            return std::ptr::null_mut();
        };
        let mut args: Vec<String> = serde_json::from_str(&raw_args).unwrap_or_default();
        ensure_forge_neoforge_args(&mut args, &ver, target_java);
        let out = serde_json::to_string(&args).unwrap_or_else(|_| "[]".to_string());
        env.new_string(out).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
    }))
    .unwrap_or_else(|_| std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_shouldSkipArg(
    mut env: JNIEnv,
    _class: JClass,
    arg: JString,
) -> jni::sys::jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let Ok(arg_str) = env.get_string(&arg).map(String::from) else {
            return 0;
        };
        if should_skip_arg(&arg_str) { 1 } else { 0 }
    }))
    .unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn skips_launcher_managed_args() {
        assert!(should_skip_arg(""));
        assert!(should_skip_arg("   "));
        assert!(should_skip_arg("-Djava.library.path=/foo"));
        assert!(should_skip_arg("-cp"));
        assert!(should_skip_arg("${classpath}"));
        assert!(!should_skip_arg("-Xmx4G"));
    }

    #[test]
    fn tokenizes_quoted_and_escaped_lines() {
        let tokens = tokenize_line(r#"-Dfoo="bar baz" 'single quoted' a\ b"#);
        assert_eq!(tokens, vec!["-Dfoo=bar baz", "single quoted", "a b"]);
    }

    #[test]
    fn adds_forge_args_for_java17_only_once() {
        let mut args = vec!["-Xmx4G".to_string()];
        ensure_forge_neoforge_args(&mut args, "1.20.1-forge-47.2.0", 17);
        let count_first = args.len();
        ensure_forge_neoforge_args(&mut args, "1.20.1-forge-47.2.0", 17);
        assert_eq!(args.len(), count_first);
        assert!(args.iter().any(|a| a == "-Dfml.disableEarlyDisplay=true"));
        assert!(args.iter().any(|a| a == "--add-modules=ALL-MODULE-PATH"));
    }
}
