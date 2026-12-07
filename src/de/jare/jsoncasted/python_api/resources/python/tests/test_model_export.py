"""pydantic -> Description-JSON exporter (concept §12): unit mapping + end-to-end
via REST (jce loads the python-built model and validates against it)."""
import typing
from typing import Optional

import pytest

pydantic = pytest.importorskip("pydantic")
from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel

import jce_model_export as exp


class MainLogging(BaseModel):
    level: str = Field(description="log level as string")
    path: str


class AppConfig(BaseModel):
    """Root of the app configuration."""
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True)

    name: str
    count: int
    main_logging: MainLogging
    comments: list[str]
    retries: Optional[int] = None
    ratio: float = 1.0
    debug: bool = False
    labels: dict[str, str] = None


class TestFieldMapping:
    def test_scalars(self):
        assert exp._field_type(str) == ("String", "none", True)
        assert exp._field_type(int) == ("long", "none", True)
        assert exp._field_type(float) == ("double", "none", True)
        assert exp._field_type(bool) == ("boolean", "none", True)

    def test_collections(self):
        assert exp._field_type(list[str]) == ("String", "array", True)
        # jc JsonCollectionType has no map literal — dict degrades to single value
        assert exp._field_type(dict[str, int]) == ("long", "none", True)

    def test_optional_not_required(self):
        assert exp._field_type(typing.Optional[float]) == ("double", "none", False)
        assert exp._field_type(float | None) == ("double", "none", False)

    def test_unknown_annotation_falls_back_to_str(self):
        assert exp._field_type(complex) == ("<class 'complex'>", "none", True)

    def test_shared_nested_model_visited_once(self):
        class Inner(BaseModel):
            x: int

        class Outer(BaseModel):
            a: Inner
            b: Inner  # dieselbe Klasse zweimal -> "already visited"-Zweig

        descr = exp.export_description(Outer, model_name="Shared")
        inners = [t for t in descr["describedTypes"] if t.endswith("Inner")]
        assert len(inners) == 1


class TestExport:
    def test_description_structure(self):
        descr = exp.export_description(AppConfig, model_name="PyAppConfig",
                                       doc="exported from pydantic")
        assert descr["modelName"] == "PyAppConfig"
        assert descr["rootNodeCast"].endswith("AppConfig")
        types = descr["describedTypes"]
        assert any(t.endswith("MainLogging") for t in types)
        root = types[descr["rootNodeCast"]]
        fields = {f["fieldName"]: f for f in root["fields"]}
        # alias is the JSON name (camelCase)
        assert "mainLogging" in fields
        assert fields["mainLogging"]["typeName"].endswith("MainLogging")
        assert fields["name"] == {"fieldName": "name", "typeName": "String",
                                  "collectionType": "none", "required": True,
                                  "constructorParam": False}
        assert fields["comments"]["collectionType"] == "array"
        assert fields["retries"]["required"] is False      # Optional
        assert fields["ratio"]["required"] is False        # has default
        assert fields["debug"]["typeName"] == "boolean"
        # JsonFieldDescriptor ctor needs primitive booleans — key must be present
        assert all(f.get("constructorParam") is False for t in types.values() for f in t["fields"])
        assert root["@doc"] == ["exported from pydantic"]
        assert any(f.get("@doc") == ["log level as string"]
                   for t in types.values() for f in t["fields"])

    def test_write_description_roundtrip(self, tmp_path):
        descr = exp.export_description(AppConfig, model_name="PyAppConfig")
        p = tmp_path / "descr.json"
        exp.write_description(descr, str(p))
        import json
        assert json.loads(p.read_text(encoding="utf-8"))["modelName"] == "PyAppConfig"


class TestEndToEndViaRest:
    def test_jce_loads_python_built_model_and_validates(self, rest, tmp_path):
        client, data_dir = rest
        descr = exp.export_description(AppConfig, model_name="PyAppConfig")
        descr_file = tmp_path / "pyconfig_description.json"
        # the server's allowed root is data_dir — write the description there
        descr_file = data_dir / "pyconfig_description.json"
        exp.write_description(descr, str(descr_file))

        s = client.load(str(data_dir / "config.json"), model=str(descr_file))
        sessions = client.sessions()
        assert sessions[0]["modelLoaded"] is True
        v = client.validate(s)
        assert "PyAppConfig" in v
        client.close(s)
