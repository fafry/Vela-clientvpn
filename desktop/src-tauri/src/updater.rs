use serde::{Deserialize, Serialize};

const LATEST_RELEASE_URL: &str =
    "https://api.github.com/repos/fafry/Vela-clientvpn/releases/latest";

#[derive(Deserialize, Clone, Debug)]
pub struct GitHubAssetDto {
    pub name: String,
    pub browser_download_url: String,
    #[serde(default)]
    pub size: u64,
}

#[derive(Deserialize, Clone, Debug)]
pub struct GitHubReleaseDto {
    pub tag_name: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub html_url: String,
    #[serde(default)]
    pub assets: Vec<GitHubAssetDto>,
    #[serde(default)]
    pub draft: bool,
    #[serde(default)]
    pub prerelease: bool,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct DesktopUpdateInfo {
    pub current_version: String,
    pub latest_version: String,
    pub update_available: bool,
    pub release_url: String,
    pub asset_name: Option<String>,
    pub asset_download_url: Option<String>,
    pub asset_size_bytes: Option<u64>,
}

fn parse_semver(raw: &str) -> Option<(u64, u64, u64)> {
    let trimmed = raw
        .trim()
        .trim_start_matches(['v', 'V'])
        .split(['-', '+'])
        .next()?;
    let mut parts = trimmed.split('.');
    let major = parts.next()?.parse().ok()?;
    let minor = parts.next()?.parse().ok()?;
    let patch = parts.next().unwrap_or("0").parse().ok()?;
    Some((major, minor, patch))
}

pub fn select_desktop_asset<'a>(
    assets: &'a [GitHubAssetDto],
    target_os: &str,
) -> Option<&'a GitHubAssetDto> {
    match target_os {
        "windows" => assets
            .iter()
            .find(|a| {
                let l = a.name.to_lowercase();
                l.starts_with("vela-desktop-") && l.ends_with("-windows-x64-setup.exe")
            })
            .or_else(|| {
                assets.iter().find(|a| {
                    let l = a.name.to_lowercase();
                    l.starts_with("vela-desktop-")
                        && (l.ends_with(".exe") || l.ends_with(".msi"))
                        && l.contains("windows")
                })
            }),
        "linux" => assets
            .iter()
            .find(|a| {
                let l = a.name.to_lowercase();
                l.starts_with("vela-desktop-") && l.ends_with("-linux-x64.appimage")
            })
            .or_else(|| {
                assets.iter().find(|a| {
                    let l = a.name.to_lowercase();
                    l.starts_with("vela-desktop-") && l.ends_with("-linux-x64.deb")
                })
            }),
        _ => None,
    }
}

fn is_trusted_github_https_url(raw: &str) -> bool {
    let trimmed = raw.trim();
    if !trimmed.starts_with("https://") {
        return false;
    }
    let rest = &trimmed["https://".len()..];
    let host = rest.split(['/', '?', '#']).next().unwrap_or("").to_ascii_lowercase();
    matches!(
        host.as_str(),
        "github.com" | "objects.githubusercontent.com" | "release-assets.githubusercontent.com"
    )
}

pub async fn check_desktop_update(client: &reqwest::Client) -> Result<DesktopUpdateInfo, String> {
    let current = env!("CARGO_PKG_VERSION").to_string();
    let mut resp = client
        .get(LATEST_RELEASE_URL)
        .header("Accept", "application/vnd.github+json")
        .header("User-Agent", format!("VelaDesktop/{current}"))
        .send()
        .await
        .map_err(|e| format!("Не удалось связаться с GitHub: {e}"))?;

    if !resp.status().is_success() {
        return Err(format!("GitHub API вернул HTTP {}", resp.status().as_u16()));
    }
    const MAX_UPDATER_BYTES: usize = 1024 * 1024;
    let mut buf = Vec::new();
    while let Some(chunk) = resp
        .chunk()
        .await
        .map_err(|e| format!("Ошибка чтения ответа GitHub API: {e}"))?
    {
        if buf.len().saturating_add(chunk.len()) > MAX_UPDATER_BYTES {
            return Err("Ответ GitHub API превышает допустимый размер".to_string());
        }
        buf.extend_from_slice(&chunk);
    }
    let release: GitHubReleaseDto = serde_json::from_slice(&buf)
        .map_err(|e| format!("Ошибка разбора ответа GitHub API: {e}"))?;
    let safe_release_url = if is_trusted_github_https_url(&release.html_url) {
        release.html_url
    } else {
        "https://github.com/fafry/Vela-clientvpn/releases".to_string()
    };
    if release.draft || release.prerelease {
        return Ok(DesktopUpdateInfo {
            current_version: current.clone(),
            latest_version: current,
            update_available: false,
            release_url: safe_release_url,
            asset_name: None,
            asset_download_url: None,
            asset_size_bytes: None,
        });
    }

    let latest_clean = release
        .tag_name
        .trim()
        .trim_start_matches(['v', 'V'])
        .to_string();
    let update_available = match (parse_semver(&release.tag_name), parse_semver(&current)) {
        (Some(remote), Some(local)) => remote > local,
        _ => false,
    };
    let asset = select_desktop_asset(&release.assets, std::env::consts::OS);
    let safe_asset_url = asset
        .map(|a| a.browser_download_url.clone())
        .filter(|u| is_trusted_github_https_url(u));

    Ok(DesktopUpdateInfo {
        current_version: current,
        latest_version: latest_clean,
        update_available,
        release_url: safe_release_url,
        asset_name: asset.map(|a| a.name.clone()),
        asset_download_url: safe_asset_url,
        asset_size_bytes: asset.map(|a| a.size),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mixed_assets() -> Vec<GitHubAssetDto> {
        vec![
            GitHubAssetDto {
                name: "Vela-v1.5.0-arm64-v8a.apk".into(),
                browser_download_url: "https://example.com/arm64.apk".into(),
                size: 100,
            },
            GitHubAssetDto {
                name: "Vela-v1.5.0-armeabi-v7a.apk".into(),
                browser_download_url: "https://example.com/armv7.apk".into(),
                size: 90,
            },
            GitHubAssetDto {
                name: "Vela-Desktop-v1.5.0-windows-x64-setup.exe".into(),
                browser_download_url: "https://example.com/win.exe".into(),
                size: 200,
            },
            GitHubAssetDto {
                name: "Vela-Desktop-v1.5.0-linux-x64.AppImage".into(),
                browser_download_url: "https://example.com/linux.AppImage".into(),
                size: 300,
            },
            GitHubAssetDto {
                name: "Vela-Desktop-v1.5.0-linux-x64.deb".into(),
                browser_download_url: "https://example.com/linux.deb".into(),
                size: 250,
            },
            GitHubAssetDto {
                name: "SHA256SUMS.txt".into(),
                browser_download_url: "https://example.com/SHA256SUMS.txt".into(),
                size: 10,
            },
        ]
    }

    #[test]
    fn picks_only_current_platform_desktop_asset() {
        let assets = mixed_assets();
        let win = select_desktop_asset(&assets, "windows").unwrap();
        assert_eq!(win.name, "Vela-Desktop-v1.5.0-windows-x64-setup.exe");

        let linux = select_desktop_asset(&assets, "linux").unwrap();
        assert_eq!(linux.name, "Vela-Desktop-v1.5.0-linux-x64.AppImage");
    }

    #[test]
    fn compares_semver_correctly() {
        assert!(parse_semver("v1.5.0").unwrap() > parse_semver("0.1.0").unwrap());
        assert!(parse_semver("1.2.3").unwrap() == parse_semver("v1.2.3").unwrap());
    }
}
