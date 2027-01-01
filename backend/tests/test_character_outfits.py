from __future__ import annotations


def _preset(client, name="아리아"):
    return client.post(
        "/api/presets",
        json={
            "name": name,
            "tag_name": name,
            "subject_type": "girl",
            "prompt": "girl, silver hair, blue eyes",
            "negative_prompt": "short hair",
        },
    ).json()


def test_outfits_crud_and_listed_under_their_character(client):
    preset = _preset(client)
    created = client.post(
        f"/api/presets/{preset['id']}/outfits",
        json={"name": "교복", "prompt": "school uniform, red ribbon", "negative_prompt": "armor"},
    )
    assert created.status_code == 201
    outfit = created.json()
    assert outfit["preset_id"] == preset["id"]

    duplicate = client.post(f"/api/presets/{preset['id']}/outfits", json={"name": "교복", "prompt": "x"})
    assert duplicate.status_code == 409
    assert client.post("/api/presets/missing/outfits", json={"name": "a", "prompt": "x"}).status_code == 404

    updated = client.put(f"/api/outfits/{outfit['id']}", json={"name": "여름 교복", "prompt": "summer uniform"})
    assert updated.status_code == 200 and updated.json()["name"] == "여름 교복"

    listed = client.get("/api/presets").json()["items"][0]
    assert [item["name"] for item in listed["outfits"]] == ["여름 교복"]

    assert client.delete(f"/api/outfits/{outfit['id']}").status_code == 204
    assert client.get("/api/presets").json()["items"][0]["outfits"] == []
    assert client.delete(f"/api/outfits/{outfit['id']}").status_code == 404


def test_deleting_a_character_deletes_its_outfits(client):
    preset = _preset(client)
    outfit = client.post(f"/api/presets/{preset['id']}/outfits", json={"name": "수영복", "prompt": "swimsuit"}).json()
    assert client.delete(f"/api/presets/{preset['id']}").status_code == 204
    assert client.app.state.services.database.get_outfit(outfit["id"]) is None


def test_job_appends_the_picked_outfit_to_that_character_only(client, monkeypatch):
    services = client.app.state.services
    services.credentials.token = "pst-test-token"
    monkeypatch.setattr(services.rate_limiter, "check", lambda request: None)
    aria = _preset(client, "아리아")
    nova = _preset(client, "노바")
    outfit = client.post(
        f"/api/presets/{aria['id']}/outfits",
        json={"name": "교복", "prompt": "school uniform", "negative_prompt": "armor"},
    ).json()
    other = client.post(f"/api/presets/{nova['id']}/outfits", json={"name": "드레스", "prompt": "red dress"}).json()

    response = client.post(
        "/api/jobs",
        json={
            "mode": "txt2img",
            "model": "nai-diffusion-5-full",
            "description_prompt": "classroom",
            "character_preset_ids": [aria["id"], nova["id"]],
            # An outfit of a different character must not leak in.
            "character_outfit_ids": {aria["id"]: outfit["id"], nova["id"]: outfit["id"]},
            "parameters": {"width": 1024, "height": 1024},
        },
    )
    assert response.status_code == 202
    request = response.json()["request"]
    first, second = request["character_snapshot"]
    assert first["prompt"] == "girl, silver hair, blue eyes, school uniform"
    assert first["negative_prompt"] == "short hair, armor"
    assert first["outfit"] == {"id": outfit["id"], "name": "교복"}
    assert second["prompt"] == "girl, silver hair, blue eyes"
    assert "outfit" not in second
    assert "character_outfit_ids" not in request
    assert other["id"]


def test_draft_keeps_outfit_picks_when_an_older_client_saves(client):
    preset = _preset(client)
    outfit = client.post(f"/api/presets/{preset['id']}/outfits", json={"name": "교복", "prompt": "uniform"}).json()
    draft = client.get("/api/generation-draft").json()
    draft["character_preset_ids"] = [preset["id"]]
    draft["character_outfit_ids"] = {preset["id"]: outfit["id"]}
    client.put("/api/generation-draft/sync", json={"client_id": "new-client-1", "draft": draft})

    older = dict(draft)
    older.pop("character_outfit_ids")
    saved = client.put("/api/generation-draft/sync", json={"client_id": "old-client-1", "draft": older}).json()
    assert saved["draft"]["character_outfit_ids"] == {preset["id"]: outfit["id"]}
