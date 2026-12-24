pub fn to_html(markdown: &str) -> String {
    let normalized = markdown.replace("\r\n", "\n").replace('\r', "\n");
    let lines: Vec<&str> = normalized.split('\n').collect();
    let mut out = String::with_capacity(normalized.len() + 64);

    let mut i = 0usize;
    let mut in_ul = false;
    let mut in_ol = false;
    let mut para: Vec<&str> = Vec::new();

    let flush_para = |para: &mut Vec<&str>, out: &mut String| {
        if !para.is_empty() {
            let joined = para.join(" ");
            out.push_str("<p>");
            out.push_str(&render_inline(&joined));
            out.push_str("</p>\n");
            para.clear();
        }
    };

    let close_lists = |in_ul: &mut bool, in_ol: &mut bool, out: &mut String| {
        if *in_ul {
            out.push_str("</ul>\n");
            *in_ul = false;
        }
        if *in_ol {
            out.push_str("</ol>\n");
            *in_ol = false;
        }
    };

    while i < lines.len() {
        let line = lines[i];
        let trimmed = line.trim();

        // Fenced code blocks
        if trimmed.starts_with("```") || trimmed.starts_with("~~~") {
            flush_para(&mut para, &mut out);
            close_lists(&mut in_ul, &mut in_ol, &mut out);
            let fence_char = trimmed.chars().next().unwrap();
            let fence_len = trimmed.chars().take_while(|&c| c == fence_char).count();
            let lang = trimmed[fence_len..].trim();
            if !lang.is_empty() {
                out.push_str("<pre><code class=\"language-");
                push_escaped(&mut out, lang);
                out.push_str("\">");
            } else {
                out.push_str("<pre><code>");
            }
            i += 1;
            while i < lines.len() {
                let c_trim = lines[i].trim();
                let is_close = c_trim.chars().take_while(|&c| c == fence_char).count() >= fence_len
                    && c_trim.chars().all(|c| c == fence_char || c.is_whitespace());
                if is_close {
                    i += 1;
                    break;
                }
                push_escaped(&mut out, lines[i]);
                out.push('\n');
                i += 1;
            }
            out.push_str("</code></pre>\n");
            continue;
        }

        // Blank line
        if trimmed.is_empty() {
            flush_para(&mut para, &mut out);
            close_lists(&mut in_ul, &mut in_ol, &mut out);
            i += 1;
            continue;
        }

        // Horizontal rule
        if is_hr(trimmed) {
            flush_para(&mut para, &mut out);
            close_lists(&mut in_ul, &mut in_ol, &mut out);
            out.push_str("<hr/>\n");
            i += 1;
            continue;
        }

        // Headings
        if let Some((level, text)) = parse_heading(trimmed) {
            flush_para(&mut para, &mut out);
            close_lists(&mut in_ul, &mut in_ol, &mut out);
            out.push_str(&format!("<h{}>", level));
            out.push_str(&render_inline(text));
            out.push_str(&format!("</h{}>\n", level));
            i += 1;
            continue;
        }

        // Blockquote
        if let Some(rest) = trimmed.strip_prefix("> ").or_else(|| trimmed.strip_prefix('>')) {
            flush_para(&mut para, &mut out);
            close_lists(&mut in_ul, &mut in_ol, &mut out);
            out.push_str("<blockquote>");
            out.push_str(&render_inline(rest.trim()));
            out.push_str("</blockquote>\n");
            i += 1;
            continue;
        }

        // Unordered list item
        if let Some(rest) = parse_ul_item(trimmed) {
            flush_para(&mut para, &mut out);
            if in_ol {
                out.push_str("</ol>\n");
                in_ol = false;
            }
            if !in_ul {
                out.push_str("<ul>\n");
                in_ul = true;
            }
            out.push_str("<li>");
            out.push_str(&render_inline(rest));
            out.push_str("</li>\n");
            i += 1;
            continue;
        }

        // Ordered list item
        if let Some(rest) = parse_ol_item(trimmed) {
            flush_para(&mut para, &mut out);
            if in_ul {
                out.push_str("</ul>\n");
                in_ul = false;
            }
            if !in_ol {
                out.push_str("<ol>\n");
                in_ol = true;
            }
            out.push_str("<li>");
            out.push_str(&render_inline(rest));
            out.push_str("</li>\n");
            i += 1;
            continue;
        }

        para.push(trimmed);
        i += 1;
    }

    flush_para(&mut para, &mut out);
    close_lists(&mut in_ul, &mut in_ol, &mut out);
    out
}

fn is_hr(s: &str) -> bool {
    let chars: Vec<char> = s.chars().filter(|c| !c.is_whitespace()).collect();
    if chars.len() < 3 {
        return false;
    }
    let first = chars[0];
    (first == '-' || first == '*' || first == '_') && chars.iter().all(|&c| c == first)
}

fn parse_heading(s: &str) -> Option<(usize, &str)> {
    let hashes = s.chars().take_while(|&c| c == '#').count();
    if hashes == 0 || hashes > 6 {
        return None;
    }
    let rest = &s[hashes..];
    if rest.is_empty() {
        return Some((hashes, ""));
    }
    if rest.starts_with(' ') || rest.starts_with('\t') {
        let cleaned = rest.trim().trim_end_matches('#').trim_end();
        return Some((hashes, cleaned));
    }
    None
}

fn parse_ul_item(s: &str) -> Option<&str> {
    let b = s.as_bytes();
    if b.len() >= 2 && (b[0] == b'-' || b[0] == b'*' || b[0] == b'+') && b[1] == b' ' {
        return Some(s[2..].trim());
    }
    None
}

fn parse_ol_item(s: &str) -> Option<&str> {
    let digits = s.chars().take_while(|c| c.is_ascii_digit()).count();
    if digits == 0 || digits > 9 {
        return None;
    }
    let rest = &s[digits..];
    if let Some(after) = rest.strip_prefix(". ").or_else(|| rest.strip_prefix(") ")) {
        return Some(after.trim());
    }
    None
}

fn push_escaped(out: &mut String, s: &str) {
    for c in s.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            _ => out.push(c),
        }
    }
}

fn render_inline(input: &str) -> String {
    let mut out = String::with_capacity(input.len() + 16);
    let bytes = input.as_bytes();
    let mut i = 0usize;

    while i < bytes.len() {
        // Inline code span
        if bytes[i] == b'`' {
            if let Some(end) = input[i + 1..].find('`') {
                out.push_str("<code>");
                push_escaped(&mut out, &input[i + 1..i + 1 + end]);
                out.push_str("</code>");
                i = i + 1 + end + 1;
                continue;
            }
        }
        // Image ![alt](url)
        if bytes[i] == b'!' && i + 1 < bytes.len() && bytes[i + 1] == b'[' {
            if let Some(close_br) = input[i + 2..].find(']') {
                let alt = &input[i + 2..i + 2 + close_br];
                let after = &input[i + 2 + close_br + 1..];
                if after.starts_with('(') {
                    if let Some(close_p) = after[1..].find(')') {
                        let url = after[1..1 + close_p].split_whitespace().next().unwrap_or("");
                        out.push_str("<img alt=\"");
                        push_escaped(&mut out, alt);
                        out.push_str("\" src=\"");
                        push_escaped(&mut out, url);
                        out.push_str("\"/>");
                        i = i + 2 + close_br + 1 + 1 + close_p + 1;
                        continue;
                    }
                }
            }
        }
        // Link [label](url)
        if bytes[i] == b'[' {
            if let Some(close_br) = input[i + 1..].find(']') {
                let label = &input[i + 1..i + 1 + close_br];
                let after = &input[i + 1 + close_br + 1..];
                if after.starts_with('(') {
                    if let Some(close_p) = after[1..].find(')') {
                        let url = after[1..1 + close_p].split_whitespace().next().unwrap_or("");
                        out.push_str("<a href=\"");
                        push_escaped(&mut out, url);
                        out.push_str("\">");
                        out.push_str(&render_inline(label));
                        out.push_str("</a>");
                        i = i + 1 + close_br + 1 + 1 + close_p + 1;
                        continue;
                    }
                }
            }
        }
        // Bold **text**
        if input[i..].starts_with("**") {
            if let Some(end) = input[i + 2..].find("**") {
                out.push_str("<strong>");
                out.push_str(&render_inline(&input[i + 2..i + 2 + end]));
                out.push_str("</strong>");
                i = i + 2 + end + 2;
                continue;
            }
        }
        // Strikethrough ~~text~~
        if input[i..].starts_with("~~") {
            if let Some(end) = input[i + 2..].find("~~") {
                out.push_str("<del>");
                out.push_str(&render_inline(&input[i + 2..i + 2 + end]));
                out.push_str("</del>");
                i = i + 2 + end + 2;
                continue;
            }
        }
        // Italic *text*
        if bytes[i] == b'*' {
            if let Some(end) = input[i + 1..].find('*') {
                if end > 0 {
                    out.push_str("<em>");
                    out.push_str(&render_inline(&input[i + 1..i + 1 + end]));
                    out.push_str("</em>");
                    i = i + 1 + end + 1;
                    continue;
                }
            }
        }

        let ch = input[i..].chars().next().unwrap();
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            _ => out.push(ch),
        }
        i += ch.len_utf8();
    }

    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_heading_and_inline() {
        let html = to_html("# Hello **World**\n\nSee [site](https://example.com) and `code`.");
        assert!(html.contains("<h1>Hello <strong>World</strong></h1>"));
        assert!(html.contains("<a href=\"https://example.com\">site</a>"));
        assert!(html.contains("<code>code</code>"));
    }

    #[test]
    fn test_list_and_fence() {
        let html = to_html("- one\n- two\n\n```rs\nlet x = 1 < 2;\n```");
        assert!(html.contains("<ul>\n<li>one</li>\n<li>two</li>\n</ul>"));
        assert!(html.contains("<pre><code class=\"language-rs\">let x = 1 &lt; 2;\n</code></pre>"));
    }
}
