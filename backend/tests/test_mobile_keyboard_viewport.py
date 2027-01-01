from __future__ import annotations

from pathlib import Path


import os

PROJECT_ROOT = Path(__file__).resolve().parents[2]
# With a previous Android checkout, also exercise the original WebView contracts.
LEGACY = Path(os.getenv("STUDIO_LEGACY_ROOT") or PROJECT_ROOT)
NATIVE = PROJECT_ROOT.parent / "app/src/main"
KOTLIN = NATIVE / "java/studio/nativeapp"



def test_android_keyboard_uses_platform_insets_or_webview_overlay() -> None:
    if not (LEGACY / "android").is_dir():
        manifest = (NATIVE / "AndroidManifest.xml").read_text(encoding="utf-8")
        assert 'android:windowSoftInputMode="adjustResize"' in manifest
        assert ".imePadding()" in (KOTLIN / "AppShell.kt").read_text(encoding="utf-8")
        assert "interactive-widget=overlays-content" in (PROJECT_ROOT / "frontend/index.html").read_text(encoding="utf-8")
        return
    manifest = (
        LEGACY / "android" / "app" / "src" / "main" / "AndroidManifest.xml"
    ).read_text(encoding="utf-8")

    assert 'android:windowSoftInputMode="adjustNothing"' in manifest
    assert 'android:windowSoftInputMode="adjustResize"' not in manifest


def test_mobile_web_viewport_requests_keyboard_overlay() -> None:
    document = (PROJECT_ROOT / "frontend" / "index.html").read_text(encoding="utf-8")

    assert "interactive-widget=overlays-content" in document


def test_android_back_button_delegates_to_each_active_app_surface() -> None:
    app = (PROJECT_ROOT / "frontend" / "src" / "App.tsx").read_text(
        encoding="utf-8"
    )
    if not (LEGACY / "android").is_dir():
        assert "NovelAIStudioBack" in app and "tabHistoryRef.current.pop()" in app
        assert 'new Event("novelai-system-back", { cancelable: true })' in app
        assert "BackHandler(" in (KOTLIN / "AppShell.kt").read_text(encoding="utf-8")
        assert "Dialog(close" in (KOTLIN / "GalleryScreen.kt").read_text(encoding="utf-8")
        return
    activity = (
        LEGACY
        / "android"
        / "app"
        / "src"
        / "main"
        / "java"
        / "com"
        / "novelai"
        / "lanstudio"
        / "MainActivity.java"
    ).read_text(encoding="utf-8")
    offline = (
        LEGACY
        / "android"
        / "app"
        / "src"
        / "main"
        / "java"
        / "com"
        / "novelai"
        / "lanstudio"
        / "OfflineGalleryPage.java"
    ).read_text(encoding="utf-8")

    assert "NovelAIStudioBack" in app
    assert "tabHistoryRef.current.pop()" in app
    assert 'new Event("novelai-system-back", { cancelable: true })' in app

    assert "window.OfflineGalleryBack" in offline

    assert "requestWebBack(" in activity
    assert "window.NovelAIStudioBack" in activity
    assert "Standalone" not in activity.replace("LegacyStandaloneCleanup", "")
    assert "window.OfflineGalleryBack" in activity
