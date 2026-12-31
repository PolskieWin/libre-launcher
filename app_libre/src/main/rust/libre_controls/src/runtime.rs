//! Zero-allocation Rust gameplay controls runtime & dynamic layout evaluator.
//! Replaces PojavLauncher's per-button Android Views, exp4j parser, and
//! polling JoystickView thread with a single deterministic native state machine.

use std::ffi::CStr;
use std::os::raw::c_char;
use std::sync::Mutex;

pub const MAX_CONTROLS: usize = 256;
pub const MAX_POINTERS: usize = 16;
pub const MAX_ACTIONS: usize = 64;
pub const FLOATS_PER_CTRL: usize = 10;
const MAX_EXPR_BYTES: usize = 1024;
const MAX_PARSE_DEPTH: usize = 32;

// Control kinds
pub const KIND_BUTTON: i32 = 0;
pub const KIND_DRAWER: i32 = 1;
pub const KIND_SUB_BUTTON: i32 = 2;
pub const KIND_JOYSTICK: i32 = 3;

// Control input flags
pub const FLAG_TOGGLE: u32 = 1 << 0;
pub const FLAG_PASSTHRU: u32 = 1 << 1;
pub const FLAG_SWIPEABLE: u32 = 1 << 2;
pub const FLAG_DISPLAY_IN_GAME: u32 = 1 << 3;
pub const FLAG_DISPLAY_IN_MENU: u32 = 1 << 4;
pub const FLAG_HIDEABLE: u32 = 1 << 5;
pub const FLAG_JOY_FORWARD_LOCK: u32 = 1 << 6;
pub const FLAG_JOY_ABSOLUTE: u32 = 1 << 7;

// Drawer orientations (matches ControlDrawerData.orientationToInt)
pub const ORIENT_DOWN: i32 = 0;
pub const ORIENT_LEFT: i32 = 1;
pub const ORIENT_UP: i32 = 2;
pub const ORIENT_RIGHT: i32 = 3;
pub const ORIENT_FREE: i32 = 4;

// Render state flags
pub const RFLAG_VISIBLE: i32 = 1 << 0;
pub const RFLAG_PRESSED: i32 = 1 << 1;
pub const RFLAG_TOGGLED: i32 = 1 << 2;
pub const RFLAG_IS_JOYSTICK: i32 = 1 << 3;
pub const RFLAG_IS_DRAWER: i32 = 1 << 4;
pub const RFLAG_DRAWER_OPEN: i32 = 1 << 5;
pub const RFLAG_JOY_LOCKED: i32 = 1 << 6;

// Output action types (stride 3 i32s: [action_type, code, value])
pub const OUT_KEY: i32 = 1;
pub const OUT_SPECIAL: i32 = 2;

// Touch result bitmask
pub const RESULT_CONSUMED: i32 = 1 << 16;
pub const RESULT_PASSTHROUGH: i32 = 1 << 17;
pub const RESULT_VISUAL_DIRTY: i32 = 1 << 18;

// Android MotionEvent masked actions
const ACTION_DOWN: i32 = 0;
const ACTION_UP: i32 = 1;
const ACTION_MOVE: i32 = 2;
const ACTION_CANCEL: i32 = 3;
const ACTION_POINTER_DOWN: i32 = 5;
const ACTION_POINTER_UP: i32 = 6;

// Android KeyEvent codes
const KEYCODE_A: i32 = 29;
const KEYCODE_D: i32 = 32;
const KEYCODE_S: i32 = 47;
const KEYCODE_W: i32 = 51;
const KEYCODE_CTRL_LEFT: i32 = 113;

// Virtual joystick defaults (matching original ControlJoystick)
const JOY_DEADZONE_PCT: i32 = 35;
const JOY_FORWARD_LOCK_DP: f32 = 60.0;
const JOY_KNOB_RATIO: f32 = 0.22;
const JOY_DIR_NONE: i32 = -1;
const JOY_DIR_EAST: i32 = 0;
const JOY_DIR_NE: i32 = 1;
const JOY_DIR_NORTH: i32 = 2;
const JOY_DIR_NW: i32 = 3;
const JOY_DIR_WEST: i32 = 4;
const JOY_DIR_SW: i32 = 5;
const JOY_DIR_SOUTH: i32 = 6;
const JOY_DIR_SE: i32 = 7;

// -------------------------------------------------------------
// Zero-allocation Dynamic Position Expression Evaluator
// -------------------------------------------------------------

#[derive(Clone, Copy)]
pub struct ExprEnv {
    pub screen_width: f32,
    pub screen_height: f32,
    pub width: f32,
    pub height: f32,
    pub margin: f32,
    pub preferred_scale: f32,
    pub density: f32,
}

struct ExprParser<'a> {
    src: &'a [u8],
    pos: usize,
    env: ExprEnv,
    depth: usize,
}

impl<'a> ExprParser<'a> {
    fn new(src: &'a [u8], env: ExprEnv) -> Self {
        Self {
            src,
            pos: 0,
            env,
            depth: 0,
        }
    }

    #[inline]
    fn skip_ws(&mut self) {
        while self.pos < self.src.len() {
            match self.src[self.pos] {
                b' ' | b'\t' | b'\r' | b'\n' => self.pos += 1,
                _ => break,
            }
        }
    }

    #[inline]
    fn peek(&mut self) -> Option<u8> {
        self.skip_ws();
        self.src.get(self.pos).copied()
    }

    fn parse_expr(&mut self) -> f32 {
        let mut lhs = self.parse_term();
        loop {
            match self.peek() {
                Some(b'+') => {
                    self.pos += 1;
                    lhs += self.parse_term();
                }
                Some(b'-') => {
                    self.pos += 1;
                    lhs -= self.parse_term();
                }
                _ => break,
            }
        }
        lhs
    }

    fn parse_term(&mut self) -> f32 {
        let mut lhs = self.parse_unary();
        loop {
            match self.peek() {
                Some(b'*') => {
                    self.pos += 1;
                    lhs *= self.parse_unary();
                }
                Some(b'/') => {
                    self.pos += 1;
                    let rhs = self.parse_unary();
                    lhs = if rhs.abs() < 1e-9 { 0.0 } else { lhs / rhs };
                }
                Some(b'%') => {
                    self.pos += 1;
                    let rhs = self.parse_unary();
                    lhs = if rhs.abs() < 1e-9 { 0.0 } else { lhs % rhs };
                }
                _ => break,
            }
        }
        lhs
    }

    fn parse_unary(&mut self) -> f32 {
        if self.depth >= MAX_PARSE_DEPTH {
            return 0.0;
        }
        match self.peek() {
            Some(b'+') => {
                self.pos += 1;
                self.depth += 1;
                let v = self.parse_unary();
                self.depth -= 1;
                v
            }
            Some(b'-') => {
                self.pos += 1;
                self.depth += 1;
                let v = -self.parse_unary();
                self.depth -= 1;
                v
            }
            _ => self.parse_primary(),
        }
    }

    fn parse_primary(&mut self) -> f32 {
        match self.peek() {
            Some(b'(') => {
                self.pos += 1;
                self.depth += 1;
                let v = if self.depth <= MAX_PARSE_DEPTH {
                    self.parse_expr()
                } else {
                    0.0
                };
                self.depth -= 1;
                if self.peek() == Some(b')') {
                    self.pos += 1;
                }
                v
            }
            Some(b'$') => self.parse_variable(),
            Some(b'0'..=b'9') | Some(b'.') => self.parse_number(),
            Some(b'a'..=b'z') | Some(b'A'..=b'Z') | Some(b'_') => self.parse_ident_or_func(),
            Some(_) => {
                self.pos += 1;
                0.0
            }
            None => 0.0,
        }
    }

    fn parse_variable(&mut self) -> f32 {
        // Consume '$'
        self.pos += 1;
        let braced = if self.pos < self.src.len() && self.src[self.pos] == b'{' {
            self.pos += 1;
            true
        } else {
            false
        };
        let start = self.pos;
        while self.pos < self.src.len() {
            let b = self.src[self.pos];
            if b.is_ascii_alphanumeric() || b == b'_' {
                self.pos += 1;
            } else {
                break;
            }
        }
        let name = &self.src[start..self.pos];
        if braced && self.pos < self.src.len() && self.src[self.pos] == b'}' {
            self.pos += 1;
        }
        match name {
            b"screen_width" => self.env.screen_width,
            b"screen_height" => self.env.screen_height,
            b"width" => self.env.width,
            b"height" => self.env.height,
            b"right" => self.env.screen_width - self.env.width,
            b"bottom" => self.env.screen_height - self.env.height,
            b"left" | b"top" => 0.0,
            b"margin" => self.env.margin,
            b"preferred_scale" => self.env.preferred_scale,
            _ => 0.0,
        }
    }

    fn parse_ident_or_func(&mut self) -> f32 {
        let start = self.pos;
        while self.pos < self.src.len() {
            let b = self.src[self.pos];
            if b.is_ascii_alphanumeric() || b == b'_' {
                self.pos += 1;
            } else {
                break;
            }
        }
        let name = &self.src[start..self.pos];
        if self.peek() != Some(b'(') {
            return 0.0;
        }
        // Consume '('
        self.pos += 1;
        if self.depth >= MAX_PARSE_DEPTH {
            return 0.0;
        }
        self.depth += 1;
        let a = self.parse_expr();
        let mut has_b = false;
        let mut b = 0.0f32;
        if self.peek() == Some(b',') {
            self.pos += 1;
            has_b = true;
            b = self.parse_expr();
        }
        if self.peek() == Some(b')') {
            self.pos += 1;
        }
        self.depth -= 1;

        let density = if self.env.density > 0.0 && self.env.density.is_finite() {
            self.env.density
        } else {
            1.0
        };
        match name {
            b"dp" | b"DP" => a / density,
            b"px" | b"PX" => a * density,
            b"abs" | b"ABS" => a.abs(),
            b"min" | b"MIN" => {
                if has_b {
                    a.min(b)
                } else {
                    a
                }
            }
            b"max" | b"MAX" => {
                if has_b {
                    a.max(b)
                } else {
                    a
                }
            }
            _ => a,
        }
    }

    fn parse_number(&mut self) -> f32 {
        let start = self.pos;
        let mut seen_dot = false;
        while self.pos < self.src.len() {
            let b = self.src[self.pos];
            if b.is_ascii_digit() {
                self.pos += 1;
            } else if b == b'.' && !seen_dot {
                seen_dot = true;
                self.pos += 1;
            } else {
                break;
            }
        }
        if self.pos < self.src.len() && (self.src[self.pos] == b'e' || self.src[self.pos] == b'E') {
            let exp_start = self.pos;
            self.pos += 1;
            if self.pos < self.src.len()
                && (self.src[self.pos] == b'+' || self.src[self.pos] == b'-')
            {
                self.pos += 1;
            }
            let digits_start = self.pos;
            while self.pos < self.src.len() && self.src[self.pos].is_ascii_digit() {
                self.pos += 1;
            }
            if self.pos == digits_start {
                self.pos = exp_start;
            }
        }
        match core::str::from_utf8(&self.src[start..self.pos]) {
            Ok(s) => s.parse::<f32>().unwrap_or(0.0),
            Err(_) => 0.0,
        }
    }
}

pub fn eval_dynamic_expr(expr: &str, env: ExprEnv) -> f32 {
    if expr.is_empty() {
        return 0.0;
    }
    let mut parser = ExprParser::new(expr.as_bytes(), env);
    let val = parser.parse_expr();
    if val.is_finite() {
        val
    } else {
        0.0
    }
}

// -------------------------------------------------------------
// Zero-allocation Runtime Controls Engine
// -------------------------------------------------------------

struct ActionWriter<'a> {
    buf: &'a mut [i32],
    max_actions: usize,
    count: usize,
}

impl<'a> ActionWriter<'a> {
    fn new(buf: &'a mut [i32], max_actions: usize) -> Self {
        let capped = max_actions.min(buf.len() / 3).min(MAX_ACTIONS);
        Self {
            buf,
            max_actions: capped,
            count: 0,
        }
    }

    #[inline]
    fn push(&mut self, action_type: i32, code: i32, value: i32) {
        if self.count >= self.max_actions {
            return;
        }
        let base = self.count * 3;
        self.buf[base] = action_type;
        self.buf[base + 1] = code;
        self.buf[base + 2] = value;
        self.count += 1;
    }

    #[inline]
    fn emit_key(&mut self, keycode: i32, is_down: bool) {
        if keycode == 0 {
            return;
        }
        let value = if is_down { 1 } else { 0 };
        if keycode > 0 {
            self.push(OUT_KEY, keycode, value);
        } else {
            self.push(OUT_SPECIAL, keycode, value);
        }
    }

    #[inline]
    fn emit_keys(&mut self, keycodes: &[i32; 4], is_down: bool) {
        for &kc in keycodes.iter() {
            if kc != 0 {
                self.emit_key(kc, is_down);
            }
        }
    }
}

#[derive(Clone, Copy)]
struct ExprBuf {
    bytes: [u8; MAX_EXPR_BYTES],
    len: u16,
}

impl ExprBuf {
    const fn empty() -> Self {
        Self {
            bytes: [0u8; MAX_EXPR_BYTES],
            len: 0,
        }
    }

    fn from_str(s: &str) -> Self {
        let mut out = Self::empty();
        let src = s.as_bytes();
        let n = src.len().min(MAX_EXPR_BYTES);
        out.bytes[..n].copy_from_slice(&src[..n]);
        out.len = n as u16;
        out
    }

    #[inline]
    fn as_str(&self) -> &str {
        core::str::from_utf8(&self.bytes[..self.len as usize]).unwrap_or("")
    }
}

#[derive(Clone, Copy)]
struct ControlSlot {
    kind: i32,
    flags: u32,
    parent_drawer: i32,
    drawer_orient: i32,
    width_px: f32,
    height_px: f32,
    layout_width_px: f32,
    layout_height_px: f32,
    corner_radius_pct: f32,
    corner_radius_px: f32,
    keycodes: [i32; 4],
    dyn_x: ExprBuf,
    dyn_y: ExprBuf,
    left: f32,
    top: f32,
    right: f32,
    bottom: f32,
    visible: bool,
    drawer_open: bool,
    toggled: bool,
    press_count: u8,
    // Joystick runtime state
    base_cx: f32,
    base_cy: f32,
    knob_x: f32,
    knob_y: f32,
    joy_radius: f32,
    joy_dir: i32,
    joy_locked: bool,
    joy_pointer_id: i32,
}

impl ControlSlot {
    const fn empty() -> Self {
        Self {
            kind: KIND_BUTTON,
            flags: 0,
            parent_drawer: -1,
            drawer_orient: ORIENT_FREE,
            width_px: 0.0,
            height_px: 0.0,
            layout_width_px: 0.0,
            layout_height_px: 0.0,
            corner_radius_pct: 0.0,
            corner_radius_px: 0.0,
            keycodes: [0; 4],
            dyn_x: ExprBuf::empty(),
            dyn_y: ExprBuf::empty(),
            left: 0.0,
            top: 0.0,
            right: 0.0,
            bottom: 0.0,
            visible: false,
            drawer_open: false,
            toggled: false,
            press_count: 0,
            base_cx: 0.0,
            base_cy: 0.0,
            knob_x: 0.0,
            knob_y: 0.0,
            joy_radius: 0.0,
            joy_dir: JOY_DIR_NONE,
            joy_locked: false,
            joy_pointer_id: -1,
        }
    }

    #[inline]
    fn contains(&self, x: f32, y: f32) -> bool {
        x >= self.left && x <= self.right && y >= self.top && y <= self.bottom
    }

    #[inline]
    fn is_toggle(&self) -> bool {
        (self.flags & FLAG_TOGGLE) != 0
    }

    #[inline]
    fn is_passthru(&self) -> bool {
        (self.flags & FLAG_PASSTHRU) != 0
    }

    #[inline]
    fn is_swipeable(&self) -> bool {
        (self.flags & FLAG_SWIPEABLE) != 0
    }

    #[inline]
    fn render_flags(&self) -> i32 {
        let mut rf = 0;
        if self.visible {
            rf |= RFLAG_VISIBLE;
        }
        if self.press_count > 0 {
            rf |= RFLAG_PRESSED;
        }
        if self.toggled {
            rf |= RFLAG_TOGGLED;
        }
        if self.kind == KIND_JOYSTICK {
            rf |= RFLAG_IS_JOYSTICK;
        }
        if self.kind == KIND_DRAWER {
            rf |= RFLAG_IS_DRAWER;
            if self.drawer_open {
                rf |= RFLAG_DRAWER_OPEN;
            }
        }
        if self.joy_locked {
            rf |= RFLAG_JOY_LOCKED;
        }
        rf
    }
}

#[derive(Clone, Copy)]
struct PointerSlot {
    active: bool,
    pointer_id: i32,
    ctrl_idx: i32,
    swipe_origin: bool,
}

impl PointerSlot {
    const fn empty() -> Self {
        Self {
            active: false,
            pointer_id: -1,
            ctrl_idx: -1,
            swipe_origin: false,
        }
    }
}

pub struct RuntimeControls {
    controls: [ControlSlot; MAX_CONTROLS],
    count: usize,
    pointers: [PointerSlot; MAX_POINTERS],
    controls_visible: bool,
    is_grabbing: bool,
}

impl RuntimeControls {
    pub const fn new() -> Self {
        Self {
            controls: [ControlSlot::empty(); MAX_CONTROLS],
            count: 0,
            pointers: [PointerSlot::empty(); MAX_POINTERS],
            controls_visible: false,
            is_grabbing: false,
        }
    }

    pub fn clear(&mut self) {
        for i in 0..self.count {
            self.controls[i] = ControlSlot::empty();
        }
        self.count = 0;
        for p in self.pointers.iter_mut() {
            *p = PointerSlot::empty();
        }
        self.controls_visible = false;
        self.is_grabbing = false;
    }

    #[allow(clippy::too_many_arguments)]
    pub fn add_control(
        &mut self,
        kind: i32,
        flags: u32,
        parent_drawer: i32,
        drawer_orient: i32,
        width_px: f32,
        height_px: f32,
        corner_radius_pct: f32,
        keycodes: [i32; 4],
        dyn_x: &str,
        dyn_y: &str,
    ) -> i32 {
        if self.count >= MAX_CONTROLS {
            return -1;
        }
        let idx = self.count;
        let mut slot = ControlSlot::empty();
        slot.kind = kind;
        slot.flags = flags;
        slot.parent_drawer = parent_drawer;
        slot.drawer_orient = drawer_orient;
        slot.width_px = if width_px.is_finite() { width_px.max(0.0) } else { 0.0 };
        slot.height_px = if height_px.is_finite() { height_px.max(0.0) } else { 0.0 };
        slot.layout_width_px = slot.width_px;
        slot.layout_height_px = slot.height_px;
        slot.corner_radius_pct = if corner_radius_pct.is_finite() {
            corner_radius_pct.clamp(0.0, 100.0)
        } else {
            0.0
        };
        slot.keycodes = keycodes;
        slot.dyn_x = ExprBuf::from_str(dyn_x);
        slot.dyn_y = ExprBuf::from_str(dyn_y);
        self.controls[idx] = slot;
        self.count += 1;
        idx as i32
    }

    #[inline]
    pub fn count(&self) -> usize {
        self.count
    }

    pub fn layout(
        &mut self,
        screen_w: f32,
        screen_h: f32,
        density: f32,
        margin_px: f32,
        pref_button_size: f32,
    ) {
        let safe_density = if density > 0.0 && density.is_finite() {
            density
        } else {
            1.0
        };
        let mut drawer_sub_counts = [0usize; MAX_CONTROLS];

        // Pass 1: evaluate top-level controls (and FREE sub-buttons)
        for i in 0..self.count {
            let slot = self.controls[i];
            if slot.kind == KIND_SUB_BUTTON
                && slot.parent_drawer >= 0
                && (slot.parent_drawer as usize) < self.count
                && slot.drawer_orient != ORIENT_FREE
            {
                continue;
            }
            let env = ExprEnv {
                screen_width: screen_w,
                screen_height: screen_h,
                width: slot.width_px,
                height: slot.height_px,
                margin: margin_px,
                preferred_scale: pref_button_size,
                density: safe_density,
            };
            let x = eval_dynamic_expr(slot.dyn_x.as_str(), env);
            let y = eval_dynamic_expr(slot.dyn_y.as_str(), env);
            let c = &mut self.controls[i];
            c.layout_width_px = c.width_px;
            c.layout_height_px = c.height_px;
            c.left = x;
            c.top = y;
            c.right = x + c.layout_width_px;
            c.bottom = y + c.layout_height_px;
            c.corner_radius_px = Self::compute_corner_radius(
                c.layout_width_px,
                c.layout_height_px,
                c.corner_radius_pct,
            );
            if c.kind == KIND_JOYSTICK {
                let cx = c.left + c.layout_width_px * 0.5;
                let cy = c.top + c.layout_height_px * 0.5;
                let r = (c.layout_width_px.min(c.layout_height_px) * 0.5).max(1.0);
                c.base_cx = cx;
                c.base_cy = cy;
                c.joy_radius = r;
                if c.joy_pointer_id == -1 {
                    c.knob_x = cx;
                    c.knob_y = cy;
                }
            }
        }

        // Pass 2: align non-FREE drawer sub-buttons relative to parent drawer
        for i in 0..self.count {
            if self.controls[i].kind != KIND_SUB_BUTTON {
                continue;
            }
            let p_idx_i32 = self.controls[i].parent_drawer;
            if p_idx_i32 < 0 || (p_idx_i32 as usize) >= self.count {
                continue;
            }
            let orient = self.controls[i].drawer_orient;
            if orient == ORIENT_FREE {
                continue;
            }
            let p_idx = p_idx_i32 as usize;
            let parent = self.controls[p_idx];
            let ord = drawer_sub_counts[p_idx] + 1;
            drawer_sub_counts[p_idx] = ord;
            let step_x = (parent.layout_width_px + margin_px) * (ord as f32);
            let step_y = (parent.layout_height_px + margin_px) * (ord as f32);
            let (x, y) = match orient {
                ORIENT_RIGHT => (parent.left + step_x, parent.top),
                ORIENT_LEFT => (parent.left - step_x, parent.top),
                ORIENT_UP => (parent.left, parent.top - step_y),
                ORIENT_DOWN => (parent.left, parent.top + step_y),
                _ => (parent.left, parent.top),
            };
            let c = &mut self.controls[i];
            c.layout_width_px = parent.layout_width_px;
            c.layout_height_px = parent.layout_height_px;
            c.left = x;
            c.top = y;
            c.right = x + c.layout_width_px;
            c.bottom = y + c.layout_height_px;
            c.corner_radius_px = Self::compute_corner_radius(
                c.layout_width_px,
                c.layout_height_px,
                c.corner_radius_pct,
            );
        }
    }

    #[inline]
    fn compute_corner_radius(w: f32, h: f32, pct: f32) -> f32 {
        let base = if h > 0.0 { h } else { w };
        if base <= 0.0 {
            0.0
        } else {
            (base * 0.5) * (pct / 100.0)
        }
    }

    #[inline]
    fn should_show_top_level(&self, slot: &ControlSlot) -> bool {
        let hideable = (slot.flags & FLAG_HIDEABLE) != 0;
        if !hideable {
            return true;
        }
        let in_game = (slot.flags & FLAG_DISPLAY_IN_GAME) != 0;
        let in_menu = (slot.flags & FLAG_DISPLAY_IN_MENU) != 0;
        let mode_ok = (in_game && self.is_grabbing) || (in_menu && !self.is_grabbing);
        mode_ok && self.controls_visible
    }

    pub fn set_visibility(
        &mut self,
        controls_visible: bool,
        is_grabbing: bool,
        out_actions: &mut [i32],
        max_actions: usize,
    ) -> i32 {
        self.controls_visible = controls_visible;
        self.is_grabbing = is_grabbing;
        let mut writer = ActionWriter::new(out_actions, max_actions);

        for i in 0..self.count {
            let new_vis = if self.controls[i].kind == KIND_SUB_BUTTON {
                let p_idx = self.controls[i].parent_drawer;
                if p_idx >= 0 && (p_idx as usize) < self.count {
                    let parent = self.controls[p_idx as usize];
                    parent.visible && parent.drawer_open
                } else {
                    self.should_show_top_level(&self.controls[i])
                }
            } else {
                self.should_show_top_level(&self.controls[i])
            };
            let was_vis = self.controls[i].visible;
            self.controls[i].visible = new_vis;
            if was_vis && !new_vis {
                self.release_control_if_hidden(i, &mut writer);
            }
        }
        writer.count as i32
    }

    fn release_control_if_hidden(&mut self, idx: usize, writer: &mut ActionWriter<'_>) {
        // Clear any pointers targeting this control
        for p in self.pointers.iter_mut() {
            if p.active && p.ctrl_idx == idx as i32 {
                *p = PointerSlot::empty();
            }
        }
        let c = &mut self.controls[idx];
        if c.kind == KIND_JOYSTICK {
            if c.joy_dir != JOY_DIR_NONE || c.joy_locked || c.joy_pointer_id != -1 {
                let old_dir = c.joy_dir;
                let was_locked = c.joy_locked;
                c.joy_dir = JOY_DIR_NONE;
                c.joy_locked = false;
                c.joy_pointer_id = -1;
                c.knob_x = c.base_cx;
                c.knob_y = c.base_cy;
                if was_locked {
                    writer.emit_key(KEYCODE_CTRL_LEFT, false);
                }
                emit_joystick_diff(old_dir, JOY_DIR_NONE, writer);
            }
            c.press_count = 0;
            return;
        }
        if c.press_count > 0 {
            c.press_count = 0;
            if c.kind != KIND_DRAWER && !c.is_toggle() {
                let keys = c.keycodes;
                writer.emit_keys(&keys, false);
            }
        }
    }

    pub fn release_all(&mut self, out_actions: &mut [i32], max_actions: usize) -> i32 {
        let mut writer = ActionWriter::new(out_actions, max_actions);
        for p in self.pointers.iter_mut() {
            *p = PointerSlot::empty();
        }
        for i in 0..self.count {
            let c = &mut self.controls[i];
            if c.kind == KIND_JOYSTICK {
                let old_dir = c.joy_dir;
                let was_locked = c.joy_locked;
                c.joy_dir = JOY_DIR_NONE;
                c.joy_locked = false;
                c.joy_pointer_id = -1;
                c.press_count = 0;
                c.knob_x = c.base_cx;
                c.knob_y = c.base_cy;
                if was_locked {
                    writer.emit_key(KEYCODE_CTRL_LEFT, false);
                }
                emit_joystick_diff(old_dir, JOY_DIR_NONE, &mut writer);
            } else if c.press_count > 0 {
                c.press_count = 0;
                if c.kind != KIND_DRAWER && !c.is_toggle() {
                    let keys = c.keycodes;
                    writer.emit_keys(&keys, false);
                }
            }
        }
        writer.count as i32
    }

    #[inline]
    fn hit_test(&self, x: f32, y: f32, swipeable_only: bool) -> i32 {
        for i in (0..self.count).rev() {
            let c = &self.controls[i];
            if !c.visible {
                continue;
            }
            if swipeable_only && !c.is_swipeable() {
                continue;
            }
            if c.contains(x, y) {
                return i as i32;
            }
        }
        -1
    }

    #[inline]
    fn find_pointer(&self, pointer_id: i32) -> Option<usize> {
        self.pointers
            .iter()
            .position(|p| p.active && p.pointer_id == pointer_id)
    }

    #[inline]
    fn alloc_pointer(&mut self, pointer_id: i32) -> Option<usize> {
        if let Some(pos) = self.find_pointer(pointer_id) {
            return Some(pos);
        }
        self.pointers.iter().position(|p| !p.active)
    }

    fn press_control(
        &mut self,
        idx: usize,
        writer: &mut ActionWriter<'_>,
        visual_dirty: &mut bool,
    ) {
        let c = &mut self.controls[idx];
        let prev = c.press_count;
        c.press_count = c.press_count.saturating_add(1);
        if prev == 0 {
            *visual_dirty = true;
            if c.kind != KIND_DRAWER && c.kind != KIND_JOYSTICK && !c.is_toggle() {
                let keys = c.keycodes;
                writer.emit_keys(&keys, true);
            }
        }
    }

    fn release_control(
        &mut self,
        idx: usize,
        is_cancel: bool,
        writer: &mut ActionWriter<'_>,
        visual_dirty: &mut bool,
    ) {
        let kind = self.controls[idx].kind;
        let is_toggle = self.controls[idx].is_toggle();
        let prev = self.controls[idx].press_count;
        if prev == 0 {
            return;
        }
        let next = prev - 1;
        self.controls[idx].press_count = next;
        if next != 0 {
            return;
        }
        *visual_dirty = true;

        if kind == KIND_DRAWER {
            if !is_cancel {
                let new_open = !self.controls[idx].drawer_open;
                self.controls[idx].drawer_open = new_open;
                let parent_visible = self.controls[idx].visible;
                let drawer_i32 = idx as i32;
                for s in 0..self.count {
                    if self.controls[s].kind == KIND_SUB_BUTTON
                        && self.controls[s].parent_drawer == drawer_i32
                    {
                        let show = new_open && parent_visible;
                        let was_vis = self.controls[s].visible;
                        self.controls[s].visible = show;
                        if was_vis && !show {
                            self.release_control_if_hidden(s, writer);
                        }
                    }
                }
            }
            return;
        }

        if is_toggle {
            if !is_cancel {
                let c = &mut self.controls[idx];
                c.toggled = !c.toggled;
                let now_on = c.toggled;
                let keys = c.keycodes;
                writer.emit_keys(&keys, now_on);
            }
            return;
        }

        let keys = self.controls[idx].keycodes;
        writer.emit_keys(&keys, false);
    }

    fn update_joystick_position(
        &mut self,
        idx: usize,
        x: f32,
        y: f32,
        density: f32,
        writer: &mut ActionWriter<'_>,
        visual_dirty: &mut bool,
    ) {
        let c = &mut self.controls[idx];
        let r = c.joy_radius.max(1.0);
        let dx = x - c.base_cx;
        let dy = y - c.base_cy;
        let dist = (dx * dx + dy * dy).sqrt();
        let clamped_dist = dist.min(r);
        let visual_max = (r * (1.0 - JOY_KNOB_RATIO)).max(0.0);
        let visual_dist = dist.min(visual_max);
        let (new_kx, new_ky) = if dist > 1e-4 {
            let scale = visual_dist / dist;
            (c.base_cx + dx * scale, c.base_cy + dy * scale)
        } else {
            (c.base_cx, c.base_cy)
        };

        if (new_kx - c.knob_x).abs() >= 0.75 || (new_ky - c.knob_y).abs() >= 0.75 {
            c.knob_x = new_kx;
            c.knob_y = new_ky;
            *visual_dirty = true;
        }

        let strength_pct = ((clamped_dist / r) * 100.0) as i32;
        let safe_density = if density > 0.0 && density.is_finite() {
            density
        } else {
            1.0
        };
        let lock_enabled = (c.flags & FLAG_JOY_FORWARD_LOCK) != 0;
        let lock_dist = JOY_FORWARD_LOCK_DP * safe_density;

        if lock_enabled && (c.base_cy - y) >= lock_dist {
            if !c.joy_locked {
                c.joy_locked = true;
                *visual_dirty = true;
                writer.emit_key(KEYCODE_CTRL_LEFT, true);
            }
            let old_dir = c.joy_dir;
            c.joy_dir = JOY_DIR_NORTH;
            if old_dir != JOY_DIR_NORTH {
                *visual_dirty = true;
                emit_joystick_diff(old_dir, JOY_DIR_NORTH, writer);
            }
            return;
        }

        if c.joy_locked {
            // Dragging back below center unlocks forward-lock cleanly.
            c.joy_locked = false;
            *visual_dirty = true;
            writer.emit_key(KEYCODE_CTRL_LEFT, false);
        }

        let new_dir = if strength_pct <= JOY_DEADZONE_PCT {
            JOY_DIR_NONE
        } else {
            // Screen Y points down; negate dy so 90 deg = North (up).
            let angle_deg = (-dy).atan2(dx).to_degrees();
            let norm = ((angle_deg % 360.0) + 360.0) % 360.0;
            (((norm + 22.5) / 45.0) as i32) % 8
        };

        if new_dir != c.joy_dir {
            let old_dir = c.joy_dir;
            c.joy_dir = new_dir;
            *visual_dirty = true;
            emit_joystick_diff(old_dir, new_dir, writer);
        }
    }

    pub fn on_touch(
        &mut self,
        pointer_id: i32,
        action: i32,
        x: f32,
        y: f32,
        density: f32,
        out_actions: &mut [i32],
        max_actions: usize,
    ) -> i32 {
        let mut writer = ActionWriter::new(out_actions, max_actions);
        let consumed: bool;
        let mut passthrough = false;
        let mut visual_dirty = false;
        let action_masked = action & 0xff;

        match action_masked {
            ACTION_DOWN | ACTION_POINTER_DOWN => {
                let hit_idx = self.hit_test(x, y, false);
                if hit_idx < 0 {
                    return 0;
                }
                let idx = hit_idx as usize;
                let slot_pos = match self.alloc_pointer(pointer_id) {
                    Some(p) => p,
                    None => return 0,
                };
                consumed = true;
                passthrough = self.controls[idx].is_passthru();
                let kind = self.controls[idx].kind;

                self.pointers[slot_pos] = PointerSlot {
                    active: true,
                    pointer_id,
                    ctrl_idx: hit_idx,
                    swipe_origin: self.controls[idx].is_swipeable() && kind != KIND_JOYSTICK,
                };

                if kind == KIND_JOYSTICK {
                    let c = &mut self.controls[idx];
                    // If a previous finger already owns this joystick, ignore extra finger.
                    if c.joy_pointer_id != -1 && c.joy_pointer_id != pointer_id {
                        self.pointers[slot_pos] = PointerSlot::empty();
                        return RESULT_CONSUMED;
                    }
                    // Next touch down on a forward-locked joystick unlocks cleanly.
                    if c.joy_locked {
                        c.joy_locked = false;
                        writer.emit_key(KEYCODE_CTRL_LEFT, false);
                        if c.joy_dir != JOY_DIR_NONE {
                            let old = c.joy_dir;
                            c.joy_dir = JOY_DIR_NONE;
                            emit_joystick_diff(old, JOY_DIR_NONE, &mut writer);
                        }
                    }
                    c.joy_pointer_id = pointer_id;
                    c.press_count = 1;
                    let fixed = (c.flags & FLAG_JOY_ABSOLUTE) != 0;
                    let r = (c.layout_width_px.min(c.layout_height_px) * 0.5).max(1.0);
                    c.joy_radius = r;
                    if fixed {
                        c.base_cx = c.left + c.layout_width_px * 0.5;
                        c.base_cy = c.top + c.layout_height_px * 0.5;
                    } else {
                        let min_cx = (c.left + r).min(c.left + c.layout_width_px * 0.5);
                        let max_cx = (c.right - r).max(c.left + c.layout_width_px * 0.5);
                        let min_cy = (c.top + r).min(c.top + c.layout_height_px * 0.5);
                        let max_cy = (c.bottom - r).max(c.top + c.layout_height_px * 0.5);
                        c.base_cx = x.clamp(min_cx, max_cx);
                        c.base_cy = y.clamp(min_cy, max_cy);
                    }
                    c.knob_x = c.base_cx;
                    c.knob_y = c.base_cy;
                    visual_dirty = true;
                    self.update_joystick_position(idx, x, y, density, &mut writer, &mut visual_dirty);
                } else {
                    self.press_control(idx, &mut writer, &mut visual_dirty);
                }
            }
            ACTION_MOVE => {
                let slot_pos = match self.find_pointer(pointer_id) {
                    Some(p) => p,
                    None => return 0,
                };
                consumed = true;
                let cur_idx_i32 = self.pointers[slot_pos].ctrl_idx;
                let swipe_origin = self.pointers[slot_pos].swipe_origin;
                if cur_idx_i32 >= 0 {
                    let cur_idx = cur_idx_i32 as usize;
                    passthrough = self.controls[cur_idx].is_passthru();
                    if self.controls[cur_idx].kind == KIND_JOYSTICK {
                        self.update_joystick_position(
                            cur_idx,
                            x,
                            y,
                            density,
                            &mut writer,
                            &mut visual_dirty,
                        );
                    } else if swipe_origin {
                        // Fast path: still inside the same swipeable button -> zero redraw, zero key churn.
                        if !self.controls[cur_idx].contains(x, y) {
                            let new_idx_i32 = self.hit_test(x, y, true);
                            if new_idx_i32 != cur_idx_i32 {
                                self.release_control(cur_idx, false, &mut writer, &mut visual_dirty);
                                self.pointers[slot_pos].ctrl_idx = new_idx_i32;
                                if new_idx_i32 >= 0 {
                                    self.press_control(
                                        new_idx_i32 as usize,
                                        &mut writer,
                                        &mut visual_dirty,
                                    );
                                }
                            }
                        }
                    }
                    // Non-swipeable held button MOVE -> visual_dirty stays false (zero redraw!).
                } else if swipe_origin {
                    let new_idx_i32 = self.hit_test(x, y, true);
                    if new_idx_i32 >= 0 {
                        self.pointers[slot_pos].ctrl_idx = new_idx_i32;
                        self.press_control(
                            new_idx_i32 as usize,
                            &mut writer,
                            &mut visual_dirty,
                        );
                    }
                }
            }
            ACTION_UP | ACTION_POINTER_UP | ACTION_CANCEL => {
                let is_cancel = action_masked == ACTION_CANCEL;
                let slot_pos = match self.find_pointer(pointer_id) {
                    Some(p) => p,
                    None => return 0,
                };
                consumed = true;
                let cur_idx_i32 = self.pointers[slot_pos].ctrl_idx;
                self.pointers[slot_pos] = PointerSlot::empty();
                if cur_idx_i32 >= 0 {
                    let cur_idx = cur_idx_i32 as usize;
                    passthrough = self.controls[cur_idx].is_passthru();
                    if self.controls[cur_idx].kind == KIND_JOYSTICK {
                        let c = &mut self.controls[cur_idx];
                        c.joy_pointer_id = -1;
                        c.press_count = 0;
                        if c.joy_locked && !is_cancel {
                            // Keep forward-lock active after lift; keep knob centered at lock apex inside ring.
                            c.knob_x = c.base_cx;
                            c.knob_y = c.base_cy - (c.joy_radius * (1.0 - JOY_KNOB_RATIO)).max(0.0);
                            visual_dirty = true;
                        } else {
                            let old_dir = c.joy_dir;
                            let was_locked = c.joy_locked;
                            c.joy_locked = false;
                            c.joy_dir = JOY_DIR_NONE;
                            c.base_cx = c.left + c.layout_width_px * 0.5;
                            c.base_cy = c.top + c.layout_height_px * 0.5;
                            c.knob_x = c.base_cx;
                            c.knob_y = c.base_cy;
                            visual_dirty = true;
                            if was_locked {
                                writer.emit_key(KEYCODE_CTRL_LEFT, false);
                            }
                            emit_joystick_diff(old_dir, JOY_DIR_NONE, &mut writer);
                        }
                    } else {
                        self.release_control(cur_idx, is_cancel, &mut writer, &mut visual_dirty);
                    }
                }
            }
            _ => return 0,
        }

        let mut result = (writer.count as i32) & 0xff;
        if consumed {
            result |= RESULT_CONSUMED;
        }
        if passthrough {
            result |= RESULT_PASSTHROUGH;
        }
        if visual_dirty {
            result |= RESULT_VISUAL_DIRTY;
        }
        result
    }

    pub fn copy_render_state(&self, out_floats: &mut [f32], out_ints: &mut [i32]) -> usize {
        let max_by_f = out_floats.len() / FLOATS_PER_CTRL;
        let n = self.count.min(max_by_f).min(out_ints.len());
        for i in 0..n {
            let c = &self.controls[i];
            let b = i * FLOATS_PER_CTRL;
            out_floats[b] = c.left;
            out_floats[b + 1] = c.top;
            out_floats[b + 2] = c.right;
            out_floats[b + 3] = c.bottom;
            out_floats[b + 4] = c.corner_radius_px;
            out_floats[b + 5] = c.base_cx;
            out_floats[b + 6] = c.base_cy;
            out_floats[b + 7] = c.knob_x;
            out_floats[b + 8] = c.knob_y;
            out_floats[b + 9] = c.joy_radius;
            out_ints[i] = c.render_flags();
        }
        n
    }
}

#[inline]
fn dir_wasd(dir: i32) -> (bool, bool, bool, bool) {
    let w = dir == JOY_DIR_NORTH || dir == JOY_DIR_NE || dir == JOY_DIR_NW;
    let s = dir == JOY_DIR_SOUTH || dir == JOY_DIR_SE || dir == JOY_DIR_SW;
    let a = dir == JOY_DIR_WEST || dir == JOY_DIR_NW || dir == JOY_DIR_SW;
    let d = dir == JOY_DIR_EAST || dir == JOY_DIR_NE || dir == JOY_DIR_SE;
    (w, s, a, d)
}

#[inline]
fn emit_joystick_diff(old_dir: i32, new_dir: i32, writer: &mut ActionWriter<'_>) {
    let (ow, os, oa, od) = dir_wasd(old_dir);
    let (nw, ns, na, nd) = dir_wasd(new_dir);
    if ow && !nw {
        writer.emit_key(KEYCODE_W, false);
    }
    if os && !ns {
        writer.emit_key(KEYCODE_S, false);
    }
    if oa && !na {
        writer.emit_key(KEYCODE_A, false);
    }
    if od && !nd {
        writer.emit_key(KEYCODE_D, false);
    }
    if !ow && nw {
        writer.emit_key(KEYCODE_W, true);
    }
    if !os && ns {
        writer.emit_key(KEYCODE_S, true);
    }
    if !oa && na {
        writer.emit_key(KEYCODE_A, true);
    }
    if !od && nd {
        writer.emit_key(KEYCODE_D, true);
    }
}

static RUNTIME: Mutex<RuntimeControls> = Mutex::new(RuntimeControls::new());

unsafe fn cstr_or_empty<'a>(ptr: *const c_char) -> &'a str {
    if ptr.is_null() {
        ""
    } else {
        CStr::from_ptr(ptr).to_str().unwrap_or("")
    }
}

// -------------------------------------------------------------
// C ABI Exports
// -------------------------------------------------------------

#[no_mangle]
pub extern "C" fn libre_controls_eval_expr(
    expr: *const c_char,
    screen_w: f32,
    screen_h: f32,
    width: f32,
    height: f32,
    margin: f32,
    pref_scale: f32,
    density: f32,
) -> f32 {
    let s = unsafe { cstr_or_empty(expr) };
    eval_dynamic_expr(
        s,
        ExprEnv {
            screen_width: screen_w,
            screen_height: screen_h,
            width,
            height,
            margin,
            preferred_scale: pref_scale,
            density,
        },
    )
}

#[no_mangle]
pub extern "C" fn libre_controls_rt_clear() {
    if let Ok(mut rt) = RUNTIME.lock() {
        rt.clear();
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "C" fn libre_controls_rt_add_control(
    kind: i32,
    flags: u32,
    parent_drawer: i32,
    drawer_orient: i32,
    width_px: f32,
    height_px: f32,
    corner_radius_pct: f32,
    k0: i32,
    k1: i32,
    k2: i32,
    k3: i32,
    dyn_x: *const c_char,
    dyn_y: *const c_char,
) -> i32 {
    let dx = unsafe { cstr_or_empty(dyn_x) };
    let dy = unsafe { cstr_or_empty(dyn_y) };
    if let Ok(mut rt) = RUNTIME.lock() {
        rt.add_control(
            kind,
            flags,
            parent_drawer,
            drawer_orient,
            width_px,
            height_px,
            corner_radius_pct,
            [k0, k1, k2, k3],
            dx,
            dy,
        )
    } else {
        -1
    }
}

#[no_mangle]
pub extern "C" fn libre_controls_rt_layout(
    screen_w: f32,
    screen_h: f32,
    density: f32,
    margin_px: f32,
    pref_button_size: f32,
) {
    if let Ok(mut rt) = RUNTIME.lock() {
        rt.layout(screen_w, screen_h, density, margin_px, pref_button_size);
    }
}

#[no_mangle]
pub extern "C" fn libre_controls_rt_set_visibility(
    controls_visible: bool,
    is_grabbing: bool,
    out_actions: *mut i32,
    max_actions: i32,
) -> i32 {
    let max_a = if max_actions > 0 {
        max_actions as usize
    } else {
        0
    };
    let mut empty = [0i32; 0];
    let slice = if out_actions.is_null() || max_a == 0 {
        &mut empty[..]
    } else {
        unsafe { std::slice::from_raw_parts_mut(out_actions, max_a * 3) }
    };
    if let Ok(mut rt) = RUNTIME.lock() {
        rt.set_visibility(controls_visible, is_grabbing, slice, max_a)
    } else {
        0
    }
}

#[no_mangle]
pub extern "C" fn libre_controls_rt_on_touch(
    pointer_id: i32,
    action: i32,
    x: f32,
    y: f32,
    density: f32,
    out_actions: *mut i32,
    max_actions: i32,
) -> i32 {
    let max_a = if max_actions > 0 {
        max_actions as usize
    } else {
        0
    };
    let mut empty = [0i32; 0];
    let slice = if out_actions.is_null() || max_a == 0 {
        &mut empty[..]
    } else {
        unsafe { std::slice::from_raw_parts_mut(out_actions, max_a * 3) }
    };
    if let Ok(mut rt) = RUNTIME.lock() {
        rt.on_touch(pointer_id, action, x, y, density, slice, max_a)
    } else {
        0
    }
}

#[no_mangle]
pub extern "C" fn libre_controls_rt_release_all(out_actions: *mut i32, max_actions: i32) -> i32 {
    let max_a = if max_actions > 0 {
        max_actions as usize
    } else {
        0
    };
    let mut empty = [0i32; 0];
    let slice = if out_actions.is_null() || max_a == 0 {
        &mut empty[..]
    } else {
        unsafe { std::slice::from_raw_parts_mut(out_actions, max_a * 3) }
    };
    if let Ok(mut rt) = RUNTIME.lock() {
        rt.release_all(slice, max_a)
    } else {
        0
    }
}

#[no_mangle]
pub extern "C" fn libre_controls_rt_get_count() -> i32 {
    if let Ok(rt) = RUNTIME.lock() {
        rt.count() as i32
    } else {
        0
    }
}

#[no_mangle]
pub extern "C" fn libre_controls_rt_copy_render_state(
    out_floats: *mut f32,
    max_floats: i32,
    out_ints: *mut i32,
    max_ints: i32,
) -> i32 {
    if out_floats.is_null() || out_ints.is_null() || max_floats <= 0 || max_ints <= 0 {
        return 0;
    }
    let floats = unsafe { std::slice::from_raw_parts_mut(out_floats, max_floats as usize) };
    let ints = unsafe { std::slice::from_raw_parts_mut(out_ints, max_ints as usize) };
    if let Ok(rt) = RUNTIME.lock() {
        rt.copy_render_state(floats, ints) as i32
    } else {
        0
    }
}

// -------------------------------------------------------------
// Unit Tests
// -------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    fn test_env() -> ExprEnv {
        ExprEnv {
            screen_width: 1920.0,
            screen_height: 1080.0,
            width: 100.0,
            height: 80.0,
            margin: 8.0,
            preferred_scale: 100.0,
            density: 2.0,
        }
    }

    fn action_at(buf: &[i32], idx: usize) -> (i32, i32, i32) {
        (buf[idx * 3], buf[idx * 3 + 1], buf[idx * 3 + 2])
    }

    #[test]
    fn test_eval_dynamic_expr() {
        let env = test_env();
        assert_eq!(eval_dynamic_expr("${right} - ${margin}", env), 1812.0);
        assert_eq!(eval_dynamic_expr("${bottom} - ${margin} * 2", env), 984.0);
        assert_eq!(eval_dynamic_expr("(px(10) + dp(20)) * 2", env), 60.0);
        assert_eq!(eval_dynamic_expr("0.5 * ${screen_width} - ${width} / 2", env), 910.0);
        assert_eq!(eval_dynamic_expr("10 / 0", env), 0.0);
        assert_eq!(eval_dynamic_expr("-15 + abs(-5)", env), -10.0);
        assert_eq!(eval_dynamic_expr("min(10, 4) + max(2, 7)", env), 11.0);
    }

    #[test]
    fn test_button_press_move_release_and_no_redraw_on_move() {
        let mut rt = RuntimeControls::new();
        let mut actions = [0i32; 3 * MAX_ACTIONS];
        let flags = FLAG_DISPLAY_IN_GAME | FLAG_HIDEABLE;
        rt.add_control(KIND_BUTTON, flags, -1, 0, 100.0, 100.0, 0.0, [51, 0, 0, 0], "10", "20");
        rt.layout(1920.0, 1080.0, 2.0, 4.0, 100.0);
        rt.set_visibility(true, true, &mut actions, MAX_ACTIONS);

        let r_down = rt.on_touch(0, ACTION_DOWN, 50.0, 50.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_ne!(r_down & RESULT_CONSUMED, 0);
        assert_ne!(r_down & RESULT_VISUAL_DIRTY, 0);
        assert_eq!(r_down & 0xff, 1);
        assert_eq!(action_at(&actions, 0), (OUT_KEY, 51, 1));

        // Moving finger on a held non-swipeable button must NOT trigger redraw.
        let r_move = rt.on_touch(0, ACTION_MOVE, 55.0, 55.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_ne!(r_move & RESULT_CONSUMED, 0);
        assert_eq!(r_move & RESULT_VISUAL_DIRTY, 0);
        assert_eq!(r_move & 0xff, 0);

        let r_up = rt.on_touch(0, ACTION_UP, 55.0, 55.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_ne!(r_up & RESULT_CONSUMED, 0);
        assert_ne!(r_up & RESULT_VISUAL_DIRTY, 0);
        assert_eq!(action_at(&actions, 0), (OUT_KEY, 51, 0));
    }

    #[test]
    fn test_toggle_button_and_passthrough() {
        let mut rt = RuntimeControls::new();
        let mut actions = [0i32; 3 * MAX_ACTIONS];
        let flags = FLAG_TOGGLE | FLAG_PASSTHRU | FLAG_DISPLAY_IN_GAME | FLAG_HIDEABLE;
        rt.add_control(KIND_BUTTON, flags, -1, 0, 100.0, 100.0, 20.0, [59, -3, 0, 0], "0", "0");
        rt.layout(1920.0, 1080.0, 2.0, 4.0, 100.0);
        rt.set_visibility(true, true, &mut actions, MAX_ACTIONS);

        let r_down = rt.on_touch(1, ACTION_DOWN, 20.0, 20.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_ne!(r_down & RESULT_PASSTHROUGH, 0);
        assert_eq!(r_down & 0xff, 0); // toggle emits on UP

        let r_up = rt.on_touch(1, ACTION_UP, 20.0, 20.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_eq!(r_up & 0xff, 2);
        assert_eq!(action_at(&actions, 0), (OUT_KEY, 59, 1));
        assert_eq!(action_at(&actions, 1), (OUT_SPECIAL, -3, 1));

        // Cancel must not flip toggle state
        rt.on_touch(1, ACTION_DOWN, 20.0, 20.0, 2.0, &mut actions, MAX_ACTIONS);
        let r_cancel = rt.on_touch(1, ACTION_CANCEL, 20.0, 20.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_eq!(r_cancel & 0xff, 0);

        // Second tap toggles off
        rt.on_touch(1, ACTION_DOWN, 20.0, 20.0, 2.0, &mut actions, MAX_ACTIONS);
        let r_up2 = rt.on_touch(1, ACTION_UP, 20.0, 20.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_eq!(r_up2 & 0xff, 2);
        assert_eq!(action_at(&actions, 0), (OUT_KEY, 59, 0));
        assert_eq!(action_at(&actions, 1), (OUT_SPECIAL, -3, 0));
    }

    #[test]
    fn test_swipeable_buttons() {
        let mut rt = RuntimeControls::new();
        let mut actions = [0i32; 3 * MAX_ACTIONS];
        let flags = FLAG_SWIPEABLE | FLAG_DISPLAY_IN_GAME | FLAG_HIDEABLE;
        rt.add_control(KIND_BUTTON, flags, -1, 0, 100.0, 100.0, 0.0, [29, 0, 0, 0], "0", "0");
        rt.add_control(KIND_BUTTON, flags, -1, 0, 100.0, 100.0, 0.0, [32, 0, 0, 0], "100", "0");
        rt.layout(1920.0, 1080.0, 2.0, 4.0, 100.0);
        rt.set_visibility(true, true, &mut actions, MAX_ACTIONS);

        let r0 = rt.on_touch(0, ACTION_DOWN, 50.0, 50.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_eq!(action_at(&actions, 0), (OUT_KEY, 29, 1));
        assert_ne!(r0 & RESULT_VISUAL_DIRTY, 0);

        // Move within same button -> no dirty, no events
        let r_same = rt.on_touch(0, ACTION_MOVE, 60.0, 50.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_eq!(r_same & RESULT_VISUAL_DIRTY, 0);
        assert_eq!(r_same & 0xff, 0);

        // Swipe across to button 2
        let r_cross = rt.on_touch(0, ACTION_MOVE, 150.0, 50.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_ne!(r_cross & RESULT_VISUAL_DIRTY, 0);
        assert_eq!(r_cross & 0xff, 2);
        assert_eq!(action_at(&actions, 0), (OUT_KEY, 29, 0));
        assert_eq!(action_at(&actions, 1), (OUT_KEY, 32, 1));
    }

    #[test]
    fn test_drawer_layout_and_sub_button_visibility() {
        let mut rt = RuntimeControls::new();
        let mut actions = [0i32; 3 * MAX_ACTIONS];
        let flags = FLAG_DISPLAY_IN_GAME | FLAG_HIDEABLE;
        let drawer = rt.add_control(KIND_DRAWER, flags, -1, ORIENT_RIGHT, 80.0, 60.0, 0.0, [0; 4], "100", "200");
        let sub = rt.add_control(KIND_SUB_BUTTON, flags, drawer, ORIENT_RIGHT, 20.0, 20.0, 0.0, [33, 0, 0, 0], "0", "0");
        rt.layout(1920.0, 1080.0, 2.0, 10.0, 100.0);
        rt.set_visibility(true, true, &mut actions, MAX_ACTIONS);

        let mut floats = [0.0f32; 2 * FLOATS_PER_CTRL];
        let mut ints = [0i32; 2];
        rt.copy_render_state(&mut floats, &mut ints);
        // Sub-button aligned right of drawer: 100 + (80 + 10) * 1 = 190, resized to 80x60
        assert_eq!(floats[sub as usize * FLOATS_PER_CTRL], 190.0);
        assert_eq!(floats[sub as usize * FLOATS_PER_CTRL + 1], 200.0);
        assert_eq!(floats[sub as usize * FLOATS_PER_CTRL + 2], 270.0);
        assert_eq!(floats[sub as usize * FLOATS_PER_CTRL + 3], 260.0);
        // Sub-button initially hidden
        assert_eq!(ints[sub as usize] & RFLAG_VISIBLE, 0);

        // Tap drawer -> open
        rt.on_touch(0, ACTION_DOWN, 120.0, 220.0, 2.0, &mut actions, MAX_ACTIONS);
        rt.on_touch(0, ACTION_UP, 120.0, 220.0, 2.0, &mut actions, MAX_ACTIONS);
        rt.copy_render_state(&mut floats, &mut ints);
        assert_ne!(ints[sub as usize] & RFLAG_VISIBLE, 0);

        // Press sub-button then close drawer -> key must release
        rt.on_touch(1, ACTION_DOWN, 200.0, 220.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_eq!(action_at(&actions, 0), (OUT_KEY, 33, 1));
        rt.on_touch(0, ACTION_DOWN, 120.0, 220.0, 2.0, &mut actions, MAX_ACTIONS);
        let r_close = rt.on_touch(0, ACTION_UP, 120.0, 220.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_eq!(r_close & 0xff, 1);
        assert_eq!(action_at(&actions, 0), (OUT_KEY, 33, 0));
    }

    #[test]
    fn test_joystick_wasd_diff_and_forward_lock() {
        let mut rt = RuntimeControls::new();
        let mut actions = [0i32; 3 * MAX_ACTIONS];
        let flags = FLAG_DISPLAY_IN_GAME | FLAG_HIDEABLE | FLAG_JOY_FORWARD_LOCK | FLAG_JOY_ABSOLUTE;
        rt.add_control(KIND_JOYSTICK, flags, -1, 0, 200.0, 200.0, 0.0, [0; 4], "100", "500");
        rt.layout(1920.0, 1080.0, 2.0, 4.0, 100.0);
        rt.set_visibility(true, true, &mut actions, MAX_ACTIONS);

        // Center = (200, 600), radius = 100, density = 2 => lock_dist = 120
        rt.on_touch(0, ACTION_DOWN, 200.0, 600.0, 2.0, &mut actions, MAX_ACTIONS);
        // Move North (W)
        let r_w = rt.on_touch(0, ACTION_MOVE, 200.0, 510.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_eq!(r_w & 0xff, 1);
        assert_eq!(action_at(&actions, 0), (OUT_KEY, KEYCODE_W, 1));

        // Move North-East -> only D added
        let r_ne = rt.on_touch(0, ACTION_MOVE, 270.0, 530.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_eq!(r_ne & 0xff, 1);
        assert_eq!(action_at(&actions, 0), (OUT_KEY, KEYCODE_D, 1));

        // Drag >= 120px above center -> forward lock latches CTRL_LEFT + drops D
        let r_lock = rt.on_touch(0, ACTION_MOVE, 200.0, 470.0, 2.0, &mut actions, MAX_ACTIONS);
        assert!(r_lock & 0xff >= 2);
        assert_eq!(action_at(&actions, 0), (OUT_KEY, KEYCODE_CTRL_LEFT, 1));
        assert_eq!(action_at(&actions, 1), (OUT_KEY, KEYCODE_D, 0));

        // Lifting keeps lock active
        let r_up = rt.on_touch(0, ACTION_UP, 200.0, 470.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_eq!(r_up & 0xff, 0);

        // Next touch down on joystick unlocks and releases CTRL_LEFT + W
        let r_unlock = rt.on_touch(0, ACTION_DOWN, 200.0, 600.0, 2.0, &mut actions, MAX_ACTIONS);
        assert_eq!(r_unlock & 0xff, 2);
        assert_eq!(action_at(&actions, 0), (OUT_KEY, KEYCODE_CTRL_LEFT, 0));
        assert_eq!(action_at(&actions, 1), (OUT_KEY, KEYCODE_W, 0));
    }

    #[test]
    fn test_visibility_change_releases_held_keys() {
        let mut rt = RuntimeControls::new();
        let mut actions = [0i32; 3 * MAX_ACTIONS];
        let flags = FLAG_DISPLAY_IN_GAME | FLAG_HIDEABLE;
        rt.add_control(KIND_BUTTON, flags, -1, 0, 100.0, 100.0, 0.0, [62, 0, 0, 0], "0", "0");
        rt.layout(1920.0, 1080.0, 2.0, 4.0, 100.0);
        rt.set_visibility(true, true, &mut actions, MAX_ACTIONS);

        rt.on_touch(0, ACTION_DOWN, 50.0, 50.0, 2.0, &mut actions, MAX_ACTIONS);
        let n = rt.set_visibility(true, false, &mut actions, MAX_ACTIONS);
        assert_eq!(n, 1);
        assert_eq!(action_at(&actions, 0), (OUT_KEY, 62, 0));
    }

    #[test]
    fn test_long_expression_not_truncated_and_no_inv_gui_overlap() {
        let mut rt = RuntimeControls::new();
        let inv_x = "0.0 * ${screen_width} + (px(50.0) / 100.0 * ${preferred_scale}) + ${margin} + (px(50.0) / 100.0 * ${preferred_scale}) + ${margin} - (px(50.0) / 100.0 * ${preferred_scale}) - ${margin} + (px(50.0) / 100.0 * ${preferred_scale}) + ${margin}";
        let gui_x = "0.0 * ${screen_width} + (px(50.0) / 100.0 * ${preferred_scale}) + ${margin} + (px(50.0) / 100.0 * ${preferred_scale}) + ${margin} - (px(50.0) / 100.0 * ${preferred_scale}) - ${margin} + (px(50.0) / 100.0 * ${preferred_scale}) + ${margin} + (px(50.0) / 100.0 * ${preferred_scale}) + ${margin}";
        let shared_y = "0.30190971 * ${screen_height}";
        assert!(gui_x.len() > 256);

        let density = 2.75f32;
        let margin = 5.5f32;
        let size_px = 50.0 * density;
        let inv = rt.add_control(
            KIND_BUTTON, FLAG_DISPLAY_IN_GAME | FLAG_HIDEABLE, -1, 0,
            size_px, size_px, 25.0, [33, 0, 0, 0], inv_x, shared_y,
        );
        let gui = rt.add_control(
            KIND_BUTTON, FLAG_DISPLAY_IN_GAME | FLAG_HIDEABLE, -1, 0,
            size_px, size_px, 25.0, [-2, 0, 0, 0], gui_x, shared_y,
        );
        rt.layout(2400.0, 1080.0, density, margin, 100.0);

        let mut floats = [0.0f32; 2 * FLOATS_PER_CTRL];
        let mut ints = [0i32; 2];
        rt.copy_render_state(&mut floats, &mut ints);

        let env = ExprEnv {
            screen_width: 2400.0,
            screen_height: 1080.0,
            width: size_px,
            height: size_px,
            margin,
            preferred_scale: 100.0,
            density,
        };
        let inv_left = floats[inv as usize * FLOATS_PER_CTRL];
        let inv_right = floats[inv as usize * FLOATS_PER_CTRL + 2];
        let gui_left = floats[gui as usize * FLOATS_PER_CTRL];

        assert!((inv_left - eval_dynamic_expr(inv_x, env)).abs() < 1e-3);
        assert!((gui_left - eval_dynamic_expr(gui_x, env)).abs() < 1e-3);
        assert!(
            gui_left > inv_right,
            "GUI ({}) must start to the right of Inv ({})",
            gui_left,
            inv_right
        );
    }

    #[test]
    fn test_normalized_ratio_matches_eval_and_layout() {
        let mut rt = RuntimeControls::new();
        let left_expr = "0.25 * ${screen_width}";
        let right_expr = "0.85 * ${screen_width} - ${width}";
        let y_expr = "0.5 * ${screen_height} - ${height}";
        let b0 = rt.add_control(
            KIND_BUTTON, FLAG_DISPLAY_IN_GAME | FLAG_HIDEABLE, -1, 0,
            120.0, 60.0, 0.0, [0; 4], left_expr, y_expr,
        );
        let b1 = rt.add_control(
            KIND_BUTTON, FLAG_DISPLAY_IN_GAME | FLAG_HIDEABLE, -1, 0,
            140.0, 70.0, 0.0, [0; 4], right_expr, y_expr,
        );

        let dims = [(1920.0, 1080.0), (2280.0, 1020.0), (1600.0, 900.0)];
        for &(uw, uh) in &dims {
            rt.layout(uw, uh, 2.5, 5.0, 100.0);
            let mut floats = [0.0f32; 2 * FLOATS_PER_CTRL];
            let mut ints = [0i32; 2];
            rt.copy_render_state(&mut floats, &mut ints);

            let env0 = ExprEnv {
                screen_width: uw, screen_height: uh, width: 120.0, height: 60.0,
                margin: 5.0, preferred_scale: 100.0, density: 2.5,
            };
            let env1 = ExprEnv {
                screen_width: uw, screen_height: uh, width: 140.0, height: 70.0,
                margin: 5.0, preferred_scale: 100.0, density: 2.5,
            };
            assert!((floats[b0 as usize * FLOATS_PER_CTRL] - eval_dynamic_expr(left_expr, env0)).abs() < 1e-3);
            assert!((floats[b0 as usize * FLOATS_PER_CTRL + 1] - eval_dynamic_expr(y_expr, env0)).abs() < 1e-3);
            assert!((floats[b1 as usize * FLOATS_PER_CTRL] - eval_dynamic_expr(right_expr, env1)).abs() < 1e-3);
            assert!((floats[b1 as usize * FLOATS_PER_CTRL + 1] - eval_dynamic_expr(y_expr, env1)).abs() < 1e-3);
        }
    }

    #[test]
    fn test_joystick_knob_clamped_inside_ring() {
        let mut rt = RuntimeControls::new();
        let mut actions = [0i32; 3 * MAX_ACTIONS];
        let flags = FLAG_DISPLAY_IN_GAME | FLAG_HIDEABLE | FLAG_JOY_FORWARD_LOCK | FLAG_JOY_ABSOLUTE;
        rt.add_control(KIND_JOYSTICK, flags, -1, 0, 200.0, 200.0, 0.0, [0; 4], "100", "500");
        rt.layout(1920.0, 1080.0, 2.0, 4.0, 100.0);
        rt.set_visibility(true, true, &mut actions, MAX_ACTIONS);

        let mut floats = [0.0f32; FLOATS_PER_CTRL];
        let mut ints = [0i32; 1];

        // Drag far beyond outer ring edge (north-east)
        rt.on_touch(0, ACTION_DOWN, 200.0, 600.0, 2.0, &mut actions, MAX_ACTIONS);
        rt.on_touch(0, ACTION_MOVE, 500.0, 300.0, 2.0, &mut actions, MAX_ACTIONS);
        rt.copy_render_state(&mut floats, &mut ints);
        let (bcx, bcy, kx, ky, r) = (floats[5], floats[6], floats[7], floats[8], floats[9]);
        let max_dist = r * (1.0 - JOY_KNOB_RATIO);
        let dist = ((kx - bcx) * (kx - bcx) + (ky - bcy) * (ky - bcy)).sqrt();
        assert!(
            dist <= max_dist + 1e-3,
            "dragged knob dist {dist} exceeded max {max_dist} (r={r})"
        );

        // Forward-lock lift must also keep knob strictly inside outer ring
        rt.on_touch(0, ACTION_MOVE, 200.0, 400.0, 2.0, &mut actions, MAX_ACTIONS);
        rt.on_touch(0, ACTION_UP, 200.0, 400.0, 2.0, &mut actions, MAX_ACTIONS);
        rt.copy_render_state(&mut floats, &mut ints);
        let (bcx2, bcy2, kx2, ky2, r2) = (floats[5], floats[6], floats[7], floats[8], floats[9]);
        let max_dist2 = r2 * (1.0 - JOY_KNOB_RATIO);
        let dist2 = ((kx2 - bcx2) * (kx2 - bcx2) + (ky2 - bcy2) * (ky2 - bcy2)).sqrt();
        assert!(
            dist2 <= max_dist2 + 1e-3,
            "locked knob dist {dist2} exceeded max {max_dist2} (r={r2})"
        );
    }
}
