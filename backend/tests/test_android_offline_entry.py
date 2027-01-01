from __future__ import annotations

from pathlib import Path


import os

PROJECT_ROOT = Path(__file__).resolve().parents[2]
# With a previous Android checkout, also exercise the original WebView contracts.
LEGACY = Path(os.getenv("STUDIO_LEGACY_ROOT") or PROJECT_ROOT)
NATIVE = PROJECT_ROOT.parent / "app/src/main"
KOTLIN = NATIVE / "java/studio/nativeapp"



def test_android_unreachable_pc_opens_offline_gallery() -> None:
    if not (LEGACY / "android").is_dir():
        shell = (KOTLIN / "AppShell.kt").read_text(encoding="utf-8")
        gallery = (KOTLIN / "GalleryScreen.kt").read_text(encoding="utf-8")
        assert "2->Gallery(s)" in shell
        assert "s.db.file(e.id)" in gallery and "if(file.exists())" in gallery
        assert "currentPeer()" not in gallery
        assert all("android.webkit.WebView" not in p.read_text(encoding="utf-8") for p in KOTLIN.glob("*.kt"))
        return
    source = (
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

    transition = source.split(
        "private void showOfflineGalleryOrConnection", 1
    )[1].split("private void showOfflineGallery()", 1)[0]
    open_gallery = source.split("private void showOfflineGallery()", 1)[1].split(
        "private void refreshOfflineGalleryButton", 1
    )[0]
    refresh_button = source.split(
        "private void refreshOfflineGalleryButton", 1
    )[1].split("private void startOfflineGallerySync", 1)[0]

    assert "showOfflineGallery();" in transition
    assert "hasImages()" not in transition
    assert "hasImages()" not in open_gallery
    assert "setVisibility(View.VISIBLE)" in refresh_button
