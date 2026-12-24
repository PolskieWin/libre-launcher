//! Zalith Launcher 2 control layout -> Libre/Pojav v8 control layout converter.
//!
//! The Zalith format is read leniently with `serde_json::Value`; unknown or
//! missing fields fall back to sane defaults. The output is a v8 Pojav-style
//! layout (GLFW keycodes, dp sizes) that the Java side upgrades to v9 with
//! its existing `LayoutConverter`.

use jni::objects::{JClass, JString};
use jni::sys::{jfloat, jint, jstring};
use jni::JNIEnv;
use serde_json::{json, Map, Value};
use std::panic::{catch_unwind, AssertUnwindSafe};

const SPECIAL_KEYBOARD: i64 = -1;
const SPECIAL_MOUSEPRI: i64 = -3;
const SPECIAL_MOUSESEC: i64 = -4;
const SPECIAL_MOUSEMID: i64 = -6;
const SPECIAL_SCROLLUP: i64 = -7;
const SPECIAL_SCROLLDOWN: i64 = -8;
const SPECIAL_MENU: i64 = -9;

const DEFAULT_BUTTON_DP: f64 = 50.0;
const MIN_DP: f64 = 5.0;

/// Screen geometry used to resolve Zalith's percentage based sizes.
#[derive(Clone, Copy)]
pub struct Screen {
    pub width_px: f64,
    pub height_px: f64,
    pub density: f64,
}

#[derive(Default)]
struct Style {
    opacity: f64,
    bg: i64,
    stroke: i64,
    stroke_width: f64,
    corner: f64,
}

impl Style {
    fn fallback() -> Self {
        Style { opacity: 0.75, bg: 0x4D000000, stroke: -1, stroke_width: 0.0, corner: 25.0 }
    }
}

pub fn convert_zalith(src: &str, screen: Screen, lang: &str) -> Result<String, String> {
    let root: Value = serde_json::from_str(src).map_err(|e| format!("invalid json: {e}"))?;
    if root.get("layers").and_then(Value::as_array).is_none() {
        return Err("not a Zalith layout (missing layers)".into());
    }
    let styles = collect_styles(root.get("styles"));

    let mut buttons: Vec<Value> = Vec::new();
    let mut joysticks: Vec<Value> = Vec::new();
    let mut skipped_layers = 0u32;

    for layer in root["layers"].as_array().into_iter().flatten() {
        if layer.get("hide").and_then(Value::as_bool).unwrap_or(false) {
            skipped_layers += 1;
            continue;
        }
        let layer_vis = vis(layer.get("visibilityType"));
        for b in layer.get("normalButtons").and_then(Value::as_array).into_iter().flatten() {
            if let Some(v) = convert_button(b, layer_vis, screen, lang, &styles, false) {
                buttons.push(v);
            }
        }
        for t in layer.get("textBoxes").and_then(Value::as_array).into_iter().flatten() {
            if let Some(v) = convert_button(t, layer_vis, screen, lang, &styles, true) {
                buttons.push(v);
            }
        }
        for j in layer.get("joystickButtons").and_then(Value::as_array).into_iter().flatten() {
            if let Some(v) = convert_joystick(j, layer_vis, screen) {
                joysticks.push(v);
            }
        }
    }

    let out = json!({
        "version": 8,
        "scaledAt": 100.0,
        "mControlDataList": buttons,
        "mDrawerDataList": [],
        "mJoystickDataList": joysticks,
        "zalithSkippedHiddenLayers": skipped_layers,
    });
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

/// (display in game, display in menu)
fn vis(v: Option<&Value>) -> (bool, bool) {
    match v.and_then(Value::as_str) {
        Some("in_game") => (true, false),
        Some("in_menu") => (false, true),
        _ => (true, true),
    }
}

fn and_vis(a: (bool, bool), b: (bool, bool)) -> (bool, bool) {
    (a.0 && b.0, a.1 && b.1)
}

fn translate(v: Option<&Value>, lang: &str) -> String {
    let Some(v) = v else { return String::new() };
    if let Some(s) = v.as_str() {
        return s.to_string();
    }
    if let Some(queue) = v.get("matchQueue").and_then(Value::as_array) {
        let primary = lang.split(['-', '_']).next().unwrap_or("");
        let exact = queue.iter().find(|e| tag_eq(e, lang));
        let loose = queue.iter().find(|e| {
            e.get("language_tag")
                .and_then(Value::as_str)
                .map(|t| !primary.is_empty() && t.split(['-', '_']).next() == Some(primary))
                .unwrap_or(false)
        });
        if let Some(s) = exact.or(loose).and_then(|e| e.get("value")).and_then(Value::as_str) {
            if !s.is_empty() {
                return s.to_string();
            }
        }
    }
    v.get("default").and_then(Value::as_str).unwrap_or("").to_string()
}

fn tag_eq(e: &Value, lang: &str) -> bool {
    e.get("language_tag")
        .and_then(Value::as_str)
        .map(|t| t.replace('_', "-").eq_ignore_ascii_case(&lang.replace('_', "-")))
        .unwrap_or(false)
}

fn collect_styles(v: Option<&Value>) -> Vec<(String, Style)> {
    let mut out = Vec::new();
    for s in v.and_then(Value::as_array).into_iter().flatten() {
        let Some(id) = s.get("uuid").and_then(Value::as_str) else { continue };
        let common = s.get("commonStyle").and_then(Value::as_bool).unwrap_or(true);
        // Dark scene behind the overlay: prefer the dark variant unless the author shared one style.
        let cfg = if common { s.get("lightStyle") } else { s.get("darkStyle").or_else(|| s.get("lightStyle")) };
        if let Some(cfg) = cfg {
            out.push((id.to_string(), parse_style(cfg)));
        }
    }
    out
}

fn color(v: Option<&Value>, default: i64) -> i64 {
    let Some(n) = v.and_then(|v| v.as_i64().or_else(|| v.as_f64().map(|f| f as i64))) else {
        return default;
    };
    // Zalith stores ARGB in the low 32 bits, but legacy files keep it in the high 32 bits.
    let argb = if (n >> 32) & 0xFFFF_FFFF != 0 { (n >> 32) & 0xFFFF_FFFF } else { n & 0xFFFF_FFFF };
    argb as u32 as i32 as i64
}

fn num(v: Option<&Value>, default: f64) -> f64 {
    v.and_then(Value::as_f64).unwrap_or(default)
}

fn parse_style(cfg: &Value) -> Style {
    let d = Style::fallback();
    let radius = cfg.get("borderRadius");
    let corners: Vec<f64> = ["topStart", "topEnd", "bottomEnd", "bottomStart"]
        .iter()
        .filter_map(|k| radius.and_then(|r| r.get(*k)).and_then(Value::as_f64))
        .collect();
    let corner = if corners.is_empty() { d.corner } else { corners.iter().sum::<f64>() / corners.len() as f64 };
    Style {
        opacity: num(cfg.get("alpha"), d.opacity).clamp(0.0, 1.0),
        bg: color(cfg.get("backgroundColor"), d.bg),
        stroke: color(cfg.get("borderColor"), d.stroke),
        stroke_width: num(cfg.get("borderWidth"), d.stroke_width).max(0.0),
        corner: corner.clamp(0.0, 100.0),
    }
}

fn percent_ref(reference: Option<&Value>, screen: Screen) -> f64 {
    match reference.and_then(Value::as_str) {
        Some("screen_width") => screen.width_px,
        _ => screen.height_px,
    }
}

fn button_size(s: &Value, screen: Screen, text_len: usize) -> (f64, f64) {
    match s.get("type").and_then(Value::as_str) {
        Some("dp") => (num(s.get("widthDp"), DEFAULT_BUTTON_DP), num(s.get("heightDp"), DEFAULT_BUTTON_DP)),
        Some("wrap_content") => ((text_len as f64 * 9.0 + 24.0).max(DEFAULT_BUTTON_DP), 36.0),
        _ => {
            let wp = num(s.get("widthPercentage"), 1400.0) / 10000.0;
            let hp = num(s.get("heightPercentage"), 1400.0) / 10000.0;
            let d = screen.density.max(0.5);
            (
                wp * percent_ref(s.get("widthReference"), screen) / d,
                hp * percent_ref(s.get("heightReference"), screen) / d,
            )
        }
    }
}

fn position(p: Option<&Value>) -> (f64, f64) {
    let x = num(p.and_then(|p| p.get("x")), 0.0).clamp(0.0, 10000.0) / 10000.0;
    let y = num(p.and_then(|p| p.get("y")), 0.0).clamp(0.0, 10000.0) / 10000.0;
    (x, y)
}

fn dynamic(x: f64, y: f64) -> (String, String) {
    (
        format!("{x:.5} * (${{screen_width}} - ${{width}})"),
        format!("{y:.5} * (${{screen_height}} - ${{height}})"),
    )
}

fn convert_button(
    b: &Value,
    layer_vis: (bool, bool),
    screen: Screen,
    lang: &str,
    styles: &[(String, Style)],
    label_only: bool,
) -> Option<Value> {
    let name = translate(b.get("text"), lang);
    let (w, h) = button_size(b.get("buttonSize").unwrap_or(&Value::Null), screen, name.chars().count());
    let (w, h) = (w.max(MIN_DP), h.max(MIN_DP));
    let (px, py) = position(b.get("position"));
    let (dx, dy) = dynamic(px, py);
    let (in_game, in_menu) = and_vis(layer_vis, vis(b.get("visibilityType")));

    let style_id = b.get("buttonStyle").and_then(Value::as_str);
    let fallback = Style::fallback();
    let style = style_id
        .and_then(|id| styles.iter().find(|(sid, _)| sid == id).map(|(_, s)| s))
        .unwrap_or(&fallback);

    let mut keycodes: Vec<i64> = Vec::new();
    if !label_only {
        for ev in b.get("clickEvents").and_then(Value::as_array).into_iter().flatten() {
            let ty = ev.get("type").and_then(Value::as_str).unwrap_or("");
            let key = ev.get("key").and_then(Value::as_str).unwrap_or("");
            let code = match ty {
                "key" | "launcher_event" => event_keycode(key),
                _ => None,
            };
            if let Some(c) = code {
                if !keycodes.contains(&c) && keycodes.len() < 4 {
                    keycodes.push(c);
                }
            }
        }
    }
    while keycodes.len() < 4 {
        keycodes.push(0);
    }

    let mut o = Map::new();
    o.insert("name".into(), json!(name));
    o.insert("keycodes".into(), json!(keycodes));
    o.insert("dynamicX".into(), json!(dx));
    o.insert("dynamicY".into(), json!(dy));
    o.insert("width".into(), json!(w as f32));
    o.insert("height".into(), json!(h as f32));
    o.insert("opacity".into(), json!(style.opacity as f32));
    o.insert("bgColor".into(), json!(style.bg));
    o.insert("strokeColor".into(), json!(style.stroke));
    o.insert("strokeWidth".into(), json!(style.stroke_width as f32));
    o.insert("cornerRadius".into(), json!(style.corner as f32));
    o.insert("isToggle".into(), json!(b.get("isToggleable").and_then(Value::as_bool).unwrap_or(false)));
    o.insert("isSwipeable".into(), json!(b.get("isSwipple").and_then(Value::as_bool).unwrap_or(false)));
    o.insert(
        "passThruEnabled".into(),
        json!(label_only || b.get("isPenetrable").and_then(Value::as_bool).unwrap_or(false)),
    );
    o.insert("displayInGame".into(), json!(in_game));
    o.insert("displayInMenu".into(), json!(in_menu));
    Some(Value::Object(o))
}

fn convert_joystick(j: &Value, layer_vis: (bool, bool), screen: Screen) -> Option<Value> {
    let size_type = j.get("sizeType").and_then(Value::as_str).unwrap_or("percentage");
    let size_dp = if size_type == "dp" {
        num(j.get("sizeDp"), 200.0)
    } else {
        num(j.get("sizePercentage"), 2500.0) / 10000.0 * screen.height_px / screen.density.max(0.5)
    }
    .max(20.0);
    let (px, py) = position(j.get("position"));
    let (dx, dy) = dynamic(px, py);
    let (in_game, in_menu) = and_vis(layer_vis, vis(j.get("visibilityType")));
    let style = Style::fallback();
    Some(json!({
        "name": "joystick",
        "keycodes": [0, 0, 0, 0],
        "dynamicX": dx,
        "dynamicY": dy,
        "width": size_dp as f32,
        "height": size_dp as f32,
        "opacity": style.opacity as f32,
        "bgColor": style.bg,
        "strokeColor": style.stroke,
        "strokeWidth": 0.0,
        "cornerRadius": 100.0,
        "isToggle": false,
        "isSwipeable": false,
        "passThruEnabled": false,
        "displayInGame": in_game,
        "displayInMenu": in_menu,
        "forwardLock": j.get("canLock").and_then(Value::as_bool).unwrap_or(true),
        "absolute": j.get("triggerMode").and_then(Value::as_str) == Some("click"),
    }))
}

/// Maps a Zalith click event key to a GLFW keycode or a Libre special button code.
pub fn event_keycode(key: &str) -> Option<i64> {
    match key {
        "launcher.event.switch_ime" => return Some(SPECIAL_KEYBOARD),
        "launcher.event.switch_menu" => return Some(SPECIAL_MENU),
        "launcher.event.scroll_up" | "launcher.event.scroll_up.single" => return Some(SPECIAL_SCROLLUP),
        "launcher.event.scroll_down" | "launcher.event.scroll_down.single" => return Some(SPECIAL_SCROLLDOWN),
        "GLFW_MOUSE_BUTTON_LEFT" | "GLFW_MOUSE_BUTTON_1" => return Some(SPECIAL_MOUSEPRI),
        "GLFW_MOUSE_BUTTON_RIGHT" | "GLFW_MOUSE_BUTTON_2" => return Some(SPECIAL_MOUSESEC),
        "GLFW_MOUSE_BUTTON_MIDDLE" | "GLFW_MOUSE_BUTTON_3" => return Some(SPECIAL_MOUSEMID),
        _ => {}
    }
    let name = key.strip_prefix("GLFW_KEY_")?;
    let bytes = name.as_bytes();
    if bytes.len() == 1 {
        let c = bytes[0];
        if c.is_ascii_uppercase() || c.is_ascii_digit() {
            return Some(c as i64);
        }
    }
    if let Some(n) = name.strip_prefix('F').and_then(|n| n.parse::<i64>().ok()) {
        if (1..=25).contains(&n) {
            return Some(289 + n);
        }
    }
    if let Some(n) = name.strip_prefix("KP_").and_then(|n| n.parse::<i64>().ok()) {
        if (0..=9).contains(&n) {
            return Some(320 + n);
        }
    }
    Some(match name {
        "SPACE" => 32,
        "APOSTROPHE" => 39,
        "COMMA" => 44,
        "MINUS" => 45,
        "PERIOD" => 46,
        "SLASH" => 47,
        "SEMICOLON" => 59,
        "EQUAL" => 61,
        "LEFT_BRACKET" => 91,
        "BACKSLASH" => 92,
        "RIGHT_BRACKET" => 93,
        "GRAVE_ACCENT" => 96,
        "ESCAPE" => 256,
        "ENTER" => 257,
        "TAB" => 258,
        "BACKSPACE" => 259,
        "INSERT" => 260,
        "DELETE" => 261,
        "RIGHT" => 262,
        "LEFT" => 263,
        "DOWN" => 264,
        "UP" => 265,
        "PAGE_UP" => 266,
        "PAGE_DOWN" => 267,
        "HOME" => 268,
        "END" => 269,
        "CAPS_LOCK" => 280,
        "SCROLL_LOCK" => 281,
        "NUM_LOCK" => 282,
        "PRINT_SCREEN" => 283,
        "PAUSE" => 284,
        "KP_DECIMAL" => 330,
        "KP_DIVIDE" => 331,
        "KP_MULTIPLY" => 332,
        "KP_SUBTRACT" => 333,
        "KP_ADD" => 334,
        "KP_ENTER" => 335,
        "KP_EQUAL" => 336,
        "LEFT_SHIFT" => 340,
        "LEFT_CONTROL" => 341,
        "LEFT_ALT" => 342,
        "LEFT_SUPER" => 343,
        "RIGHT_SHIFT" => 344,
        "RIGHT_CONTROL" => 345,
        "RIGHT_ALT" => 346,
        "RIGHT_SUPER" => 347,
        "MENU" => 348,
        _ => return None,
    })
}

fn error_json(msg: &str) -> String {
    json!({ "error": msg }).to_string()
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustControlConverter_convertZalith(
    mut env: JNIEnv,
    _class: JClass,
    layout_json: JString,
    screen_w: jint,
    screen_h: jint,
    density: jfloat,
    lang: JString,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Ok(src) = env.get_string(&layout_json).map(String::from) else {
            return error_json("bad input string");
        };
        let lang = env.get_string(&lang).map(String::from).unwrap_or_default();
        let screen = Screen {
            width_px: screen_w.max(1) as f64,
            height_px: screen_h.max(1) as f64,
            density: if density > 0.0 { density as f64 } else { 1.0 },
        };
        convert_zalith(&src, screen, &lang).unwrap_or_else(|e| error_json(&e))
    }))
    .unwrap_or_else(|_| error_json("converter panicked"));
    env.new_string(result).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    const SCREEN: Screen = Screen { width_px: 2400.0, height_px: 1080.0, density: 3.0 };

    fn sample() -> String {
        json!({
            "info": {"name": {"default": "t", "matchQueue": []}, "author": {"default": "a", "matchQueue": []},
                     "description": {"default": "", "matchQueue": []}, "versionCode": 1, "versionName": "1"},
            "editorVersion": 14,
            "styles": [{
                "name": "s", "uuid": "style-1", "animateSwap": false, "commonStyle": true,
                "lightStyle": {"alpha": 0.5, "pressedAlpha": 1.0, "backgroundColor": 4278190080u64,
                               "borderColor": 4294967295u64, "borderWidth": 2,
                               "borderRadius": {"topStart": 20.0, "topEnd": 20.0, "bottomEnd": 40.0, "bottomStart": 40.0}},
                "darkStyle": {}
            }],
            "layers": [
                {"name": "main", "uuid": "l1", "hide": false, "visibilityType": "always",
                 "normalButtons": [
                   {"text": {"default": "Jump", "matchQueue": [{"language_tag": "pl", "value": "Skok"}]},
                    "uuid": "b1", "position": {"x": 10000, "y": 5000},
                    "buttonSize": {"type": "dp", "widthDp": 60, "heightDp": 40, "widthPercentage": 100,
                                   "heightPercentage": 100, "widthReference": "screen_height", "heightReference": "screen_height"},
                    "buttonStyle": "style-1", "visibilityType": "in_game", "isSwipple": true,
                    "isPenetrable": false, "isToggleable": true,
                    "clickEvents": [{"type": "key", "key": "GLFW_KEY_SPACE"},
                                    {"type": "key", "key": "GLFW_KEY_LEFT_SHIFT"},
                                    {"type": "launcher_event", "key": "GLFW_MOUSE_BUTTON_LEFT"},
                                    {"type": "switch_layer", "key": "l2"}]}
                 ],
                 "textBoxes": [],
                 "joystickButtons": [{"uuid": "j1", "position": {"x": 0, "y": 10000}, "sizeType": "percentage",
                                      "sizePercentage": 3000, "canLock": true}]},
                {"name": "hidden", "uuid": "l2", "hide": true, "visibilityType": "always",
                 "normalButtons": [{"text": {"default": "X", "matchQueue": []}, "uuid": "b2",
                                    "position": {"x": 0, "y": 0}, "buttonSize": {"type": "wrap_content"},
                                    "visibilityType": "always", "isSwipple": false, "isPenetrable": false,
                                    "isToggleable": false, "clickEvents": []}]}
            ]
        })
        .to_string()
    }

    #[test]
    fn converts_buttons_styles_and_joysticks() {
        let out: Value = serde_json::from_str(&convert_zalith(&sample(), SCREEN, "pl-PL").unwrap()).unwrap();
        assert_eq!(out["version"], 8);
        assert_eq!(out["zalithSkippedHiddenLayers"], 1);
        let b = &out["mControlDataList"][0];
        assert_eq!(b["name"], "Skok");
        assert_eq!(b["keycodes"], json!([32, 340, SPECIAL_MOUSEPRI, 0]));
        assert_eq!(b["width"], 60.0);
        assert_eq!(b["height"], 40.0);
        assert_eq!(b["displayInGame"], true);
        assert_eq!(b["displayInMenu"], false);
        assert_eq!(b["isToggle"], true);
        assert_eq!(b["isSwipeable"], true);
        assert_eq!(b["opacity"], 0.5);
        assert_eq!(b["bgColor"], 0xFF000000u32 as i32 as i64);
        assert_eq!(b["strokeColor"], -1);
        assert_eq!(b["cornerRadius"], 30.0);
        assert_eq!(b["dynamicX"], "1.00000 * (${screen_width} - ${width})");
        let j = &out["mJoystickDataList"][0];
        // 30% of 1080px at 3x density = 108dp
        assert_eq!(j["width"], 108.0);
        assert_eq!(j["forwardLock"], true);
        assert_eq!(j["dynamicY"], "1.00000 * (${screen_height} - ${height})");
    }

    #[test]
    fn falls_back_to_default_text_and_rejects_non_zalith() {
        let out: Value = serde_json::from_str(&convert_zalith(&sample(), SCREEN, "en").unwrap()).unwrap();
        assert_eq!(out["mControlDataList"][0]["name"], "Jump");
        assert!(convert_zalith("{\"mControlDataList\":[]}", SCREEN, "en").is_err());
        assert!(convert_zalith("nope", SCREEN, "en").is_err());
    }

    #[test]
    fn maps_keys() {
        assert_eq!(event_keycode("GLFW_KEY_W"), Some(87));
        assert_eq!(event_keycode("GLFW_KEY_5"), Some(53));
        assert_eq!(event_keycode("GLFW_KEY_F3"), Some(292));
        assert_eq!(event_keycode("GLFW_KEY_KP_7"), Some(327));
        assert_eq!(event_keycode("GLFW_KEY_ESCAPE"), Some(256));
        assert_eq!(event_keycode("launcher.event.switch_ime"), Some(SPECIAL_KEYBOARD));
        assert_eq!(event_keycode("GLFW_KEY_NOPE"), None);
    }

    #[test]
    fn legacy_high_word_color_is_read() {
        // ARGB 0x40FF0000 stored in the upper 32 bits
        let v = json!(0x40FF0000i64 << 32);
        assert_eq!(color(Some(&v), 0), 0x40FF0000);
    }
}
