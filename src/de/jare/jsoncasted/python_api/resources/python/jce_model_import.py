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

    typeName "String"/"Integer"/"Long"/... (boxed + primitive) -> str / int / float / bool
    typeName "Object"            -> typing.Any
    typeName "a.b.JsonInstance<X>"-> dict[str, X]        (jc map wrapper)
    typeName "X[]"               -> list[X]             (array suffix)
    collectionType "array"/"list" -> list[X]
    typeName "X[]" (array suffix)  -> list[X]; for JsonInstance<X>[] the suffix applies
                                      to the map *value*: dict[str, list[X]]
    required=false               -> Optional[X] = None; in fact jc accepts JSON null for
                                      ANY field (null is a valid node, "required" only means
                                      "key present"), so every field is Optional with None
    typeName of a describedType with "fields" -> the generated pydantic class
    describedType without fields (enum, nodeType STRING, primitive) -> str
    anything else                -> typing.Any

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

# reverse of jce_model_export._TYPE_MAP, extended with jc boxed/primitive type names
# (Java-produced descriptions use both "long" and "Long", "int" and "Integer", ...)
_TYPE_MAP = {
    "String": str, "char": str, "Character": str,
    "long": int, "int": int, "short": int, "byte": int,
    "Long": int, "Integer": int, "Short": int, "Byte": int,
    "double": float, "float": float, "Double": float, "Float": float,
    "boolean": bool, "Boolean": bool,
    "Object": Any,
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
        if not isinstance(tdef, dict):
            raise ValueError(f"describedType {tname!r} is not an object")
        fields = tdef.get("fields")
        if fields is None:
            continue  # enum / primitive describedType (no fields) — resolved as str
        if not isinstance(fields, list):
            raise ValueError(f"describedType {tname!r} 'fields' is not a list")
        for f in fields:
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
    tn = type_name
    coll = collection_type
    value_array = False
    if tn.endswith("[]"):  # Java array suffix, e.g. "de.jare...JsonInstance<String>[]"
        value_array = True
        tn = tn[:-2]
    if tn.endswith(">") and "<" in tn:  # generic, e.g. JsonInstance<String>
        base_name, inner = tn.split("<", 1)
        inner = inner[:-1]
        if base_name.endswith("JsonInstance"):  # jc map wrapper -> dict[str, X]
            val = _annotation_for(inner, "none", True, described, building)
            if value_array:  # JsonInstance<X>[] = map whose values are X[]
                val = list[val]
            ann = dict[str, val]
            if coll in _COLLECTION_LIST:
                ann = list[ann]
            if not required:
                ann = Optional[ann]
            return ann
        tn = base_name  # other generics: fall back to the raw base type
    if tn in _TYPE_MAP:
        base = _TYPE_MAP[tn]
    elif tn in described:
        tdef = described[tn]
        if "fields" in tdef:
            base = _build_class(tn, described, building)
        else:
            # enum or primitive describedType (nodeType STRING, no fields) -> str
            base = str
    else:
        # unknown / degraded (e.g. dict values) — carried as Any, documented limitation
        base = Any
    if coll in _COLLECTION_LIST or value_array:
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
            # jc accepts JSON null for any field ("required" = key present, not non-null),
            # and the payload is already Java-validated — so every field gets None default
            fields[fname] = (Optional[ann], None)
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
    for tname, tdef in described.items():
        if "fields" not in tdef:
            continue  # enum / primitive describedType — resolved inline as str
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
