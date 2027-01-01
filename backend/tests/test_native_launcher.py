"""No process binding, actual Windows login registry access or existing user databases."""
import os
import sqlite3
import sys
import uuid
from contextlib import closing
from pathlib import Path

import pytest
import start_native
from backend.app import autostart
from backend.app.config import AppPaths


class MemoryRunKey:
    def __init__(self):
        self.current = None

    def read(self, name):
        return self.current

    def write(self, name, value):
        self.current = value

    def delete(self, name):
        self.current = None


@pytest.fixture
def isolated(tmp_path, monkeypatch):
    base = tmp_path / "studio data"
    path = AppPaths(base).database
    path.parent.mkdir(parents=True)
    sid = str(uuid.uuid4())
    with closing(sqlite3.connect(path)) as c, c:
        c.execute("CREATE TABLE native_identity(slot INTEGER PRIMARY KEY,server TEXT NOT NULL)")
        c.execute("INSERT INTO native_identity VALUES(1,?)",(sid,))
    monkeypatch.setenv("NOVELAI_STUDIO_DATA_DIR",str(base))
    monkeypatch.setenv("LOCALAPPDATA",str(tmp_path))
    monkeypatch.setenv("NOVELAI_STUDIO_CREDENTIAL_SERVICE","fake-local")
    monkeypatch.setenv("NOVELAI_API_TOKEN","test-only")
    monkeypatch.setattr(start_native,"port_available",lambda *args: True)
    monkeypatch.setattr(start_native,"main",lambda: list(sys.argv[1:]))
    try:
        yield base,sid
    finally:
        autostart.configure_source_launcher()


def test_preview_does_not_register_or_inherit_existing_account(isolated):
    base, _ = isolated
    assert start_native.start([])==["--port","8788","--no-tray"]
    assert os.environ["NOVELAI_STUDIO_DATA_DIR"]!=str(base)
    assert os.environ["NOVELAI_STUDIO_CREDENTIAL_SERVICE"]=="LAN-Studio-Native-Preview"
    assert "NOVELAI_API_TOKEN" not in os.environ
    assert not list((base/"data").glob("native-backup*"))


def test_manual_requires_consent_and_backup_before_start(isolated,monkeypatch):
    base,sid=isolated
    monkeypatch.setattr("builtins.input",lambda _: "cancel")
    assert start_native.start(["--existing-library"])==1
    assert not list((base/"data").glob("native-backup*"))
    monkeypatch.setattr("builtins.input",lambda _: "SYNC")
    assert start_native.start(["--existing-library"])==["--port","8787"]
    copies=list((base/"data").glob("native-backup*"))
    assert len(copies)==1
    with closing(sqlite3.connect(copies[0])) as c:
        assert c.execute("SELECT server FROM native_identity").fetchone()[0]==sid


def test_source_tray_login_checks_identity_and_explicit_registration(isolated,monkeypatch):
    base,sid=isolated
    script=Path(start_native.__file__)
    fake_python=base/"demo pythonw.exe"
    fake_python.touch()
    command=autostart.source_command(script,base,fake_python)
    assert sid in command and "start_native.py" in command and '"' in command
    key=MemoryRunKey()
    win=autostart.WindowsAutostart(platform="win32",frozen=False,store=key,source_command=command)
    monkeypatch.setattr(autostart,"application_autostart",lambda:win)
    args=["--native-login",sid,"--library",str(base)]
    with pytest.raises(SystemExit):
        start_native.start(args)
    assert win.set_enabled(True)["enabled"]
    assert start_native.start(args)==["--port","8787","--no-browser"]
    assert not list((base/"data").glob("native-backup*"))
    with pytest.raises(SystemExit):
        start_native.start(["--native-login",str(uuid.uuid4()),"--library",str(base)])
    assert not win.set_enabled(False)["enabled"]
    with pytest.raises(SystemExit):
        start_native.start(args)

