use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::sync::atomic::{AtomicU64, Ordering};

pub const COLUMNS: i32 = 12;
pub const SIDEBAR_COLUMNS: i32 = 6;
const MAX_TILES: usize = 128;
const FORMAT_VERSION: i32 = 3;

const VALID_TILE_TYPES: &[&str] = &[
    "WIKI",
    "DISCORD",
    "CONTROLLER_SETTINGS",
    "CUSTOM_CONTROLS",
    "BROWSE_CONTENT",
    "MANAGE_CONTENT",
    "OPEN_FOLDER",
    "INSTALL_JAR",
    "SHARE_LOGS",
    "INSTANCE",
    "TIME_PLAYED",
    "TEXT",
    "SEPARATOR",
];

static ID_COUNTER: AtomicU64 = AtomicU64::new(1);

fn next_fallback_id() -> String {
    let seq = ID_COUNTER.fetch_add(1, Ordering::Relaxed);
    format!("tile-{:08x}-{:04x}", seq, (seq.wrapping_mul(0x9e37)) & 0xffff)
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HomeTile {
    #[serde(default)]
    pub id: Option<String>,
    #[serde(default, rename = "type")]
    pub tile_type: Option<String>,
    #[serde(default)]
    pub x: i32,
    #[serde(default)]
    pub y: i32,
    #[serde(default)]
    pub w: i32,
    #[serde(default)]
    pub h: i32,
    #[serde(default, rename = "instanceKey", skip_serializing_if = "Option::is_none")]
    pub instance_key: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub label: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct ParsedLayout {
    pub tiles: Vec<HomeTile>,
    #[serde(rename = "sidebarTiles", skip_serializing_if = "Option::is_none")]
    pub sidebar_tiles: Option<Vec<HomeTile>>,
}

#[derive(Debug, Clone, Serialize)]
struct ExportedLayout<'a> {
    version: i32,
    columns: i32,
    tiles: &'a [HomeTile],
    #[serde(rename = "sidebarColumns")]
    sidebar_columns: i32,
    #[serde(rename = "sidebarTiles")]
    sidebar_tiles: &'a [HomeTile],
}

fn is_valid_type(name: &str) -> bool {
    VALID_TILE_TYPES.contains(&name)
}

pub fn sanitize_tiles(loaded: Vec<HomeTile>, columns: i32) -> Vec<HomeTile> {
    let max_cols = columns.max(1);
    let mut out = Vec::with_capacity(loaded.len().min(MAX_TILES));
    for mut tile in loaded {
        if out.len() >= MAX_TILES {
            break;
        }
        let Some(ref t) = tile.tile_type else {
            continue;
        };
        if !is_valid_type(t) {
            continue;
        }
        let needs_id = match tile.id.as_deref() {
            None | Some("") => true,
            Some(_) => false,
        };
        if needs_id {
            tile.id = Some(next_fallback_id());
        }
        tile.w = tile.w.clamp(1, max_cols);
        tile.h = tile.h.max(1);
        tile.x = tile.x.max(0);
        tile.y = tile.y.max(0);
        out.push(tile);
    }
    out
}

fn read_tiles_value(element: Option<&Value>, from_columns: i32, to_columns: i32) -> Option<Vec<HomeTile>> {
    let arr = element?.as_array()?;
    if let Some(first) = arr.first() {
        if !first.is_object() {
            return None;
        }
    }
    let loaded: Vec<HomeTile> = serde_json::from_value(Value::Array(arr.clone())).ok()?;
    let was_empty = loaded.is_empty();
    let mut tiles = sanitize_tiles(loaded, from_columns.max(to_columns));
    if tiles.is_empty() && !was_empty {
        return None;
    }
    if from_columns != to_columns {
        let scale = to_columns as f32 / from_columns as f32;
        for tile in &mut tiles {
            tile.x = (tile.x as f32 * scale).round() as i32;
            tile.w = ((tile.w as f32 * scale).round() as i32).max(1);
        }
    }
    Some(tiles)
}

fn int_or(val: Option<&Value>, fallback: i32) -> Option<i32> {
    let Some(v) = val else {
        return Some(fallback);
    };
    if v.is_null() {
        return Some(fallback);
    }
    if let Some(n) = v.as_i64() {
        return Some((n as i32).max(1));
    }
    if let Some(s) = v.as_str() {
        return s.parse::<i32>().ok().map(|n| n.max(1));
    }
    None
}

pub fn parse_layout(raw_json: &str) -> Option<ParsedLayout> {
    let root: Value = serde_json::from_str(raw_json).ok()?;
    let (tiles_el, sidebar_el, columns, sidebar_columns) = match &root {
        Value::Array(_) => (Some(&root), None, COLUMNS, SIDEBAR_COLUMNS),
        Value::Object(obj) => (
            obj.get("tiles"),
            obj.get("sidebarTiles"),
            int_or(obj.get("columns"), COLUMNS)?,
            int_or(obj.get("sidebarColumns"), SIDEBAR_COLUMNS)?,
        ),
        _ => return None,
    };

    let tiles = read_tiles_value(tiles_el, columns, COLUMNS)?;
    let sidebar_tiles = read_tiles_value(sidebar_el, sidebar_columns, SIDEBAR_COLUMNS);
    Some(ParsedLayout {
        tiles,
        sidebar_tiles,
    })
}

pub fn export_layout_pretty(tiles_json: &str, sidebar_json: &str) -> String {
    let tiles: Vec<HomeTile> = serde_json::from_str(tiles_json).unwrap_or_default();
    let sidebar: Vec<HomeTile> = serde_json::from_str(sidebar_json).unwrap_or_default();
    let payload = ExportedLayout {
        version: FORMAT_VERSION,
        columns: COLUMNS,
        tiles: &tiles,
        sidebar_columns: SIDEBAR_COLUMNS,
        sidebar_tiles: &sidebar,
    };
    serde_json::to_string_pretty(&payload).unwrap_or_else(|_| "{}".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_plain_array_and_filters_unknown_types() {
        let raw = r#"[
            {"type":"WIKI","x":-2,"y":-1,"w":0,"h":0},
            {"type":"FUTURE_UNKNOWN","x":0,"y":0,"w":4,"h":1}
        ]"#;
        let layout = parse_layout(raw).unwrap();
        assert_eq!(layout.tiles.len(), 1);
        assert!(layout.sidebar_tiles.is_none());
        let t = &layout.tiles[0];
        assert!(t.id.as_deref().map(|s| !s.is_empty()).unwrap_or(false));
        assert_eq!((t.x, t.y, t.w, t.h), (0, 0, 1, 1));
    }

    #[test]
    fn scales_columns_and_rejects_legacy_sidebar_strings() {
        let raw = r#"{
            "version": 2,
            "columns": 6,
            "tiles": [{"id":"a","type":"DISCORD","x":3,"y":0,"w":3,"h":1}],
            "sidebarColumns": 6,
            "sidebarTiles": ["BROWSE_CONTENT"]
        }"#;
        let layout = parse_layout(raw).unwrap();
        assert_eq!(layout.tiles[0].x, 6);
        assert_eq!(layout.tiles[0].w, 6);
        assert!(layout.sidebar_tiles.is_none());
    }

    #[test]
    fn enforces_max_tiles_cap() {
        let loaded: Vec<HomeTile> = (0..150)
            .map(|i| HomeTile {
                id: Some(format!("id-{i}")),
                tile_type: Some("WIKI".to_string()),
                x: 0,
                y: i,
                w: 4,
                h: 1,
                instance_key: None,
                label: None,
            })
            .collect();
        assert_eq!(sanitize_tiles(loaded, COLUMNS).len(), MAX_TILES);
    }

    #[test]
    fn exports_pretty_v3_and_roundtrips() {
        let tiles_json = r#"[{"id":"1","type":"WIKI","x":0,"y":0,"w":6,"h":1}]"#;
        let sidebar_json = r#"[{"id":"2","type":"TEXT","x":0,"y":0,"w":6,"h":1,"label":"Quick"}]"#;
        let exported = export_layout_pretty(tiles_json, sidebar_json);
        assert!(exported.contains("\"version\": 3"));
        assert!(exported.contains("\"sidebarColumns\": 6"));
        let parsed = parse_layout(&exported).unwrap();
        assert_eq!(parsed.tiles.len(), 1);
        assert_eq!(parsed.sidebar_tiles.unwrap()[0].label.as_deref(), Some("Quick"));
    }
}
