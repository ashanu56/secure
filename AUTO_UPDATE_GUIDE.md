# VoiceRecorderApp Auto-Update Guide

This app supports automatic updates from GitHub Releases. When a new version is available, users will see an update card on the home screen.

## Setup (One-Time)

### 1. Configure Your GitHub Repository

Open `AppUpdater.java` and update these constants with your GitHub details:

```java
public static final String GITHUB_OWNER = "YOUR_GITHUB_USERNAME";
public static final String GITHUB_REPO = "VoiceRecorderApp";
```

### 2. Update Version Numbers

Before each release, update the version in `app/build.gradle`:

```gradle
defaultConfig {
    versionCode 2        // Increment this (integer)
    versionName "1.1"    // Update this (semantic version)
}
```

## Release Workflow

### Step 1: Build the Release APK

```bash
cd VoiceRecorderApp
./gradlew assembleRelease
```

The APK will be at: `app/build/outputs/apk/release/app-release.apk`

### Step 2: Create a GitHub Release

1. Go to your GitHub repo → **Releases** → **Create a new release**

2. **Tag version**: Use format `v1.1` (must match versionName with 'v' prefix)

3. **Release title**: e.g., "Version 1.1 - New Features"

4. **Description**: Add release notes (these show in the app)

5. **Attach the APK**: Drag `app-release.apk` to the release

6. Click **Publish release**

### Example Release Structure

```
Tag: v1.1
Title: Version 1.1 - Bug Fixes
Body: 
- Fixed location tracking
- Improved battery usage
- Added new admin features

Assets:
- app-release.apk (attached file)
```

## How It Works

1. **On app startup**, the app checks `https://api.github.com/repos/{owner}/{repo}/releases/latest`

2. **Version comparison**: Compares the release tag (e.g., `v1.1`) with the current app version

3. **If newer version found**: Shows an update card with:
   - Version info (current → new)
   - Release notes
   - Download button

4. **Download**: Uses Android's DownloadManager for reliable background downloading

5. **Install**: Opens Android's package installer (user must confirm)

## User Experience

### Update Available
When an update is available, users see a blue card at the bottom of the home screen:
- "🔄 Update Available"
- Version transition (e.g., "v1.0 → v1.1")
- Release notes preview
- "Download" and "Later" buttons

### Manual Check
Users can **long-press the version number** at the bottom of the screen to manually check for updates.

### Permissions
On Android 8+, users need to allow "Install from unknown sources" for this app. The app will prompt and redirect to settings if needed.

## Troubleshooting

### "No APK found in latest release"
Make sure your GitHub release has an `.apk` file attached.

### "GitHub API error: 404"
Check that `GITHUB_OWNER` and `GITHUB_REPO` are correct, and the repo is public.

### "GitHub API error: 403"
You've hit GitHub's rate limit (60 requests/hour for unauthenticated). Wait and try again.

### Download fails
- Ensure the device has internet
- Check if storage is available
- The APK must be under ~100MB for reliable download

## Security Notes

1. **Sign your APKs**: Always use the same signing key. Android won't install updates signed with a different key.

2. **Public repo required**: GitHub API for unauthenticated requests only works with public repos. For private repos, you'd need to add a GitHub token (not recommended for shipped apps).

3. **HTTPS only**: All downloads use HTTPS for security.

## Version Comparison Logic

The app uses semantic versioning comparison:
- `1.1` > `1.0`
- `1.1.1` > `1.1`
- `2.0` > `1.9.9`

Supports version suffixes like `1.0-beta`, `1.0rc1` (numeric part is compared).
