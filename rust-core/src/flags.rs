//! Country flag resolution and subscription header parsing, ported from
//! `CountryFlagResolver` / `SubscriptionHeaderParser` in Kotlin.

use base64::Engine;
use regex::Regex;
use serde_json::Value;
use std::collections::HashMap;
use std::sync::OnceLock;

use crate::model::{CountryFlagResult, SubscriptionMeta};

const RI_START: u32 = 0x1F1E6;
const RI_END: u32 = 0x1F1FF;

const DEFAULT_INTERVAL: i32 = 12;
const MAX_INTERVAL: i32 = 720;

/// (tags, country code) — order matters, mirrored 1:1 from Kotlin.
type TagEntry = (&'static [&'static str], &'static str);

const TAG_MAP: &[TagEntry] = &[
    (
        &[
            "DE",
            "DEU",
            "GERMANY",
            "DEUTSCHLAND",
            "FRANKFURT",
            "BERLIN",
            "MUNICH",
            "HAMBURG",
            "ГЕРМАН",
            "ФРАНКФУРТ",
            "БЕРЛИН",
            "МЮНХЕН",
        ],
        "DE",
    ),
    (
        &[
            "NL",
            "NLD",
            "NETHERLANDS",
            "NETHERLAND",
            "HOLLAND",
            "AMSTERDAM",
            "ROTTERDAM",
            "НИДЕРЛАНД",
            "ГОЛЛАНД",
            "АМСТЕРДАМ",
        ],
        "NL",
    ),
    (
        &[
            "US",
            "USA",
            "UNITED STATES",
            "AMERICA",
            "NEW YORK",
            "LOS ANGELES",
            "MIAMI",
            "CHICAGO",
            "DALLAS",
            "SEATTLE",
            "ASHBURN",
            "SILICON",
            "США",
            "АМЕРИК",
            "ШТАТ",
            "НЬЮ",
            "МАЙАМИ",
            "ЧИКАГО",
        ],
        "US",
    ),
    (
        &[
            "FI",
            "FIN",
            "FINLAND",
            "HELSINKI",
            "ФИНЛЯНД",
            "ХЕЛЬСИНК",
            "ФИНСК",
        ],
        "FI",
    ),
    (
        &[
            "GB",
            "GBR",
            "UK",
            "UNITED KINGDOM",
            "BRITAIN",
            "ENGLAND",
            "LONDON",
            "MANCHESTER",
            "ВЕЛИКОБРИТАН",
            "БРИТАН",
            "АНГЛИ",
            "ЛОНДОН",
        ],
        "GB",
    ),
    (
        &[
            "RU",
            "RUS",
            "RUSSIA",
            "MOSCOW",
            "SAINT PETERSBURG",
            "РОССИ",
            "МОСКВ",
            "ПИТЕР",
            "ПЕТЕРБУРГ",
            "НОВОСИБИРСК",
        ],
        "RU",
    ),
    (
        &[
            "FR",
            "FRA",
            "FRANCE",
            "PARIS",
            "LYON",
            "MARSEILLE",
            "ФРАНЦ",
            "ПАРИЖ",
        ],
        "FR",
    ),
    (
        &[
            "JP",
            "JPN",
            "JAPAN",
            "TOKYO",
            "OSAKA",
            "ЯПОНИ",
            "ТОКИО",
            "ОСАК",
        ],
        "JP",
    ),
    (&["SG", "SGP", "SINGAPORE", "СИНГАПУР"], "SG"),
    (
        &[
            "PL",
            "POL",
            "POLAND",
            "WARSAW",
            "WARSZAWA",
            "KRAKOW",
            "ПОЛЬШ",
            "ВАРШАВ",
            "КРАКОВ",
        ],
        "PL",
    ),
    (
        &[
            "TR",
            "TUR",
            "TURKEY",
            "TURKIYE",
            "ISTANBUL",
            "ANKARA",
            "ТУРЦИ",
            "СТАМБУЛ",
            "АНКАР",
        ],
        "TR",
    ),
    (
        &[
            "KZ",
            "KAZ",
            "KAZAKHSTAN",
            "ALMATY",
            "ASTANA",
            "КАЗАХСТАН",
            "АЛМАТ",
            "АСТАН",
        ],
        "KZ",
    ),
    (
        &["EE", "EST", "ESTONIA", "TALLINN", "ЭСТОНИ", "ТАЛЛИН"],
        "EE",
    ),
    (&["LV", "LVA", "LATVIA", "RIGA", "ЛАТВИ", "РИГА"], "LV"),
    (
        &["LT", "LTU", "LITHUANIA", "VILNIUS", "ЛИТВ", "ВИЛЬНЮС"],
        "LT",
    ),
    (
        &[
            "SE",
            "SWE",
            "SWEDEN",
            "STOCKHOLM",
            "ШВЕЦИ",
            "ШВЕД",
            "СТОКГОЛЬМ",
        ],
        "SE",
    ),
    (
        &[
            "CH",
            "CHE",
            "SWITZERLAND",
            "ZURICH",
            "GENEVA",
            "ШВЕЙЦАР",
            "ЦЮРИХ",
            "ЖЕНЕВ",
        ],
        "CH",
    ),
    (
        &[
            "CA",
            "CAN",
            "CANADA",
            "TORONTO",
            "VANCOUVER",
            "MONTREAL",
            "КАНАД",
            "ТОРОНТО",
            "ВАНКУВЕР",
            "МОНРЕАЛ",
        ],
        "CA",
    ),
    (&["HK", "HKG", "HONG KONG", "HONGKONG", "ГОНКОНГ"], "HK"),
    (
        &[
            "AE",
            "ARE",
            "UAE",
            "UNITED ARAB EMIRATES",
            "DUBAI",
            "ABU DHABI",
            "ОАЭ",
            "ЭМИРАТ",
            "ДУБАЙ",
        ],
        "AE",
    ),
    (&["NO", "NOR", "NORWAY", "OSLO", "НОРВЕГ", "ОСЛО"], "NO"),
    (
        &["DK", "DNK", "DENMARK", "COPENHAGEN", "ДАНИ", "КОПЕНГАГЕН"],
        "DK",
    ),
    (
        &[
            "ES",
            "ESP",
            "SPAIN",
            "MADRID",
            "BARCELONA",
            "ИСПАНИ",
            "МАДРИД",
            "БАРСЕЛОН",
        ],
        "ES",
    ),
    (
        &[
            "IT",
            "ITA",
            "ITALY",
            "MILAN",
            "MILANO",
            "ROME",
            "ROMA",
            "ИТАЛИ",
            "МИЛАН",
            "РИМ",
        ],
        "IT",
    ),
    (
        &[
            "AT",
            "AUT",
            "AUSTRIA",
            "VIENNA",
            "WIEN",
            "АВСТРИ",
            "ВЕНА",
            "ВЕНЫ",
        ],
        "AT",
    ),
    (
        &["CZ", "CZE", "CZECH", "CZECHIA", "PRAGUE", "ЧЕХИ", "ПРАГ"],
        "CZ",
    ),
    (
        &["UA", "UKR", "UKRAINE", "KYIV", "KIEV", "УКРАИН", "КИЕВ"],
        "UA",
    ),
    (
        &[
            "BY",
            "BLR",
            "BELARUS",
            "MINSK",
            "БЕЛАРУС",
            "БЕЛОРУС",
            "МИНСК",
        ],
        "BY",
    ),
    (
        &["MD", "MDA", "MOLDOVA", "CHISINAU", "МОЛДОВ", "КИШИН"],
        "MD",
    ),
    (
        &["RO", "ROU", "ROMANIA", "BUCHAREST", "РУМЫН", "БУХАРЕСТ"],
        "RO",
    ),
    (&["BG", "BGR", "BULGARIA", "SOFIA", "БОЛГАР", "СОФИЯ"], "BG"),
    (
        &["RS", "SRB", "SERBIA", "BELGRADE", "СЕРБИ", "БЕЛГРАД"],
        "RS",
    ),
    (&["IL", "ISR", "ISRAEL", "TEL AVIV", "ИЗРАИЛ", "ТЕЛЬ"], "IL"),
    (&["KR", "KOR", "KOREA", "SEOUL", "КОРЕ", "СЕУЛ"], "KR"),
    (&["TW", "TWN", "TAIWAN", "TAIPEI", "ТАЙВАН", "ТАЙБ"], "TW"),
    (&["BR", "BRA", "BRAZIL", "SAO PAULO", "БРАЗИЛ"], "BR"),
    (
        &[
            "IN",
            "IND",
            "INDIA",
            "MUMBAI",
            "DELHI",
            "ИНДИ",
            "МУМБА",
            "ДЕЛИ",
        ],
        "IN",
    ),
    (
        &[
            "AU",
            "AUS",
            "AUSTRALIA",
            "SYDNEY",
            "MELBOURNE",
            "АВСТРАЛИ",
            "СИДНЕ",
            "МЕЛЬБУРН",
        ],
        "AU",
    ),
    (
        &["IE", "IRL", "IRELAND", "DUBLIN", "ИРЛАНД", "ДУБЛИН"],
        "IE",
    ),
    (
        &["PT", "PRT", "PORTUGAL", "LISBON", "ПОРТУГАЛ", "ЛИССАБОН"],
        "PT",
    ),
    (&["GR", "GRC", "GREECE", "ATHENS", "ГРЕЦИ", "АФИН"], "GR"),
    (
        &["HU", "HUN", "HUNGARY", "BUDAPEST", "ВЕНГР", "БУДАПЕШТ"],
        "HU",
    ),
    (
        &["GE", "GEO", "GEORGIA", "TBILISI", "ГРУЗИ", "ТБИЛИС"],
        "GE",
    ),
    (
        &["AM", "ARM", "ARMENIA", "YEREVAN", "АРМЕНИ", "ЕРЕВАН"],
        "AM",
    ),
];

static SPLIT_RE: OnceLock<Regex> = OnceLock::new();

fn split_re() -> &'static Regex {
    SPLIT_RE.get_or_init(|| Regex::new(r"[^\p{L}0-9]+").expect("valid split regex"))
}

fn flag_for(code: &str) -> CountryFlagResult {
    let upper = code.to_uppercase();
    let mut flag = String::new();
    for c in upper.chars() {
        if c.is_ascii_uppercase() {
            let cp = RI_START + (c as u32 - 'A' as u32);
            if let Some(ch) = char::from_u32(cp) {
                flag.push(ch);
            }
        }
    }
    CountryFlagResult {
        flag_emoji: flag,
        country_code: upper,
    }
}

fn emoji_pair(text: &str) -> Option<CountryFlagResult> {
    let cps: Vec<u32> = text.chars().map(|c| c as u32).collect();
    let mut i = 0usize;
    while i + 1 < cps.len() {
        let a = cps[i];
        let b = cps[i + 1];
        if (RI_START..=RI_END).contains(&a) && (RI_START..=RI_END).contains(&b) {
            let c1 = char::from_u32('A' as u32 + (a - RI_START))?;
            let c2 = char::from_u32('A' as u32 + (b - RI_START))?;
            return Some(flag_for(&[c1, c2].iter().collect::<String>()));
        }
        i += 1;
    }
    None
}

/// Resolves a node name to a flag emoji + ISO-ish country code.
pub fn resolve_country_flag(name: &str) -> CountryFlagResult {
    if let Some(res) = emoji_pair(name) {
        return res;
    }

    let upper = name.to_uppercase();
    let tokens: Vec<&str> = split_re().split(&upper).filter(|t| !t.is_empty()).collect();

    // Pass 1: long tags matched as substring.
    for (tags, code) in TAG_MAP {
        if tags
            .iter()
            .any(|t| t.chars().count() >= 4 && upper.contains(*t))
        {
            return flag_for(code);
        }
    }

    // Pass 2: short tags matched as whole token.
    for (tags, code) in TAG_MAP {
        if tags
            .iter()
            .any(|t| t.chars().count() < 4 && tokens.contains(t))
        {
            return flag_for(code);
        }
    }

    // Fallback: 🌐 / XX
    CountryFlagResult {
        flag_emoji: "\u{1F310}".to_string(),
        country_code: "XX".to_string(),
    }
}

/// Tolerant base64 decoder: strips whitespace, accepts standard or URL-safe
/// alphabets and optional padding.
pub fn decode_base64_flexible(input: &str) -> Option<Vec<u8>> {
    let cleaned: String = input
        .chars()
        .filter(|c| !c.is_whitespace())
        .map(|c| match c {
            '-' => '+',
            '_' => '/',
            _ => c,
        })
        .collect();
    let trimmed = cleaned.trim_end_matches('=');
    if trimmed.is_empty() {
        return None;
    }
    let rem = trimmed.len() % 4;
    let mut padded = trimmed.to_string();
    if rem != 0 {
        for _ in 0..(4 - rem) {
            padded.push('=');
        }
    }
    base64::engine::general_purpose::STANDARD
        .decode(&padded)
        .ok()
        .or_else(|| {
            base64::engine::general_purpose::STANDARD_NO_PAD
                .decode(trimmed)
                .ok()
        })
}

/// Mirrors `java.net.URLDecoder.decode(value, "UTF-8")`.
pub fn url_decode_java(raw: &str) -> String {
    let bytes = raw.as_bytes();
    let mut out: Vec<u8> = Vec::with_capacity(bytes.len());
    let mut i = 0usize;
    while i < bytes.len() {
        let b = bytes[i];
        if b == b'+' {
            out.push(b' ');
            i += 1;
            continue;
        }
        if b == b'%' && i + 2 < bytes.len() {
            if let Ok(hex) = std::str::from_utf8(&bytes[i + 1..i + 3]) {
                if let Ok(v) = u8::from_str_radix(hex, 16) {
                    out.push(v);
                    i += 3;
                    continue;
                }
            }
        }
        out.push(b);
        i += 1;
    }
    String::from_utf8(out).unwrap_or_else(|_| raw.to_string())
}

fn parse_userinfo(raw: &str) -> Option<(i64, i64, i64, i64)> {
    let mut map: HashMap<String, String> = HashMap::new();
    for part in raw.split([';', ' ', '\t', '\n', '\r']) {
        let idx = match part.find('=') {
            Some(idx) if idx > 0 => idx,
            _ => continue,
        };
        let key = part[..idx].trim().to_lowercase();
        let value = part[idx + 1..].trim().to_string();
        if !key.is_empty() {
            map.insert(key, value);
        }
    }
    if map.is_empty() {
        return None;
    }
    let get = |k: &str| map.get(k).and_then(|v| v.parse::<i64>().ok()).unwrap_or(0);
    Some((get("upload"), get("download"), get("total"), get("expire")))
}

fn decode_header(raw: Option<&str>) -> Option<String> {
    let raw = raw?;
    if raw.trim().is_empty() {
        return None;
    }
    let value = raw.trim();
    if let Some(rest) = value
        .get(..7)
        .filter(|s| s.eq_ignore_ascii_case("base64:"))
        .and_then(|_| value.get(7..))
    {
        let payload = rest.trim();
        let decoded = decode_base64_flexible(payload)
            .and_then(|bytes| String::from_utf8(bytes).ok())
            .filter(|s| !s.trim().is_empty());
        return Some(decoded.unwrap_or_else(|| payload.to_string()));
    }
    if value.contains('%') {
        return Some(url_decode_java(value));
    }
    Some(value.to_string())
}

fn header_str<'a>(headers: &'a HashMap<String, String>, key: &str) -> Option<&'a str> {
    headers.get(key).map(|v| v.as_str())
}

/// Parses subscription headers from a JSON object of header name -> value.
pub fn parse_subscription_headers(
    headers_json: &str,
    fallback_title: Option<&str>,
) -> SubscriptionMeta {
    let mut headers: HashMap<String, String> = HashMap::new();
    if let Ok(Value::Object(obj)) = serde_json::from_str::<Value>(headers_json) {
        for (k, v) in obj {
            let value = match v {
                Value::String(s) => s,
                other => other.as_str().map(|s| s.to_string()).unwrap_or_default(),
            };
            headers.insert(k.trim().to_lowercase(), value);
        }
    }

    let userinfo = header_str(&headers, "subscription-userinfo").and_then(parse_userinfo);

    let interval = header_str(&headers, "profile-update-interval")
        .and_then(|v| v.trim().parse::<i32>().ok())
        .map(|v| v.clamp(1, MAX_INTERVAL))
        .unwrap_or(DEFAULT_INTERVAL);

    let title = decode_header(header_str(&headers, "profile-title"))
        .filter(|t| !t.trim().is_empty())
        .or_else(|| {
            fallback_title
                .filter(|t| !t.trim().is_empty())
                .map(|t| t.to_string())
        });

    SubscriptionMeta {
        title,
        upload_bytes: userinfo.map(|u| u.0).unwrap_or(0),
        download_bytes: userinfo.map(|u| u.1).unwrap_or(0),
        total_bytes: userinfo.map(|u| u.2).unwrap_or(0),
        expire_epoch_sec: userinfo.map(|u| u.3).unwrap_or(0),
        update_interval_hours: interval,
        support_url: header_str(&headers, "support-url")
            .map(|v| v.trim().to_string())
            .filter(|v| !v.is_empty()),
        web_page_url: header_str(&headers, "profile-web-page-url")
            .map(|v| v.trim().to_string())
            .filter(|v| !v.is_empty()),
        announce: decode_header(header_str(&headers, "announce")).filter(|a| !a.trim().is_empty()),
        is_encrypted: false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolves_emoji_and_tokens() {
        assert_eq!(resolve_country_flag("🇩🇪 node").country_code, "DE");
        assert_eq!(resolve_country_flag("DEU-1").country_code, "DE");
        assert_eq!(resolve_country_flag("unknown").country_code, "XX");
        assert_eq!(resolve_country_flag("unknown").flag_emoji, "\u{1F310}");
    }

    #[test]
    fn parses_headers() {
        let json =
            r#"{"Profile-Title": "base64:SGVsbG8=", "Subscription-Userinfo": "upload=1; total=2"}"#;
        let meta = parse_subscription_headers(json, Some("fb"));
        assert_eq!(meta.title.as_deref(), Some("Hello"));
        assert_eq!(meta.total_bytes, 2);
        assert_eq!(meta.update_interval_hours, 12);
    }
}
