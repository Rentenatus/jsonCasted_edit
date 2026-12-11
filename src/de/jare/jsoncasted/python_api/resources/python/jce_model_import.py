"""jce_model_import — Description-JSON + Payload -> echte Python-Objekte (concept §14).

Companion to `jce_model_export`: jc/jce stay master/validator (parse, `_woodLink`
resolution, `_woodObjectId` wiring, validation all happen in the JVM). This module
receives the *validated* JSON payload plus the Description-JSON (via REST §3 or
JPype §4.1) and builds **real Python objects** — pydantic `BaseModel` instances via
`create_model` + `model_validate`. The result is not a JPype proxy; it is a native
Python object that can be processed in Python and serialized back.

    import jce_model_import as imp

    spec    = imp.load_description("pyconfig_description.json")  # Description-JSON -> spec
    classes = imp.build_classes(spec)          # typeName -> pydantic class (cached)
    obj     = imp.deserialize(payload, spec)    # model_validate -> real Python object
    json2   = imp.serialize(obj)                # round-trip back to jce for saving

Reverse mapping (jc description -> python):

    typeName "String"  -> str
    typeName "long"    -> int
    typeName "double"  -> float
    typeName "boolean" -> bool
    collectionType "array"/"list" -> list[X]
    required=false              -> Optional[X] = None
    typeName of a describedType -> the generated pydantic class
    anything else (e.g. degraded dict values) -> typing.Any

Meta-Keys (`_woodObjectId`, `_woodLink`, `_woodProviders`, `_woodModel`, ...) are
captured Java-side during parse; pydantic ignores extra keys by default, so they are
not fields here and are re-written by the Java writer on save (concept §14.3).
"""

from __future__ import annotations

import hashlib
import json
import typing
from typing import Any, Optional

from pydantic import create_model

# reverse of jce_model_export._TYPE_MAP
_TYPE_MAP = {
    "String": str,
    "long": int,
    "double": float,
    "boolean": bool,
}

_COLLECTION_LIST = {"array", "list"}

# class cache: key = (modelName, sha256 of canonical spec json) -> {typeName: class}
_CLASS_CACHE: dict[tuple[str, str], dict[str, type]] = {}


def _validate_spec(spec: dict) -> None:
    if not isinstance(spec, dict):
        raise ValueError("description must be a JSON object")
    if not isinstance(spec.get("modelName"), str):
        raise ValueError("description missing string 'modelName'")
    types = spec.get("describedTypes")
    if not isinstance(types, dict) or not types:
        raise ValueError("description missing non-empty 'describedTypes'")
    root = spec.get("rootNodeCast")
    if not isinstance(root, str) or root not in types:
        raise ValueError(f"'rootNodeCast' {root!r} not found in describedTypes")
    for tname, tdef in types.items():
        if not isinstance(tdef, dict) or not isinstance(tdef.get("fields"), list):
            raise ValueError(f"describedType {tname!r} missing 'fields' list")
        for f in tdef["fields"]:
            for key in ("fieldName", "typeName", "collectionType"):
                if key not in f:
                    raise ValueError(f"field of {tname!r} missing {key!r}: {f!r}")


def load_description(source) -> dict:
    """Loads a Description-JSON from a file path or accepts a dict; validates the
    meta-structure and returns the spec dict."""
    if isinstance(source, (str, bytes)):
        if isinstance(source, bytes):
            source = source.decode("utf-8")
        with open(source, "r", encoding="utf-8") as f:
            spec = json.load(f)
    elif isinstance(source, dict):
        spec = source
    else:
        raise ValueError(f"load_description expects path or dict, got {type(source).__name__}")
    _validate_spec(spec)
    return spec


def _spec_key(spec: dict) -> tuple[str, str]:
    canonical = json.dumps(spec, sort_keys=True, ensure_ascii=False)
    return spec["modelName"], hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def _annotation_for(type_name: str, collection_type: str, required: bool,
                    described: dict[str, dict], building: set[str]) -> Any:
    if type_name in _TYPE_MAP:
        base = _TYPE_MAP[type_name]
    elif type_name in described:
        base = _build_class(type_name, described, building)
    else:
        # unknown / degraded (e.g. dict values) — carried as Any, documented limitation
        base = Any
    if collection_type in _COLLECTION_LIST:
        ann = list[base]
    else:
        ann = base
    if not required:
        ann = Optional[ann]
    return ann


def _build_class(type_name: str, described: dict[str, dict], building: set[str]) -> type:
    tdef = described[type_name]
    if type_name in building:
        raise ValueError(f"recursive type without cache: {type_name} (cycle in describedTypes)")
    building.add(type_name)
    try:
        fields = {}
        for f in tdef["fields"]:
            fname = f["fieldName"]
            ann = _annotation_for(f["typeName"], f.get("collectionType", "none"),
                                  f.get("required", True), described, building)
            if f.get("required", True):
                fields[fname] = (ann, ...)
            else:
                fields[fname] = (ann, None)
        return create_model(type_name.split(".")[-1], **fields)
    finally:
        building.discard(type_name)


def build_classes(spec: dict) -> dict[str, type]:
    """Builds (and caches) one pydantic class per describedType.
    Returns {typeName: class}; repeated calls with an equal spec return the cached dict."""
    _validate_spec(spec)
    key = _spec_key(spec)
    cached = _CLASS_CACHE.get(key)
    if cached is not None:
        return cached
    described = spec["describedTypes"]
    building: set[str] = set()
    classes: dict[str, type] = {}
    for tname in described:
        classes[tname] = _build_class(tname, described, building)
    _CLASS_CACHE[key] = classes
    return classes


def deserialize(payload, spec: dict):
    """Builds the root pydantic instance from a payload (dict or JSON string).
    Java has parsed/validated already; here we only construct the Python object."""
    classes = build_classes(spec)
    root_name = spec["rootNodeCast"]
    root_cls = classes[root_name]
    if isinstance(payload, (str, bytes)):
        payload = json.loads(payload)
    return root_cls.model_validate(payload)


def serialize(obj) -> dict:
    """Serializes a model instance back to a JSON-ready dict (round-trip to jce)."""
    return obj.model_dump(mode="json")
