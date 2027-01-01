from __future__ import annotations

import sqlite3

from backend.app.database import Database


def test_quality_preset_round_trips_generation_settings(client):
    created = client.post(
        "/api/quality-presets",
        json={
            "name": "애니 고품질",
            "prompt": "masterpiece, best quality",
            "negative_prompt": "lowres",
            "settings": {"guidance": 5.5, "guidance_rescale": 0.2, "steps": 28, "sampler": "k_euler_ancestral", "noise_schedule": "karras"},
        },
    )
    assert created.status_code == 201
    preset = created.json()
    assert preset["settings"] == {
        "steps": 28,
        "guidance": 5.5,
        "guidance_rescale": 0.2,
        "sampler": "k_euler_ancestral",
        "noise_schedule": "karras",
    }
    assert "settings_json" not in preset

    updated = client.put(
        f"/api/quality-presets/{preset['id']}",
        json={"name": "애니 고품질", "prompt": "masterpiece", "settings": {"guidance": 6}},
    )
    assert updated.status_code == 200
    assert updated.json()["settings"] == {"guidance": 6.0}

    plain = client.post("/api/quality-presets", json={"name": "기본", "prompt": "best quality"}).json()
    assert plain["settings"] == {}
    listed = {item["name"]: item["settings"] for item in client.get("/api/quality-presets").json()["items"]}
    assert listed == {"애니 고품질": {"guidance": 6.0}, "기본": {}}


def test_quality_preset_rejects_out_of_range_settings(client):
    response = client.post(
        "/api/quality-presets",
        json={"name": "잘못", "prompt": "x", "settings": {"guidance": 99, "noise_schedule": "linear"}},
    )
    assert response.status_code == 422


def test_existing_quality_presets_gain_empty_settings(tmp_path):
    path = tmp_path / "old.db"
    connection = sqlite3.connect(path)
    connection.executescript(
        """CREATE TABLE quality_prompt_presets (
               id TEXT PRIMARY KEY, name TEXT NOT NULL UNIQUE COLLATE NOCASE, prompt TEXT NOT NULL,
               negative_prompt TEXT NOT NULL DEFAULT '', sort_order INTEGER NOT NULL DEFAULT 0,
               created_at TEXT NOT NULL, updated_at TEXT NOT NULL);
           INSERT INTO quality_prompt_presets VALUES ('p1','옛 프리셋','masterpiece','',0,'2026-01-01','2026-01-01');"""
    )
    connection.close()
    database = Database(path)
    database.initialize()
    assert database.get_quality_prompt_preset("p1")["settings"] == {}


def _job(client, preset_id, quality_prompt):
    return client.post(
        "/api/jobs",
        json={
            "mode": "txt2img",
            "model": "nai-diffusion-5-full",
            "quality_prompt": quality_prompt,
            "description_prompt": "night city",
            "quality_preset_id": preset_id,
            "parameters": {"width": 1024, "height": 1024},
        },
    )


def test_job_records_the_quality_preset_and_whether_it_was_edited(client, monkeypatch):
    services = client.app.state.services
    services.credentials.token = "pst-test-token"
    # Several submissions back to back would otherwise hit the double-click guard.
    monkeypatch.setattr(services.rate_limiter, "check", lambda request: None)
    preset = client.post(
        "/api/quality-presets", json={"name": "애니 고품질", "prompt": "masterpiece, best quality"}
    ).json()

    same = _job(client, preset["id"], "masterpiece, best quality").json()["request"]
    assert same["quality_preset"] == {"id": preset["id"], "name": "애니 고품질", "modified": False}
    assert "quality_preset_id" not in same

    edited = _job(client, preset["id"], "masterpiece, best quality, extra").json()["request"]
    assert edited["quality_preset"]["modified"] is True

    missing = _job(client, "deleted-preset", "masterpiece").json()["request"]
    assert "quality_preset" not in missing
    assert "quality_preset" not in _job(client, None, "masterpiece").json()["request"]


def test_quality_presets_are_listed_by_name_not_creation_counter(client):
    for index, name in enumerate(["08", "웹툰", "003", "01", "🌟", "017", "02", "001"]):
        # Colliding and out-of-order counters, like the ones real installs accumulated.
        client.post("/api/quality-presets", json={"name": name, "prompt": "x", "sort_order": 80 - index})
    names = [item["name"] for item in client.get("/api/quality-presets").json()["items"]]
    assert names == ["01", "02", "08", "001", "003", "017", "웹툰", "🌟"]


def test_quality_presets_with_a_note_after_the_number_keep_number_order(client):
    for name in ["03", "02 말랑 귀여운풍", "10 3D 블렌더 질감", "01", "09 3/4 각도 고정", "001 메모", "웹툰"]:
        client.post("/api/quality-presets", json={"name": name, "prompt": "x"})
    names = [item["name"] for item in client.get("/api/quality-presets").json()["items"]]
    assert names == ["01", "02 말랑 귀여운풍", "03", "09 3/4 각도 고정", "10 3D 블렌더 질감", "001 메모", "웹툰"]
