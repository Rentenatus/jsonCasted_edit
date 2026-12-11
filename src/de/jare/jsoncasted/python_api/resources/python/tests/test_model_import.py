"""jce_model_import (concept §14): Description-JSON + payload -> real pydantic objects.
Round-trip against jce_model_export: export -> import -> deserialize -> serialize."""
import json
import typing
from typing import Optional

import pytest

pydantic = pytest.importorskip("pydantic")
from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel

import jce_model_export as exp
import jce_model_import as imp


class MainLogging(BaseModel):
    level: str = Field(description="log level as string")
    path: str


class AppConfig(BaseModel):
    """Root of the app configuration (mirrors the AppConfig example, concept §14.4)."""
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True)

    name: str
    count: int
    main_logging: MainLogging
    comments: list[str]
    retries: Optional[int] = None
    ratio: float = 1.0
    debug: bool = False


@pytest.fixture(scope="module")
def spec():
    return exp.export_description(AppConfig, model_name="PyConfig", doc="test config")


@pytest.fixture(scope="module")
def payload():
    return {
        "name": "alpha",
        "count": 3,
        "mainLogging": {"level": "10", "path": "./config/"},
        "comments": ["a", "b"],
        "ratio": 0.5,
        "debug": True,
        # retries omitted -> Optional default None
    }


class TestLoadDescription:
    def test_from_dict(self, spec):
        loaded = imp.load_description(spec)
        assert loaded["modelName"] == "PyConfig"
        assert loaded["rootNodeCast"] in loaded["describedTypes"]

    def test_from_path(self, spec, tmp_path):
        p = tmp_path / "descr.json"
        exp.write_description(spec, str(p))
        loaded = imp.load_description(str(p))
        assert loaded == spec

    def test_rejects_missing_root(self):
        with pytest.raises(ValueError, match="rootNodeCast"):
            imp.load_description({"modelName": "x", "describedTypes": {"a": {"fields": []}}})

    def test_rejects_field_without_type(self, spec):
        bad = json.loads(json.dumps(spec))
        bad["describedTypes"][bad["rootNodeCast"]]["fields"][0].pop("typeName")
        with pytest.raises(ValueError, match="typeName"):
            imp.load_description(bad)


class TestBuildClasses:
    def test_builds_one_class_per_described_type(self, spec):
        classes = imp.build_classes(spec)
        assert set(classes) == set(spec["describedTypes"])
        assert issubclass(classes[spec["rootNodeCast"]], BaseModel)

    def test_field_types_mapped(self, spec):
        classes = imp.build_classes(spec)
        root = classes[spec["rootNodeCast"]]
        fields = root.model_fields
        # camelCase alias became the JSON/field name
        assert "mainLogging" in fields
        assert fields["count"].annotation is int
        # pydantic fields with defaults are not required -> Optional on import
        assert fields["ratio"].annotation == Optional[float]
        assert fields["debug"].annotation == Optional[bool]
        assert fields["comments"].annotation == list[str]
        assert typing.get_origin(fields["retries"].annotation) is typing.Union

    def test_class_cache_returns_same_classes(self, spec):
        c1 = imp.build_classes(spec)
        c2 = imp.build_classes(spec)
        assert c1 is c2  # cache hit: identical dict, no class rebuild

    def test_changed_spec_builds_new_classes(self, spec):
        other = json.loads(json.dumps(spec))
        other["modelName"] = "PyConfig2"
        c3 = imp.build_classes(other)
        assert c3 is not imp.build_classes(spec)


class TestDeserializeSerialize:
    def test_deserialize_builds_real_python_objects(self, spec, payload):
        obj = imp.deserialize(payload, spec)
        assert type(obj).__name__ == "AppConfig"
        assert isinstance(obj, BaseModel)
        assert obj.name == "alpha"
        assert obj.count == 3 and isinstance(obj.count, int)
        assert isinstance(obj.mainLogging, BaseModel)
        assert obj.mainLogging.level == "10"
        assert obj.comments == ["a", "b"]
        assert obj.retries is None  # Optional default
        assert obj.ratio == 0.5 and obj.debug is True

    def test_deserialize_accepts_json_string(self, spec, payload):
        obj = imp.deserialize(json.dumps(payload), spec)
        assert obj.name == "alpha"

    def test_round_trip_export_import_export_stable(self, spec, payload):
        obj = imp.deserialize(payload, spec)
        out = imp.serialize(obj)
        # omitted Optional fields serialize as explicit null
        assert out == {**payload, "retries": None}

    def test_round_trip_description_stable(self, spec):
        # export -> load -> (classes) -> re-export of the *model shape* is stable:
        # same describedTypes keys and field names
        loaded = imp.load_description(spec)
        assert set(loaded["describedTypes"]) == set(spec["describedTypes"])
        for tname, tdef in spec["describedTypes"].items():
            names = [f["fieldName"] for f in tdef["fields"]]
            assert [f["fieldName"] for f in loaded["describedTypes"][tname]["fields"]] == names

    def test_meta_keys_are_not_fields(self, spec, payload):
        classes = imp.build_classes(spec)
        root = classes[spec["rootNodeCast"]]
        for meta in ("_woodObjectId", "_woodLink", "_woodProviders", "_woodModel", "_woodScript"):
            assert meta not in root.model_fields
        p = dict(payload)
        p["_woodObjectId"] = 1
        p["_woodLink"] = "other::101"
        obj = imp.deserialize(p, spec)  # extra keys ignored, no error
        assert not hasattr(obj, "_woodObjectId")
        assert obj.name == "alpha"

    def test_validation_error_propagates(self, spec, payload):
        p = dict(payload)
        p["count"] = "not-a-number"
        p["comments"] = "notalist"
        from pydantic import ValidationError
        with pytest.raises(ValidationError):
            imp.deserialize(p, spec)
