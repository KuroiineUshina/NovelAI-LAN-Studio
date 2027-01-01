import sqlite3
from contextlib import closing

from backend.app.config import AppPaths
from backend.app.launcher import main
from start_native import backup_existing


def backup_before_first_sync():
    path = AppPaths.from_environment().database
    if not path.is_file():
        return
    with closing(sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)) as db:
        migrated = db.execute(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='native_identity'"
        ).fetchone()
    if not migrated:
        backup_existing(path)


if __name__ == "__main__":
    backup_before_first_sync()
    raise SystemExit(main())
