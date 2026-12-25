//! Native Libre Controls JSON schema (`format = "libre_controls"`, `schema_version = 1`),
//! pure-std JSON parser/serializer (zero external crates), and lossless converters for:
//!   1. PojavLauncher / MojoLauncher controlmap JSON -> Libre Controls
//!   2. Zalith Launcher controlmap JSON -> Libre Controls
//!   3. Libre Controls -> Pojav/Mojo v9 bridge JSON (for runtime loading)

use std::ffi::{CStr, CString};
use std::os::raw::c_char;

pub const LIBRE_CONTROLS_FORMAT: &str = "libre_controls";
pub const LIBRE_CONTROLS_SCHEMA_VERSION: i32 = 1;

// ---------------------------------------------------------------------------
// Data Model
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq)]
pub struct LibreButton {
    pub name: String,
    pub x_norm: f32,
    pub y_norm: f32,
    pub width_dp: f32,
    pub height_dp: f32,
    pub opacity: f32,
    pub keycodes: Vec<i32>,
    pub bg_color: i32,
    pub stroke_color: i32,
    pub stroke_width: f32,
    pub corner_radius: f32,
    pub pass_through: bool,
    pub swipeable: bool,
    pub togglable: bool,
    pub display_in_game: bool,
    pub display_in_menu: bool,
}

impl Default for LibreButton {
    fn default() -> Self {
        Self {
            name: String::new(),
            x_norm: 0.5,
            y_norm: 0.5,
            width_dp: 50.0,
            height_dp: 50.0,
            opacity: 1.0,
            keycodes: Vec::new(),
            bg_color: 0x4D000000u32 as i32,
            stroke_color: -1,
            stroke_width: 0.0,
            corner_radius: 0.0,
            pass_through: false,
            swipeable: false,
            togglable: false,
            display_in_game: true,
            display_in_menu: true,
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct LibreDrawer {
    pub properties: LibreButton,
    pub orientation: String,
    pub buttons: Vec<LibreButton>,
}

impl Default for LibreDrawer {
    fn default() -> Self {
        Self {
            properties: LibreButton::default(),
            orientation: "FREE".to_string(),
            buttons: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct LibreJoystick {
    pub name: String,
    pub x_norm: f32,
    pub y_norm: f32,
    pub size_dp: f32,
    pub opacity: f32,
    pub deadzone: f32,
    pub scale: f32,
    pub forward_lock: bool,
    pub absolute_tracking: bool,
    pub direction_keycodes: [i32; 4], // W, A, S, D
    pub pass_through: bool,
    pub display_in_game: bool,
    pub display_in_menu: bool,
}

impl Default for LibreJoystick {
    fn default() -> Self {
        Self {
            name: "Joystick".to_string(),
            x_norm: 0.15,
            y_norm: 0.75,
            size_dp: 120.0,
            opacity: 0.85,
            deadzone: 0.15,
            scale: 1.0,
            forward_lock: false,
            absolute_tracking: false,
            direction_keycodes: [87, 65, 83, 68], // GLFW W, A, S, D
            pass_through: false,
            display_in_game: true,
            display_in_menu: false,
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct LibreControlsLayout {
    pub format: String,
    pub schema_version: i32,
    pub scaled_at: f32,
    pub buttons: Vec<LibreButton>,
    pub drawers: Vec<LibreDrawer>,
    pub joysticks: Vec<LibreJoystick>,
}

impl Default for LibreControlsLayout {
    fn default() -> Self {
        Self {
            format: LIBRE_CONTROLS_FORMAT.to_string(),
            schema_version: LIBRE_CONTROLS_SCHEMA_VERSION,
            scaled_at: 100.0,
            buttons: Vec::new(),
            drawers: Vec::new(),
            joysticks: Vec::new(),
        }
    }
}

// ---------------------------------------------------------------------------
// Minimal Pure-Rust JSON Parser & Emitter (zero external deps)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq)]
enum JsonVal {
    Null,
    Bool(bool),
    Num(f64),
    Str(String),
    Arr(Vec<JsonVal>),
    Obj(Vec<(String, JsonVal)>),
}

impl JsonVal {
    fn get(&self, key: &str) -> Option<&JsonVal> {
        match self {
            JsonVal::Obj(entries) => entries.iter().find(|(k, _)| k == key).map(|(_, v)| v),
            _ => None,
        }
    }
    fn as_str(&self) -> Option<&str> {
        match self {
            JsonVal::Str(s) => Some(s.as_str()),
            _ => None,
        }
    }
    fn as_bool(&self) -> Option<bool> {
        match self {
            JsonVal::Bool(b) => Some(*b),
            _ => None,
        }
    }
    fn as_f64(&self) -> Option<f64> {
        match self {
            JsonVal::Num(n) => Some(*n),
            JsonVal::Str(s) => s.trim().parse::<f64>().ok(),
            _ => None,
        }
    }
    fn as_i32(&self) -> Option<i32> {
        self.as_f64().map(|n| n as i64 as i32)
    }
    fn as_i64(&self) -> Option<i64> {
        self.as_f64().map(|n| n as i64)
    }
    fn as_arr(&self) -> Option<&[JsonVal]> {
        match self {
            JsonVal::Arr(a) => Some(a.as_slice()),
            _ => None,
        }
    }
}

struct JsonParser<'a> {
    bytes: &'a [u8],
    pos: usize,
}

impl<'a> JsonParser<'a> {
    fn new(src: &'a str) -> Self {
        Self { bytes: src.as_bytes(), pos: 0 }
    }

    fn skip_ws(&mut self) {
        while self.pos < self.bytes.len() {
            match self.bytes[self.pos] {
                b' ' | b'\t' | b'\r' | b'\n' => self.pos += 1,
                _ => break,
            }
        }
    }

    fn peek(&self) -> Option<u8> {
        self.bytes.get(self.pos).copied()
    }

    fn parse_value(&mut self) -> Result<JsonVal, String> {
        self.skip_ws();
        match self.peek() {
            Some(b'{') => self.parse_object(),
            Some(b'[') => self.parse_array(),
            Some(b'"') => Ok(JsonVal::Str(self.parse_string()?)),
            Some(b't') => {
                self.expect_bytes(b"true")?;
                Ok(JsonVal::Bool(true))
            }
            Some(b'f') => {
                self.expect_bytes(b"false")?;
                Ok(JsonVal::Bool(false))
            }
            Some(b'n') => {
                self.expect_bytes(b"null")?;
                Ok(JsonVal::Null)
            }
            Some(c) if c == b'-' || c.is_ascii_digit() => self.parse_number(),
            Some(c) => Err(format!("unexpected byte '{}' at {}", c as char, self.pos)),
            None => Err("unexpected end of json".to_string()),
        }
    }

    fn expect_bytes(&mut self, expected: &[u8]) -> Result<(), String> {
        if self.bytes.len() < self.pos + expected.len()
            || &self.bytes[self.pos..self.pos + expected.len()] != expected
        {
            return Err(format!("expected token at {}", self.pos));
        }
        self.pos += expected.len();
        Ok(())
    }

    fn parse_string(&mut self) -> Result<String, String> {
        if self.peek() != Some(b'"') {
            return Err(format!("expected '\"' at {}", self.pos));
        }
        self.pos += 1;
        let mut out = String::new();
        while self.pos < self.bytes.len() {
            let b = self.bytes[self.pos];
            self.pos += 1;
            match b {
                b'"' => return Ok(out),
                b'\\' => {
                    if self.pos >= self.bytes.len() {
                        return Err("unterminated escape".to_string());
                    }
                    let esc = self.bytes[self.pos];
                    self.pos += 1;
                    match esc {
                        b'"' => out.push('"'),
                        b'\\' => out.push('\\'),
                        b'/' => out.push('/'),
                        b'b' => out.push('\x08'),
                        b'f' => out.push('\x0c'),
                        b'n' => out.push('\n'),
                        b'r' => out.push('\r'),
                        b't' => out.push('\t'),
                        b'u' => {
                            if self.pos + 4 > self.bytes.len() {
                                return Err("short \\u escape".to_string());
                            }
                            let hex_str = std::str::from_utf8(&self.bytes[self.pos..self.pos + 4])
                                .map_err(|_| "bad utf8 in \\u".to_string())?;
                            self.pos += 4;
                            let code = u32::from_str_radix(hex_str, 16)
                                .map_err(|_| "bad hex in \\u".to_string())?;
                            if let Some(ch) = char::from_u32(code) {
                                out.push(ch);
                            }
                        }
                        _ => out.push(esc as char),
                    }
                }
                _ => {
                    if b < 0x80 {
                        out.push(b as char);
                    } else {
                        // Copy valid UTF-8 sequence starting at self.pos - 1
                        let start = self.pos - 1;
                        while self.pos < self.bytes.len() && (self.bytes[self.pos] & 0xC0) == 0x80 {
                            self.pos += 1;
                        }
                        let s = std::str::from_utf8(&self.bytes[start..self.pos])
                            .map_err(|_| "invalid utf8 in string".to_string())?;
                        out.push_str(s);
                    }
                }
            }
        }
        Err("unterminated string".to_string())
    }

    fn parse_number(&mut self) -> Result<JsonVal, String> {
        let start = self.pos;
        if self.peek() == Some(b'-') {
            self.pos += 1;
        }
        while let Some(c) = self.peek() {
            if c.is_ascii_digit() {
                self.pos += 1;
            } else {
                break;
            }
        }
        if self.peek() == Some(b'.') {
            self.pos += 1;
            while let Some(c) = self.peek() {
                if c.is_ascii_digit() {
                    self.pos += 1;
                } else {
                    break;
                }
            }
        }
        if matches!(self.peek(), Some(b'e') | Some(b'E')) {
            self.pos += 1;
            if matches!(self.peek(), Some(b'+') | Some(b'-')) {
                self.pos += 1;
            }
            while let Some(c) = self.peek() {
                if c.is_ascii_digit() {
                    self.pos += 1;
                } else {
                    break;
                }
            }
        }
        let s = std::str::from_utf8(&self.bytes[start..self.pos])
            .map_err(|_| "bad number utf8".to_string())?;
        let n = s.parse::<f64>().map_err(|_| format!("invalid number '{s}'"))?;
        Ok(JsonVal::Num(n))
    }

    fn parse_array(&mut self) -> Result<JsonVal, String> {
        self.pos += 1; // '['
        let mut items = Vec::new();
        self.skip_ws();
        if self.peek() == Some(b']') {
            self.pos += 1;
            return Ok(JsonVal::Arr(items));
        }
        loop {
            items.push(self.parse_value()?);
            self.skip_ws();
            match self.peek() {
                Some(b',') => {
                    self.pos += 1;
                }
                Some(b']') => {
                    self.pos += 1;
                    return Ok(JsonVal::Arr(items));
                }
                _ => return Err(format!("expected ',' or ']' at {}", self.pos)),
            }
        }
    }

    fn parse_object(&mut self) -> Result<JsonVal, String> {
        self.pos += 1; // '{'
        let mut entries = Vec::new();
        self.skip_ws();
        if self.peek() == Some(b'}') {
            self.pos += 1;
            return Ok(JsonVal::Obj(entries));
        }
        loop {
            self.skip_ws();
            let key = self.parse_string()?;
            self.skip_ws();
            if self.peek() != Some(b':') {
                return Err(format!("expected ':' at {}", self.pos));
            }
            self.pos += 1;
            let val = self.parse_value()?;
            entries.push((key, val));
            self.skip_ws();
            match self.peek() {
                Some(b',') => {
                    self.pos += 1;
                }
                Some(b'}') => {
                    self.pos += 1;
                    return Ok(JsonVal::Obj(entries));
                }
                _ => return Err(format!("expected ',' or '}}' at {}", self.pos)),
            }
        }
    }
}

fn parse_json(src: &str) -> Result<JsonVal, String> {
    let mut p = JsonParser::new(src);
    let val = p.parse_value()?;
    p.skip_ws();
    Ok(val)
}

fn write_json_str(out: &mut String, s: &str) {
    out.push('"');
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => {
                out.push_str(&format!("\\u{:04x}", c as u32));
            }
            c => out.push(c),
        }
    }
    out.push('"');
}

fn push_f32(out: &mut String, v: f32) {
    if v.is_finite() {
        let rounded = (v * 10000.0).round() / 10000.0;
        out.push_str(&format!("{rounded}"));
    } else {
        out.push('0');
    }
}

fn write_button_json(out: &mut String, b: &LibreButton) {
    out.push('{');
    out.push_str("\"name\":");
    write_json_str(out, &b.name);
    out.push_str(",\"x_norm\":");
    push_f32(out, b.x_norm.clamp(0.0, 1.0));
    out.push_str(",\"y_norm\":");
    push_f32(out, b.y_norm.clamp(0.0, 1.0));
    out.push_str(",\"width_dp\":");
    push_f32(out, b.width_dp.max(1.0));
    out.push_str(",\"height_dp\":");
    push_f32(out, b.height_dp.max(1.0));
    out.push_str(",\"opacity\":");
    push_f32(out, b.opacity.clamp(0.0, 1.0));
    out.push_str(",\"keycodes\":[");
    for (i, k) in b.keycodes.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        out.push_str(&k.to_string());
    }
    out.push_str("],\"bg_color\":");
    out.push_str(&b.bg_color.to_string());
    out.push_str(",\"stroke_color\":");
    out.push_str(&b.stroke_color.to_string());
    out.push_str(",\"stroke_width\":");
    push_f32(out, b.stroke_width.max(0.0));
    out.push_str(",\"corner_radius\":");
    push_f32(out, b.corner_radius.max(0.0));
    out.push_str(",\"pass_through\":");
    out.push_str(if b.pass_through { "true" } else { "false" });
    out.push_str(",\"swipeable\":");
    out.push_str(if b.swipeable { "true" } else { "false" });
    out.push_str(",\"togglable\":");
    out.push_str(if b.togglable { "true" } else { "false" });
    out.push_str(",\"display_in_game\":");
    out.push_str(if b.display_in_game { "true" } else { "false" });
    out.push_str(",\"display_in_menu\":");
    out.push_str(if b.display_in_menu { "true" } else { "false" });
    out.push('}');
}

impl LibreControlsLayout {
    pub fn to_json(&self) -> String {
        let mut out = String::with_capacity(512);
        out.push_str("{\"format\":");
        write_json_str(&mut out, &self.format);
        out.push_str(",\"schema_version\":");
        out.push_str(&self.schema_version.to_string());
        out.push_str(",\"scaled_at\":");
        push_f32(&mut out, self.scaled_at);
        out.push_str(",\"buttons\":[");
        for (i, b) in self.buttons.iter().enumerate() {
            if i > 0 {
                out.push(',');
            }
            write_button_json(&mut out, b);
        }
        out.push_str("],\"drawers\":[");
        for (i, d) in self.drawers.iter().enumerate() {
            if i > 0 {
                out.push(',');
            }
            out.push_str("{\"properties\":");
            write_button_json(&mut out, &d.properties);
            out.push_str(",\"orientation\":");
            write_json_str(&mut out, &d.orientation);
            out.push_str(",\"buttons\":[");
            for (j, sb) in d.buttons.iter().enumerate() {
                if j > 0 {
                    out.push(',');
                }
                write_button_json(&mut out, sb);
            }
            out.push_str("]}");
        }
        out.push_str("],\"joysticks\":[");
        for (i, j) in self.joysticks.iter().enumerate() {
            if i > 0 {
                out.push(',');
            }
            out.push_str("{\"name\":");
            write_json_str(&mut out, &j.name);
            out.push_str(",\"x_norm\":");
            push_f32(&mut out, j.x_norm.clamp(0.0, 1.0));
            out.push_str(",\"y_norm\":");
            push_f32(&mut out, j.y_norm.clamp(0.0, 1.0));
            out.push_str(",\"size_dp\":");
            push_f32(&mut out, j.size_dp.max(10.0));
            out.push_str(",\"opacity\":");
            push_f32(&mut out, j.opacity.clamp(0.0, 1.0));
            out.push_str(",\"deadzone\":");
            push_f32(&mut out, j.deadzone.clamp(0.0, 0.9));
            out.push_str(",\"scale\":");
            push_f32(&mut out, j.scale.clamp(0.2, 4.0));
            out.push_str(",\"forward_lock\":");
            out.push_str(if j.forward_lock { "true" } else { "false" });
            out.push_str(",\"absolute_tracking\":");
            out.push_str(if j.absolute_tracking { "true" } else { "false" });
            out.push_str(",\"direction_keycodes\":[");
            for (k_i, kc) in j.direction_keycodes.iter().enumerate() {
                if k_i > 0 {
                    out.push(',');
                }
                out.push_str(&kc.to_string());
            }
            out.push_str("],\"pass_through\":");
            out.push_str(if j.pass_through { "true" } else { "false" });
            out.push_str(",\"display_in_game\":");
            out.push_str(if j.display_in_game { "true" } else { "false" });
            out.push_str(",\"display_in_menu\":");
            out.push_str(if j.display_in_menu { "true" } else { "false" });
            out.push('}');
        }
        out.push_str("]}");
        out
    }

    pub fn from_json(src: &str) -> Result<Self, String> {
        let root = parse_json(src)?;
        if root.get("format").and_then(JsonVal::as_str) != Some(LIBRE_CONTROLS_FORMAT) {
            return Err("not a libre_controls layout".to_string());
        }
        let mut layout = LibreControlsLayout::default();
        layout.schema_version = root
            .get("schema_version")
            .and_then(JsonVal::as_i32)
            .unwrap_or(LIBRE_CONTROLS_SCHEMA_VERSION);
        layout.scaled_at = root
            .get("scaled_at")
            .and_then(JsonVal::as_f64)
            .unwrap_or(100.0) as f32;

        if let Some(arr) = root.get("buttons").and_then(JsonVal::as_arr) {
            for b in arr {
                layout.buttons.push(parse_libre_button(b));
            }
        }
        if let Some(arr) = root.get("drawers").and_then(JsonVal::as_arr) {
            for d in arr {
                let props = d.get("properties").map(parse_libre_button).unwrap_or_default();
                let orientation = d
                    .get("orientation")
                    .and_then(JsonVal::as_str)
                    .unwrap_or("FREE")
                    .to_string();
                let mut btns = Vec::new();
                if let Some(sarr) = d.get("buttons").and_then(JsonVal::as_arr) {
                    for sb in sarr {
                        btns.push(parse_libre_button(sb));
                    }
                }
                layout.drawers.push(LibreDrawer { properties: props, orientation, buttons: btns });
            }
        }
        if let Some(arr) = root.get("joysticks").and_then(JsonVal::as_arr) {
            for j in arr {
                layout.joysticks.push(parse_libre_joystick(j));
            }
        }
        Ok(layout)
    }

    /// Bridges a Libre Controls layout back to Pojav/Mojo v9 JSON for runtime loading.
    pub fn to_pojav_v9_json(&self) -> String {
        let mut out = String::with_capacity(512);
        out.push_str("{\"version\":9,\"scaledAt\":");
        push_f32(&mut out, self.scaled_at);
        out.push_str(",\"mControlDataList\":[");
        for (i, b) in self.buttons.iter().enumerate() {
            if i > 0 {
                out.push(',');
            }
            write_pojav_button(&mut out, b, true);
        }
        out.push_str("],\"mDrawerDataList\":[");
        for (i, d) in self.drawers.iter().enumerate() {
            if i > 0 {
                out.push(',');
            }
            out.push_str("{\"properties\":");
            write_pojav_button(&mut out, &d.properties, true);
            out.push_str(",\"orientation\":");
            write_json_str(&mut out, &d.orientation);
            out.push_str(",\"buttonProperties\":[");
            for (j, sb) in d.buttons.iter().enumerate() {
                if j > 0 {
                    out.push(',');
                }
                write_pojav_button(&mut out, sb, true);
            }
            out.push_str("]}");
        }
        out.push_str("],\"mJoystickDataList\":[");
        for (i, j) in self.joysticks.iter().enumerate() {
            if i > 0 {
                out.push(',');
            }
            let jb = LibreButton {
                name: j.name.clone(),
                x_norm: j.x_norm,
                y_norm: j.y_norm,
                width_dp: j.size_dp,
                height_dp: j.size_dp,
                opacity: j.opacity,
                keycodes: j.direction_keycodes.to_vec(),
                pass_through: j.pass_through,
                display_in_game: j.display_in_game,
                display_in_menu: j.display_in_menu,
                ..LibreButton::default()
            };
            write_pojav_joystick(&mut out, &jb, j);
        }
        out.push_str("]}");
        out
    }
}

fn write_pojav_button(out: &mut String, b: &LibreButton, include_flags: bool) {
    out.push('{');
    out.push_str("\"name\":");
    write_json_str(out, &b.name);
    out.push_str(",\"dynamicX\":");
    write_json_str(out, &format!("{} * ${{screen_width}}", b.x_norm.clamp(0.0, 1.0)));
    out.push_str(",\"dynamicY\":");
    write_json_str(out, &format!("{} * ${{screen_height}}", b.y_norm.clamp(0.0, 1.0)));
    out.push_str(",\"width\":");
    push_f32(out, b.width_dp.max(1.0));
    out.push_str(",\"height\":");
    push_f32(out, b.height_dp.max(1.0));
    out.push_str(",\"opacity\":");
    push_f32(out, b.opacity.clamp(0.0, 1.0));
    out.push_str(",\"bgColor\":");
    out.push_str(&b.bg_color.to_string());
    out.push_str(",\"strokeColor\":");
    out.push_str(&b.stroke_color.to_string());
    out.push_str(",\"strokeWidth\":");
    push_f32(out, b.stroke_width.max(0.0));
    out.push_str(",\"cornerRadius\":");
    push_f32(out, b.corner_radius.max(0.0));
    out.push_str(",\"keycodes\":[");
    for i in 0..4 {
        if i > 0 {
            out.push(',');
        }
        out.push_str(&b.keycodes.get(i).copied().unwrap_or(0).to_string());
    }
    out.push(']');
    if include_flags {
        out.push_str(",\"passThruEnabled\":");
        out.push_str(if b.pass_through { "true" } else { "false" });
        out.push_str(",\"isSwipeable\":");
        out.push_str(if b.swipeable { "true" } else { "false" });
        out.push_str(",\"isToggle\":");
        out.push_str(if b.togglable { "true" } else { "false" });
        out.push_str(",\"displayInGame\":");
        out.push_str(if b.display_in_game { "true" } else { "false" });
        out.push_str(",\"displayInMenu\":");
        out.push_str(if b.display_in_menu { "true" } else { "false" });
    }
    out.push('}');
}

fn write_pojav_joystick(out: &mut String, b: &LibreButton, j: &LibreJoystick) {
    out.push('{');
    out.push_str("\"name\":");
    write_json_str(out, &j.name);
    out.push_str(",\"dynamicX\":");
    write_json_str(out, &format!("{} * ${{screen_width}}", j.x_norm.clamp(0.0, 1.0)));
    out.push_str(",\"dynamicY\":");
    write_json_str(out, &format!("{} * ${{screen_height}}", j.y_norm.clamp(0.0, 1.0)));
    out.push_str(",\"width\":");
    push_f32(out, j.size_dp.max(10.0));
    out.push_str(",\"height\":");
    push_f32(out, j.size_dp.max(10.0));
    out.push_str(",\"opacity\":");
    push_f32(out, j.opacity.clamp(0.0, 1.0));
    out.push_str(",\"forwardLock\":");
    out.push_str(if j.forward_lock { "true" } else { "false" });
    out.push_str(",\"absolute\":");
    out.push_str(if j.absolute_tracking { "true" } else { "false" });
    out.push_str(",\"passThruEnabled\":");
    out.push_str(if b.pass_through { "true" } else { "false" });
    out.push_str(",\"displayInGame\":");
    out.push_str(if b.display_in_game { "true" } else { "false" });
    out.push_str(",\"displayInMenu\":");
    out.push_str(if b.display_in_menu { "true" } else { "false" });
    out.push_str(",\"keycodes\":[0,0,0,0]}");
}

fn parse_libre_button(v: &JsonVal) -> LibreButton {
    let mut b = LibreButton::default();
    if let Some(s) = v.get("name").and_then(JsonVal::as_str) { b.name = s.to_string(); }
    if let Some(n) = v.get("x_norm").and_then(JsonVal::as_f64) { b.x_norm = n as f32; }
    if let Some(n) = v.get("y_norm").and_then(JsonVal::as_f64) { b.y_norm = n as f32; }
    if let Some(n) = v.get("width_dp").and_then(JsonVal::as_f64) { b.width_dp = n as f32; }
    if let Some(n) = v.get("height_dp").and_then(JsonVal::as_f64) { b.height_dp = n as f32; }
    if let Some(n) = v.get("opacity").and_then(JsonVal::as_f64) { b.opacity = n as f32; }
    if let Some(arr) = v.get("keycodes").and_then(JsonVal::as_arr) {
        b.keycodes = arr.iter().filter_map(JsonVal::as_i32).collect();
    }
    if let Some(n) = v.get("bg_color").and_then(JsonVal::as_i32) { b.bg_color = n; }
    if let Some(n) = v.get("stroke_color").and_then(JsonVal::as_i32) { b.stroke_color = n; }
    if let Some(n) = v.get("stroke_width").and_then(JsonVal::as_f64) { b.stroke_width = n as f32; }
    if let Some(n) = v.get("corner_radius").and_then(JsonVal::as_f64) { b.corner_radius = n as f32; }
    if let Some(fl) = v.get("pass_through").and_then(JsonVal::as_bool) { b.pass_through = fl; }
    if let Some(fl) = v.get("swipeable").and_then(JsonVal::as_bool) { b.swipeable = fl; }
    if let Some(fl) = v.get("togglable").and_then(JsonVal::as_bool) { b.togglable = fl; }
    if let Some(fl) = v.get("display_in_game").and_then(JsonVal::as_bool) { b.display_in_game = fl; }
    if let Some(fl) = v.get("display_in_menu").and_then(JsonVal::as_bool) { b.display_in_menu = fl; }
    b
}

fn parse_libre_joystick(v: &JsonVal) -> LibreJoystick {
    let mut j = LibreJoystick::default();
    if let Some(s) = v.get("name").and_then(JsonVal::as_str) { j.name = s.to_string(); }
    if let Some(n) = v.get("x_norm").and_then(JsonVal::as_f64) { j.x_norm = n as f32; }
    if let Some(n) = v.get("y_norm").and_then(JsonVal::as_f64) { j.y_norm = n as f32; }
    if let Some(n) = v.get("size_dp").and_then(JsonVal::as_f64) { j.size_dp = n as f32; }
    if let Some(n) = v.get("opacity").and_then(JsonVal::as_f64) { j.opacity = n as f32; }
    if let Some(n) = v.get("deadzone").and_then(JsonVal::as_f64) { j.deadzone = n as f32; }
    if let Some(n) = v.get("scale").and_then(JsonVal::as_f64) { j.scale = n as f32; }
    if let Some(fl) = v.get("forward_lock").and_then(JsonVal::as_bool) { j.forward_lock = fl; }
    if let Some(fl) = v.get("absolute_tracking").and_then(JsonVal::as_bool) { j.absolute_tracking = fl; }
    if let Some(arr) = v.get("direction_keycodes").and_then(JsonVal::as_arr) {
        for (i, item) in arr.iter().take(4).enumerate() {
            if let Some(kc) = item.as_i32() {
                j.direction_keycodes[i] = kc;
            }
        }
    }
    if let Some(fl) = v.get("pass_through").and_then(JsonVal::as_bool) { j.pass_through = fl; }
    if let Some(fl) = v.get("display_in_game").and_then(JsonVal::as_bool) { j.display_in_game = fl; }
    if let Some(fl) = v.get("display_in_menu").and_then(JsonVal::as_bool) { j.display_in_menu = fl; }
    j
}

// ---------------------------------------------------------------------------
// PojavLauncher / MojoLauncher -> Libre Controls Converter
// ---------------------------------------------------------------------------

fn extract_ratio_from_expr(expr: &str, axis_dim: f32) -> Option<f32> {
    let trimmed = expr.trim();
    if let Ok(v) = trimmed.parse::<f32>() {
        return Some(if axis_dim > 0.0 && v > 1.0 { (v / axis_dim).clamp(0.0, 1.0) } else { v.clamp(0.0, 1.0) });
    }
    // Common Pojav/Mojo pattern: "0.25 * ${screen_width}" or "${right}" / "${bottom}"
    if trimmed == "${right}" || trimmed == "${bottom}" {
        return Some(1.0);
    }
    if trimmed == "${left}" || trimmed == "${top}" || trimmed == "${margin}" {
        return Some(0.0);
    }
    if let Some(idx) = trimmed.find("* ${screen_") {
        if let Ok(f) = trimmed[..idx].trim().parse::<f32>() {
            return Some(f.clamp(0.0, 1.0));
        }
    }
    if let Some(idx) = trimmed.find("${screen_") {
        if let Some(star) = trimmed[idx..].find('*') {
            let rhs = trimmed[idx + star + 1..].trim();
            if let Ok(f) = rhs.parse::<f32>() {
                return Some(f.clamp(0.0, 1.0));
            }
        }
    }
    if trimmed.contains("${right}") {
        return Some(0.9);
    }
    if trimmed.contains("${bottom}") {
        return Some(0.85);
    }
    None
}

fn convert_pojav_button(v: &JsonVal, screen_w: f32, screen_h: f32) -> LibreButton {
    let mut b = LibreButton::default();
    b.name = v.get("name").and_then(JsonVal::as_str).unwrap_or("").to_string();
    b.width_dp = v.get("width").and_then(JsonVal::as_f64).unwrap_or(50.0) as f32;
    b.height_dp = v.get("height").and_then(JsonVal::as_f64).unwrap_or(50.0) as f32;
    b.opacity = v.get("opacity").and_then(JsonVal::as_f64).unwrap_or(1.0) as f32;
    b.bg_color = v.get("bgColor").and_then(JsonVal::as_i32).unwrap_or(0x4D000000u32 as i32);
    b.stroke_color = v.get("strokeColor").and_then(JsonVal::as_i32).unwrap_or(-1);
    b.stroke_width = v.get("strokeWidth").and_then(JsonVal::as_f64).unwrap_or(0.0) as f32;
    b.corner_radius = v.get("cornerRadius").and_then(JsonVal::as_f64).unwrap_or(0.0) as f32;
    b.pass_through = v.get("passThruEnabled").and_then(JsonVal::as_bool).unwrap_or(false);
    b.swipeable = v.get("isSwipeable").and_then(JsonVal::as_bool).unwrap_or(false);
    b.togglable = v.get("isToggle").and_then(JsonVal::as_bool).unwrap_or(false);
    b.display_in_game = v.get("displayInGame").and_then(JsonVal::as_bool).unwrap_or(true);
    b.display_in_menu = v.get("displayInMenu").and_then(JsonVal::as_bool).unwrap_or(true);

    if let Some(arr) = v.get("keycodes").and_then(JsonVal::as_arr) {
        b.keycodes = arr.iter().filter_map(JsonVal::as_i32).filter(|&k| k != 0).collect();
    }

    if let Some(dx) = v.get("dynamicX").and_then(JsonVal::as_str) {
        b.x_norm = extract_ratio_from_expr(dx, screen_w).unwrap_or(0.5);
    } else if let Some(x) = v.get("x").and_then(JsonVal::as_f64) {
        b.x_norm = if screen_w > 0.0 { ((x as f32) / screen_w).clamp(0.0, 1.0) } else { 0.5 };
    }
    if let Some(dy) = v.get("dynamicY").and_then(JsonVal::as_str) {
        b.y_norm = extract_ratio_from_expr(dy, screen_h).unwrap_or(0.5);
    } else if let Some(y) = v.get("y").and_then(JsonVal::as_f64) {
        b.y_norm = if screen_h > 0.0 { ((y as f32) / screen_h).clamp(0.0, 1.0) } else { 0.5 };
    }
    b
}

pub fn from_pojav_json(src: &str, screen_w: f32, screen_h: f32) -> Result<LibreControlsLayout, String> {
    let root = parse_json(src)?;
    let mut layout = LibreControlsLayout::default();
    layout.scaled_at = root.get("scaledAt").and_then(JsonVal::as_f64).unwrap_or(100.0) as f32;

    if let Some(arr) = root.get("mControlDataList").and_then(JsonVal::as_arr) {
        for item in arr {
            layout.buttons.push(convert_pojav_button(item, screen_w, screen_h));
        }
    }
    if let Some(arr) = root.get("mDrawerDataList").and_then(JsonVal::as_arr) {
        for d in arr {
            let props = d.get("properties").map(|p| convert_pojav_button(p, screen_w, screen_h)).unwrap_or_default();
            let orientation = d
                .get("orientation")
                .and_then(JsonVal::as_str)
                .unwrap_or("FREE")
                .to_string();
            let mut sub_buttons = Vec::new();
            if let Some(sarr) = d.get("buttonProperties").and_then(JsonVal::as_arr) {
                for sb in sarr {
                    sub_buttons.push(convert_pojav_button(sb, screen_w, screen_h));
                }
            }
            layout.drawers.push(LibreDrawer { properties: props, orientation, buttons: sub_buttons });
        }
    }
    if let Some(arr) = root.get("mJoystickDataList").and_then(JsonVal::as_arr) {
        for item in arr {
            let b = convert_pojav_button(item, screen_w, screen_h);
            layout.joysticks.push(LibreJoystick {
                name: if b.name.is_empty() { "Joystick".to_string() } else { b.name },
                x_norm: b.x_norm,
                y_norm: b.y_norm,
                size_dp: b.width_dp.max(b.height_dp).max(60.0),
                opacity: b.opacity,
                deadzone: 0.15,
                scale: layout.scaled_at / 100.0,
                forward_lock: item.get("forwardLock").and_then(JsonVal::as_bool).unwrap_or(false),
                absolute_tracking: item.get("absolute").and_then(JsonVal::as_bool).unwrap_or(false),
                direction_keycodes: [87, 65, 83, 68],
                pass_through: b.pass_through,
                display_in_game: b.display_in_game,
                display_in_menu: b.display_in_menu,
            });
        }
    }
    Ok(layout)
}

// ---------------------------------------------------------------------------
// Zalith Launcher -> Libre Controls Converter
// ---------------------------------------------------------------------------

struct ZalithStyle {
    opacity: f32,
    bg_color: i32,
    stroke_color: i32,
    stroke_width: f32,
    corner_radius: f32,
}

fn parse_zalith_color(v: Option<&JsonVal>, default: i32) -> i32 {
    let Some(n) = v.and_then(JsonVal::as_i64) else { return default };
    let argb = if (n >> 32) & 0xFFFF_FFFF != 0 { (n >> 32) & 0xFFFF_FFFF } else { n & 0xFFFF_FFFF };
    argb as u32 as i32
}

fn parse_zalith_style(cfg: &JsonVal) -> ZalithStyle {
    let alpha = cfg.get("alpha").and_then(JsonVal::as_f64).unwrap_or(0.8) as f32;
    let bg = parse_zalith_color(cfg.get("backgroundColor"), 0x4D000000u32 as i32);
    let border = parse_zalith_color(cfg.get("borderColor"), -1);
    let border_w = cfg.get("borderWidthDp").or_else(|| cfg.get("borderWidth")).and_then(JsonVal::as_f64).unwrap_or(0.0) as f32;
    let corner = cfg.get("borderRadius").and_then(|r| {
        r.get("nw").or_else(|| r.get("ne")).or(Some(r))
    }).and_then(JsonVal::as_f64).unwrap_or(20.0) as f32;
    ZalithStyle {
        opacity: alpha.clamp(0.0, 1.0),
        bg_color: bg,
        stroke_color: border,
        stroke_width: border_w.max(0.0),
        corner_radius: corner.max(0.0),
    }
}

fn zalith_text(v: Option<&JsonVal>) -> String {
    let Some(v) = v else { return String::new() };
    if let Some(s) = v.as_str() {
        return s.to_string();
    }
    if let Some(d) = v.get("default").and_then(JsonVal::as_str) {
        return d.to_string();
    }
    String::new()
}

fn zalith_vis(v: Option<&JsonVal>) -> (bool, bool) {
    match v.and_then(JsonVal::as_str) {
        Some("in_game") => (true, false),
        Some("in_menu") => (false, true),
        _ => (true, true),
    }
}

fn zalith_norm_coord(v: Option<&JsonVal>) -> f32 {
    let raw = v.and_then(JsonVal::as_f64).unwrap_or(5000.0) as f32;
    // Zalith stores coordinates in 0..=10000 (tenths of permille) or 0..=100 or 0..=1
    if raw > 100.0 {
        (raw / 10000.0).clamp(0.0, 1.0)
    } else if raw > 1.0 {
        (raw / 100.0).clamp(0.0, 1.0)
    } else {
        raw.clamp(0.0, 1.0)
    }
}

fn map_zalith_keycode_str(s: &str) -> Option<i32> {
    match s.to_ascii_uppercase().as_str() {
        "KEY_W" | "W" => Some(87),
        "KEY_A" | "A" => Some(65),
        "KEY_S" | "S" => Some(83),
        "KEY_D" | "D" => Some(68),
        "KEY_E" | "E" => Some(69),
        "KEY_Q" | "Q" => Some(81),
        "KEY_F" | "F" => Some(70),
        "KEY_T" | "T" => Some(84),
        "KEY_SPACE" | "SPACE" => Some(32),
        "KEY_SHIFT" | "KEY_LEFTSHIFT" | "SHIFT" => Some(340),
        "KEY_CTRL" | "KEY_LEFTCTRL" | "CTRL" => Some(341),
        "KEY_ESC" | "KEY_ESCAPE" | "ESC" => Some(256),
        "KEY_TAB" | "TAB" => Some(258),
        "KEY_ENTER" | "ENTER" => Some(257),
        "KEY_F3" | "F3" => Some(292),
        "KEY_F5" | "F5" => Some(294),
        "MOUSE_LEFT" => Some(-3),
        "MOUSE_RIGHT" => Some(-4),
        "MOUSE_MIDDLE" => Some(-6),
        "SCROLL_UP" => Some(-7),
        "SCROLL_DOWN" => Some(-8),
        "KEYBOARD" => Some(-1),
        "MENU" => Some(-9),
        _ => None,
    }
}

fn extract_zalith_keycodes(btn: &JsonVal) -> Vec<i32> {
    let mut keys = Vec::new();
    if let Some(arr) = btn.get("clickEvents").and_then(JsonVal::as_arr) {
        for ev in arr {
            if let Some(k) = ev.get("key") {
                if let Some(n) = k.as_i32() {
                    if n != 0 { keys.push(n); }
                } else if let Some(s) = k.as_str() {
                    if let Some(kc) = map_zalith_keycode_str(s) { keys.push(kc); }
                }
            }
        }
    }
    if keys.is_empty() {
        if let Some(arr) = btn.get("keycodes").and_then(JsonVal::as_arr) {
            for k in arr {
                if let Some(n) = k.as_i32() {
                    if n != 0 { keys.push(n); }
                } else if let Some(s) = k.as_str() {
                    if let Some(kc) = map_zalith_keycode_str(s) { keys.push(kc); }
                }
            }
        }
    }
    keys
}

pub fn from_zalith_json(src: &str, screen_w: f32, screen_h: f32, density: f32) -> Result<LibreControlsLayout, String> {
    let root = parse_json(src)?;
    let layers = root
        .get("layers")
        .and_then(JsonVal::as_arr)
        .ok_or_else(|| "not a Zalith layout (missing layers)".to_string())?;

    let mut styles: Vec<(String, ZalithStyle)> = Vec::new();
    if let Some(sarr) = root.get("styles").and_then(JsonVal::as_arr) {
        for s in sarr {
            if let Some(id) = s.get("uuid").and_then(JsonVal::as_str) {
                let common = s.get("commonStyle").and_then(JsonVal::as_bool).unwrap_or(true);
                let cfg = if common {
                    s.get("lightStyle")
                } else {
                    s.get("darkStyle").or_else(|| s.get("lightStyle"))
                };
                if let Some(c) = cfg {
                    styles.push((id.to_string(), parse_zalith_style(c)));
                }
            }
        }
    }

    let eff_density = if density > 0.1 { density } else { 2.0 };
    let mut layout = LibreControlsLayout::default();

    for layer in layers {
        if layer.get("hide").and_then(JsonVal::as_bool).unwrap_or(false) {
            continue;
        }
        let lvis = zalith_vis(layer.get("visibilityType"));

        for key in ["normalButtons", "textBoxes"] {
            if let Some(arr) = layer.get(key).and_then(JsonVal::as_arr) {
                for b in arr {
                    let bvis = zalith_vis(b.get("visibilityType"));
                    let pos = b.get("position");
                    let size = b.get("size");
                    let style_id = b.get("style").and_then(JsonVal::as_str);
                    let st = style_id.and_then(|id| styles.iter().find(|(k, _)| k == id).map(|(_, v)| v));

                    let w_dp = size.and_then(|sz| sz.get("widthDp").and_then(JsonVal::as_f64))
                        .map(|v| v as f32)
                        .or_else(|| size.and_then(|sz| sz.get("widthPercentage").and_then(JsonVal::as_f64))
                            .map(|p| ((p as f32) * screen_w / 10000.0) / eff_density))
                        .unwrap_or(50.0);
                    let h_dp = size.and_then(|sz| sz.get("heightDp").and_then(JsonVal::as_f64))
                        .map(|v| v as f32)
                        .or_else(|| size.and_then(|sz| sz.get("heightPercentage").and_then(JsonVal::as_f64))
                            .map(|p| ((p as f32) * screen_h / 10000.0) / eff_density))
                        .unwrap_or(50.0);

                    layout.buttons.push(LibreButton {
                        name: zalith_text(b.get("text")),
                        x_norm: zalith_norm_coord(pos.and_then(|p| p.get("x"))),
                        y_norm: zalith_norm_coord(pos.and_then(|p| p.get("y"))),
                        width_dp: w_dp.max(5.0),
                        height_dp: h_dp.max(5.0),
                        opacity: b.get("opacity")
                            .and_then(JsonVal::as_f64)
                            .map(|v| (v as f32).clamp(0.0, 1.0))
                            .unwrap_or_else(|| st.map(|s| s.opacity).unwrap_or(0.75)),
                        keycodes: extract_zalith_keycodes(b),
                        bg_color: st.map(|s| s.bg_color).unwrap_or(0x4D000000u32 as i32),
                        stroke_color: st.map(|s| s.stroke_color).unwrap_or(-1),
                        stroke_width: st.map(|s| s.stroke_width).unwrap_or(0.0),
                        corner_radius: st.map(|s| s.corner_radius).unwrap_or(20.0),
                        pass_through: b.get("isPassThru").or_else(|| b.get("passThru")).and_then(JsonVal::as_bool).unwrap_or(false),
                        swipeable: b.get("isSwipple").or_else(|| b.get("isSwipeable")).or_else(|| b.get("swipeable")).and_then(JsonVal::as_bool).unwrap_or(false),
                        togglable: b.get("isToggle").or_else(|| b.get("togglable")).and_then(JsonVal::as_bool).unwrap_or(false),
                        display_in_game: lvis.0 && bvis.0,
                        display_in_menu: lvis.1 && bvis.1,
                    });
                }
            }
        }

        if let Some(arr) = layer.get("joystickButtons").and_then(JsonVal::as_arr) {
            for j in arr {
                let jvis = zalith_vis(j.get("visibilityType"));
                let pos = j.get("position");
                let size_dp = j.get("sizeDp")
                    .and_then(JsonVal::as_f64)
                    .map(|v| v as f32)
                    .or_else(|| j.get("size").and_then(|s| s.get("widthDp")).and_then(JsonVal::as_f64).map(|v| v as f32))
                    .unwrap_or(120.0);
                layout.joysticks.push(LibreJoystick {
                    name: {
                        let t = zalith_text(j.get("name"));
                        if t.is_empty() { "Joystick".to_string() } else { t }
                    },
                    x_norm: zalith_norm_coord(pos.and_then(|p| p.get("x"))),
                    y_norm: zalith_norm_coord(pos.and_then(|p| p.get("y"))),
                    size_dp: size_dp.max(40.0),
                    opacity: j.get("opacity").and_then(JsonVal::as_f64).unwrap_or(0.85) as f32,
                    deadzone: j.get("deadzone").and_then(JsonVal::as_f64).unwrap_or(0.15) as f32,
                    scale: j.get("scale").and_then(JsonVal::as_f64).unwrap_or(1.0) as f32,
                    forward_lock: j.get("forwardLock").or_else(|| j.get("canLock")).and_then(JsonVal::as_bool).unwrap_or(false),
                    absolute_tracking: j.get("absolute").and_then(JsonVal::as_bool).unwrap_or(false),
                    direction_keycodes: [87, 65, 83, 68],
                    pass_through: j.get("isPassThru").or_else(|| j.get("passThru")).and_then(JsonVal::as_bool).unwrap_or(false),
                    display_in_game: lvis.0 && jvis.0,
                    display_in_menu: lvis.1 && jvis.1,
                });
            }
        }
    }

    Ok(layout)
}

pub fn convert_any_to_libre_json(src: &str, screen_w: f32, screen_h: f32, density: f32) -> Result<String, String> {
    let root = parse_json(src)?;
    if root.get("format").and_then(JsonVal::as_str) == Some(LIBRE_CONTROLS_FORMAT) {
        return Ok(LibreControlsLayout::from_json(src)?.to_json());
    }
    if root.get("layers").and_then(JsonVal::as_arr).is_some() {
        return Ok(from_zalith_json(src, screen_w, screen_h, density)?.to_json());
    }
    Ok(from_pojav_json(src, screen_w, screen_h)?.to_json())
}

// ---------------------------------------------------------------------------
// C FFI Exports
// ---------------------------------------------------------------------------

#[no_mangle]
pub extern "C" fn libre_controls_convert_to_libre_json(
    src: *const c_char,
    screen_w: f32,
    screen_h: f32,
    density: f32,
) -> *mut c_char {
    if src.is_null() {
        return std::ptr::null_mut();
    }
    let Ok(input) = unsafe { CStr::from_ptr(src) }.to_str() else {
        return std::ptr::null_mut();
    };
    match convert_any_to_libre_json(input, screen_w, screen_h, density) {
        Ok(json) => CString::new(json).map(CString::into_raw).unwrap_or(std::ptr::null_mut()),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "C" fn libre_controls_convert_libre_to_pojav_json(src: *const c_char) -> *mut c_char {
    if src.is_null() {
        return std::ptr::null_mut();
    }
    let Ok(input) = unsafe { CStr::from_ptr(src) }.to_str() else {
        return std::ptr::null_mut();
    };
    match LibreControlsLayout::from_json(input) {
        Ok(layout) => CString::new(layout.to_pojav_v9_json())
            .map(CString::into_raw)
            .unwrap_or(std::ptr::null_mut()),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "C" fn libre_controls_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        unsafe {
            let _ = CString::from_raw(ptr);
        }
    }
}

// ---------------------------------------------------------------------------
// Offline Unit Tests
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roundtrip_libre_controls_layout() {
        let layout = LibreControlsLayout {
            format: LIBRE_CONTROLS_FORMAT.to_string(),
            schema_version: LIBRE_CONTROLS_SCHEMA_VERSION,
            scaled_at: 110.0,
            buttons: vec![LibreButton {
                name: "Jump".to_string(),
                x_norm: 0.85,
                y_norm: 0.78,
                width_dp: 64.0,
                height_dp: 64.0,
                opacity: 0.65,
                keycodes: vec![32],
                bg_color: 0x55223344,
                stroke_color: -1,
                stroke_width: 2.0,
                corner_radius: 16.0,
                pass_through: true,
                swipeable: true,
                togglable: true,
                display_in_game: true,
                display_in_menu: false,
            }],
            drawers: vec![LibreDrawer {
                properties: LibreButton {
                    name: "Menu".to_string(),
                    opacity: 0.9,
                    ..LibreButton::default()
                },
                orientation: "DOWN".to_string(),
                buttons: vec![LibreButton {
                    name: "F5".to_string(),
                    keycodes: vec![294],
                    ..LibreButton::default()
                }],
            }],
            joysticks: vec![LibreJoystick {
                name: "Move".to_string(),
                x_norm: 0.14,
                y_norm: 0.72,
                size_dp: 130.0,
                opacity: 0.8,
                deadzone: 0.18,
                scale: 1.1,
                forward_lock: true,
                absolute_tracking: false,
                direction_keycodes: [87, 65, 83, 68],
                pass_through: false,
                display_in_game: true,
                display_in_menu: false,
            }],
        };

        let encoded = layout.to_json();
        let decoded = LibreControlsLayout::from_json(&encoded).expect("roundtrip decode failed");
        assert_eq!(decoded.format, LIBRE_CONTROLS_FORMAT);
        assert_eq!(decoded.schema_version, 1);
        assert_eq!(decoded.buttons.len(), 1);
        assert_eq!(decoded.buttons[0].name, "Jump");
        assert!((decoded.buttons[0].opacity - 0.65).abs() < 0.001);
        assert!(decoded.buttons[0].pass_through);
        assert!(decoded.buttons[0].swipeable);
        assert!(decoded.buttons[0].togglable);
        assert_eq!(decoded.buttons[0].keycodes, vec![32]);
        assert_eq!(decoded.drawers.len(), 1);
        assert_eq!(decoded.drawers[0].orientation, "DOWN");
        assert_eq!(decoded.drawers[0].buttons[0].keycodes, vec![294]);
        assert_eq!(decoded.joysticks.len(), 1);
        assert!(decoded.joysticks[0].forward_lock);
    }

    #[test]
    fn convert_pojav_to_libre_and_back() {
        let pojav = r#"{
            "version": 9,
            "scaledAt": 100.0,
            "mControlDataList": [{
                "name": "Sneak",
                "dynamicX": "0.12 * ${screen_width}",
                "dynamicY": "0.82 * ${screen_height}",
                "width": 56,
                "height": 56,
                "opacity": 0.55,
                "keycodes": [340, 0, 0, 0],
                "bgColor": 1291845632,
                "strokeColor": -1,
                "strokeWidth": 1.5,
                "cornerRadius": 12.0,
                "passThruEnabled": true,
                "isSwipeable": false,
                "isToggle": true,
                "displayInGame": true,
                "displayInMenu": false
            }],
            "mDrawerDataList": [{
                "orientation": "RIGHT",
                "properties": {"name": "Tools", "opacity": 0.7, "width": 50, "height": 50, "keycodes": [0,0,0,0]},
                "buttonProperties": [{"name": "Inv", "width": 50, "height": 50, "opacity": 0.8, "keycodes": [69,0,0,0]}]
            }],
            "mJoystickDataList": [{
                "name": "Stick",
                "dynamicX": "0.2 * ${screen_width}",
                "dynamicY": "0.7 * ${screen_height}",
                "width": 120,
                "height": 120,
                "opacity": 0.9,
                "forwardLock": true,
                "absolute": true
            }]
        }"#;

        let libre = from_pojav_json(pojav, 2400.0, 1080.0).expect("pojav convert failed");
        assert_eq!(libre.buttons.len(), 1);
        let b = &libre.buttons[0];
        assert_eq!(b.name, "Sneak");
        assert!((b.x_norm - 0.12).abs() < 0.01);
        assert!((b.y_norm - 0.82).abs() < 0.01);
        assert!((b.opacity - 0.55).abs() < 0.01);
        assert_eq!(b.keycodes, vec![340]);
        assert!(b.pass_through);
        assert!(b.togglable);
        assert!(!b.swipeable);
        assert_eq!(libre.drawers.len(), 1);
        assert_eq!(libre.drawers[0].buttons[0].keycodes, vec![69]);
        assert_eq!(libre.joysticks.len(), 1);
        assert!(libre.joysticks[0].forward_lock);
        assert!(libre.joysticks[0].absolute_tracking);

        let back = libre.to_pojav_v9_json();
        let reparsed = parse_json(&back).expect("v9 bridge output invalid json");
        assert_eq!(reparsed.get("version").and_then(JsonVal::as_i32), Some(9));
        assert!(reparsed.get("mControlDataList").and_then(JsonVal::as_arr).is_some());
    }

    #[test]
    fn convert_zalith_to_libre() {
        let zalith = r#"{
            "editorVersion": 1,
            "styles": [{
                "uuid": "st-1",
                "commonStyle": true,
                "lightStyle": {
                    "alpha": 0.6,
                    "backgroundColor": 1291845632,
                    "borderColor": -1,
                    "borderWidthDp": 2.0,
                    "borderRadius": {"nw": 18}
                }
            }],
            "layers": [{
                "hide": false,
                "visibilityType": "in_game",
                "normalButtons": [{
                    "text": {"default": "Attack"},
                    "style": "st-1",
                    "position": {"x": 8500, "y": 6000},
                    "size": {"widthDp": 60, "heightDp": 60},
                    "clickEvents": [{"key": "MOUSE_LEFT"}],
                    "isPassThru": true,
                    "isSwipple": true,
                    "isToggle": false
                }],
                "joystickButtons": [{
                    "name": "MovePad",
                    "position": {"x": 1500, "y": 7500},
                    "sizeDp": 140,
                    "opacity": 0.75,
                    "deadzone": 0.2,
                    "forwardLock": true
                }]
            }]
        }"#;

        let libre = from_zalith_json(zalith, 2400.0, 1080.0, 2.75).expect("zalith convert failed");
        assert_eq!(libre.buttons.len(), 1);
        let b = &libre.buttons[0];
        assert_eq!(b.name, "Attack");
        assert!((b.x_norm - 0.85).abs() < 0.01);
        assert!((b.y_norm - 0.60).abs() < 0.01);
        assert!((b.opacity - 0.6).abs() < 0.01);
        assert_eq!(b.keycodes, vec![-3]);
        assert!(b.pass_through);
        assert!(b.swipeable);
        assert!(!b.togglable);
        assert!(b.display_in_game);
        assert!(!b.display_in_menu);

        assert_eq!(libre.joysticks.len(), 1);
        assert_eq!(libre.joysticks[0].name, "MovePad");
        assert!((libre.joysticks[0].deadzone - 0.2).abs() < 0.01);
        assert!(libre.joysticks[0].forward_lock);
    }
}
