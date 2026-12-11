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
        # jc accepts null for any field -> every field is Optional[...] with None default
        assert fields["count"].annotation == Optional[int]
        assert fields["ratio"].annotation == Optional[float]
        assert fields["debug"].annotation == Optional[bool]
        assert fields["comments"].annotation == Optional[list[str]]
        assert fields["retries"].annotation == Optional[int]
        assert fields["mainLogging"].default is None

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


class TestJavaTestSuiteFixtures:
    """Modellierungen direkt aus der jc-Java-Testsuite: echte Description-JSON
    (test_write_5args_model.json, erzeugt aus JsonConfigDefinition/Seed) + Payload
    (test_write_5args.json) aus jc test_assets/out. Env-Override: JC_ROOT."""

    @staticmethod
    def _jc_root():
        import os
        from pathlib import Path
        here = Path(__file__).resolve()
        jce_root = here.parents[8]  # tests -> python -> resources -> python_api -> jsoncasted -> jare -> de -> src -> jce
        return Path(os.environ.get("JC_ROOT", jce_root.parent / "git_jsonCasted"))

    @pytest.fixture(scope="class")
    def java_spec_and_payload(self):
        jc = self._jc_root()
        descr = jc / "test_assets" / "out" / "test_write_5args_model.json"
        pay = jc / "test_assets" / "out" / "test_write_5args.json"
        if not descr.is_file() or not pay.is_file():
            pytest.skip(f"jc test fixtures not found under {jc}")
        return imp.load_description(str(descr)), json.loads(pay.read_text(encoding="utf-8"))

    def test_java_description_loads(self, java_spec_and_payload):
        spec, _ = java_spec_and_payload
        assert spec["modelName"] == "Seed"
        assert spec["rootNodeCast"] == "de.jare.jsonconfig.item.ConfigRoot"

    def test_java_modeling_deserializes(self, java_spec_and_payload):
        spec, payload = java_spec_and_payload
        obj = imp.deserialize(payload, spec)
        root_cls = imp.build_classes(spec)[spec["rootNodeCast"]]
        assert isinstance(obj, root_cls)
        # ConfigRoot: mainLogging object, comments array of str, profiles list
        assert obj.mainLogging.level == "10"
        assert obj.comments[0].startswith("Das ist ein Json Config Test")
        assert isinstance(obj.profiles, list) and len(obj.profiles) == 2
        profile = obj.profiles[0]
        # enum ConfigProfileType -> str (describedType without fields)
        assert profile.type == "TEST"
        feature = profile.features[0]
        # JsonInstance<String> -> dict[str, str]; the out/-fixture has the link resolved inline
        assert isinstance(feature.settings, dict) and feature.settings["host1"] == "http://localhost"
        # JsonInstance<String>[] -> dict[str, list[str]] (array suffix on the map value)
        assert feature.labels["label1"] == ["label1.zeile1", "label1.zeile2"]
        # meta keys of the root are not python fields
        assert not hasattr(obj, "_woodObjectId")

    def test_java_modeling_round_trip(self, java_spec_and_payload):
        spec, payload = java_spec_and_payload
        obj = imp.deserialize(payload, spec)
        out = imp.serialize(obj)
        # meta keys are dropped python-side (Java writer re-adds them); the rest round-trips
        for key in ("mainLogging", "comments", "profiles"):
            assert out[key] == payload[key]


class TestEdgeCases:
    def test_load_rejects_wrong_type(self):
        with pytest.raises(ValueError, match="path or dict"):
            imp.load_description(42)

    def test_load_rejects_list_input(self):
        with pytest.raises(ValueError, match="path or dict"):
            imp.load_description(["not", "a", "dict"])

    def test_validate_rejects_non_dict_json(self, tmp_path):
        p = tmp_path / "list.json"
        p.write_text('["not", "a", "dict"]', encoding="utf-8")
        with pytest.raises(ValueError, match="JSON object"):
            imp.load_description(str(p))

    def test_validate_rejects_missing_model_name(self):
        with pytest.raises(ValueError, match="modelName"):
            imp.load_description({"describedTypes": {"a": {"fields": []}},
                                  "rootNodeCast": "a"})

    def test_validate_rejects_bad_described_type(self):
        with pytest.raises(ValueError, match="not an object"):
            imp.load_description({"modelName": "m", "rootNodeCast": "a",
                                  "describedTypes": {"a": 5}})

    def test_validate_rejects_fields_not_list(self):
        with pytest.raises(ValueError, match="not a list"):
            imp.load_description({"modelName": "m", "rootNodeCast": "a",
                                  "describedTypes": {"a": {"fields": {}}}})

    def test_cycle_in_described_types_raises(self):
        spec = {"modelName": "m", "rootNodeCast": "a",
                "describedTypes": {
                    "a": {"fields": [{"fieldName": "b", "typeName": "b",
                                       "collectionType": "none", "required": True}]},
                    "b": {"fields": [{"fieldName": "a", "typeName": "a",
                                       "collectionType": "none", "required": True}]}}}
        with pytest.raises(ValueError, match="cycle"):
            imp.build_classes(spec)

    def test_jsoninstance_with_array_collection(self):
        spec = {"modelName": "m", "rootNodeCast": "a",
                "describedTypes": {"a": {"fields": [
                    {"fieldName": "m", "typeName": "de.jare.jsoncasted.lang.JsonInstance<String>",
                     "collectionType": "array", "required": True}]}}}
        classes = imp.build_classes(spec)
        ann = classes["a"].model_fields["m"].annotation
        # list[dict[str, str]] wrapped in Optional (null-tolerant)
        assert typing.get_origin(ann) is typing.Union
        inner = [a for a in typing.get_args(ann) if a is not type(None)][0]
        assert typing.get_origin(inner) is list
        assert typing.get_args(inner)[0] == dict[str, str]

    def test_validate_rejects_missing_described_types(self):
        with pytest.raises(ValueError, match="describedTypes"):
            imp.load_description({"modelName": "m", "rootNodeCast": "a"})

    def test_load_accepts_bytes_path(self, spec, tmp_path):
        p = tmp_path / "descr.json"
        exp.write_description(spec, str(p))
        loaded = imp.load_description(str(p).encode("utf-8"))
        assert loaded == spec

    def test_jsoninstance_optional_field(self):
        # required=false on a map field -> Optional[dict[str, str]]
        spec = {"modelName": "m", "rootNodeCast": "a",
                "describedTypes": {"a": {"fields": [
                    {"fieldName": "m", "typeName": "de.jare.jsoncasted.lang.JsonInstance<String>",
                     "collectionType": "none", "required": False}]}}}
        ann = imp.build_classes(spec)["a"].model_fields["m"].annotation
        assert typing.get_origin(ann) is typing.Union
        inner = [a for a in typing.get_args(ann) if a is not type(None)][0]
        assert inner == dict[str, str]

    def test_non_jsoninstance_generic_falls_back_to_any(self):
        # e.g. java.util.List<String> — unknown base -> Any (documented limitation)
        spec = {"modelName": "m", "rootNodeCast": "a",
                "describedTypes": {"a": {"fields": [
                    {"fieldName": "x", "typeName": "java.util.List<String>",
                     "collectionType": "none", "required": True}]}}}
        ann = imp.build_classes(spec)["a"].model_fields["x"].annotation
        inner = [a for a in typing.get_args(ann) if a is not type(None)][0]
        assert inner is typing.Any
