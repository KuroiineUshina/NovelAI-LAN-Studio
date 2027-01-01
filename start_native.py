"""Run an isolated preview unless the owner selects the existing library."""
import argparse
import os
import sqlite3
import sys
from contextlib import closing
from datetime import datetime
from pathlib import Path

from backend.app import autostart
from backend.app.config import AppPaths
from backend.app.launcher import main, port_available


def backup_existing(path: Path) -> Path:
    backup = path.with_name("native-backup-" + datetime.now().strftime("%Y%m%d-%H%M%S-%f") + ".db")
    # Create exclusively, even if another launcher races this process.
    with backup.open("xb"):
        pass
    with closing(sqlite3.connect(path.resolve().as_uri()+"?mode=ro", uri=True)) as source, closing(sqlite3.connect(backup)) as dest:
        source.backup(dest)
        if dest.execute("PRAGMA quick_check").fetchone()[0] != "ok":
            raise SystemExit("Backup check failed")
    return backup


def start(argv=None):
    parser = argparse.ArgumentParser()
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--existing-library", action="store_true")
    modes.add_argument("--native-login")
    parser.add_argument("--library", type=Path)
    parser.add_argument("--no-tray", action="store_true")
    parser.add_argument("--no-browser", action="store_true")
    args = parser.parse_args(argv)
    if bool(args.library) != bool(args.native_login):
        parser.error("Login requires an existing library and its identity.")
    live = args.existing_library or bool(args.native_login)
    port = 8787 if live else 8788
    if not port_available("0.0.0.0", port):
        raise SystemExit(f"Port {port} is in use. Close the old studio first.")
    autostart.configure_source_launcher()
    if live:
        root = (args.library or AppPaths.from_environment().root).resolve()
        path = AppPaths(root).database
        if not path.is_file():
            raise SystemExit("Existing PC database not found.")
        if args.native_login:
            if autostart.source_identity(root) != args.native_login:
                raise SystemExit("Library identity changed. Start manually.")
            autostart.configure_source_launcher(Path(__file__), root)
            if not autostart.get_autostart_status()["enabled"]:
                raise SystemExit("Login startup not enabled for this library.")
        else:
            print("Existing PC library:", path)
            if input("Back up the database and enable live syncing? Type SYNC to continue: ") != "SYNC":
                return 1
            print("Database backup:", backup_existing(path))
            autostart.configure_source_launcher(Path(__file__), root)
        os.environ["NOVELAI_STUDIO_DATA_DIR"] = str(root)
    else:
        base = Path(os.getenv("LOCALAPPDATA") or Path.home() / "AppData" / "Local")
        os.environ["NOVELAI_STUDIO_DATA_DIR"] = str(base / "LAN-Studio-Native-Preview")
        os.environ["NOVELAI_STUDIO_CREDENTIAL_SERVICE"] = "LAN-Studio-Native-Preview"
        os.environ.pop("NOVELAI_API_TOKEN", None)
    params = [sys.argv[0], "--port", str(port)]
    if args.no_tray or not live:
        params.append("--no-tray")
    if args.no_browser or args.native_login:
        params.append("--no-browser")
    old = sys.argv
    try:
        sys.argv = params
        return main()
    finally:
        sys.argv = old
        autostart.configure_source_launcher()


if __name__ == "__main__":
    raise SystemExit(start())

