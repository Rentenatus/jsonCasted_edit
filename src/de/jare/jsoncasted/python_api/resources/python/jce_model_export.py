"""jce_model_export — pydantic -> jsonCasted Description-JSON exporter (concept §12).

Prototype of the "Python-side whitelist build" (NEMF): Python classes (pydantic
BaseModel) export the same Description-JSON that jc/jce read as `_woodModel`;
jce stays master/validator and consumes it exactly like a Java-annotated model.

    import jce_model_export as exp
    from pydantic import BaseModel

    class Logging(BaseModel):
        level: int
        path: str

    class Config(BaseModel):
        main_logging: Logging
        comments: list[str]

    descr = exp.export_description(Config, model_name="PyConfig")
    exp.write_description(descr, "pyconfig_description.json")   # load via jce loadWithModel

Mapping (pydantic -> jc description):
    str            -> typeName "String",   collectionType "none"
    int            -> typeName "long",     collectionType "none"
    float          -> typeName "double",   collectionType "none"
    bool           -> typeName "boolean",  collectionType "none"
    list[X]        -> typeName of X,        collectionType "array"
    dict[str, X]   -> typeName of X,        collectionType "none" (jc's JsonCollectionType
                      has no map literal — documented prototype limitation)
    BaseModel sub  -> its qualified name,   collectionType "none"
    Optional[X]    -> X with required=False
"""
from __future__ import annotations

import json
import typing

_TYPE_MAP = {
    str: "String",
    int: "long",
    float: "double",
    bool: "boolean",
}


def _qualified(model: type) -> str:
    return f"{model.__module__}.{model.__qualname__}"


def _field_type(annotation) -> tuple[str, str, bool]:
    """Returns (typeName, collectionType, required)."""
    origin = typing.get_origin(annotation)
    if origin in (list, set, frozenset, tuple):
        args = typing.get_args(annotation)
        inner = args[0] if args else str
        tname, _, _ = _field_type(inner)
        return tname, "array", True
    if origin is dict:
        # jc JsonCollectionType knows none/array/list only — a python dict[str, X]
        # degrades to a single X (prototype limitation, see module docstring)
        args = typing.get_args(annotation)
        inner = args[1] if len(args) > 1 else str
        tname, _, _ = _field_type(inner)
        return tname, "none", True
    # Optional[X] == Union[X, None] — typing.Union (typing.Optional) or types.UnionType (X | None)
    union_types = {typing.Union}
    if hasattr(__import__("types"), "UnionType"):
        union_types.add(__import__("types").UnionType)
    if origin in union_types:
        args = [a for a in typing.get_args(annotation) if a is not type(None)]
        if len(args) == 1:
            tname, coll, _ = _field_type(args[0])
            return tname, coll, False
    if isinstance(annotation, type):
        if annotation in _TYPE_MAP:
            return _TYPE_MAP[annotation], "none", True
        if hasattr(annotation, "model_fields"):  # pydantic BaseModel
            return _qualified(annotation), "none", True
    return str(annotation), "none", True


def export_description(model: type, model_name: str, doc: str = "") -> dict:
    """Exports a pydantic BaseModel (and its nested models) as jc Description-JSON."""
    described_types: dict[str, dict] = {}

    def visit(m: type) -> str:
        qname = _qualified(m)
        if qname in described_types:
            return qname
        fields = []
        for fname, finfo in m.model_fields.items():
            tname, coll, _ = _field_type(finfo.annotation)
            entry = {
                # the JSON name is the pydantic alias when set (camelCase etc.)
                "fieldName": finfo.alias or fname,
                "typeName": tname,
                "collectionType": coll,
                # a pydantic field with a default is not required
                "required": finfo.is_required(),
                # JsonFieldDescriptor's constructor takes primitive booleans —
                # a missing key would NPE the descriptor build (sandbox finding)
                "constructorParam": False,
            }
            if finfo.description:
                entry["@doc"] = [finfo.description]
            fields.append(entry)
        described_types[qname] = {
            "typeName": qname,
            "fields": fields,
        }
        if doc and m is model:
            described_types[qname]["@doc"] = [doc]
        # recurse into nested models
        for finfo in m.model_fields.values():
            args = typing.get_args(finfo.annotation)
            inner = args[0] if args and typing.get_origin(finfo.annotation) in (list, set, tuple, dict) else finfo.annotation
            if isinstance(inner, type) and hasattr(inner, "model_fields"):
                visit(inner)
        return qname

    root = visit(model)
    # jc's JsonModelDescriptor field is "rootNodeCast" (qualified root type name) —
    # without it the loader cannot wire the root type (sandbox finding)
    return {"modelName": model_name, "rootNodeCast": root, "describedTypes": described_types}


def write_description(description: dict, path: str) -> None:
    with open(path, "w", encoding="utf-8") as f:
        json.dump(description, f, indent=2)
        f.write("\n")
