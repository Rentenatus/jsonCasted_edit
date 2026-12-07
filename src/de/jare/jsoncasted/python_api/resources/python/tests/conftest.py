"""Pytest fixtures for the jce python_api test suite.

The suite is self-contained: it locates the jce classes and the jc jar from the
repo layout (env overrides: JCE_CLASSES, JC_JAR, JAVA), starts a real
`de.jare.jsoncasted.server.rest.RestServer` on an ephemeral port with a temp
allowed-root, and yields a ready `jce_api.RestClient`.

Run (after `mvn compile` in the jce repo root):

    python -m pip install -r requirements-dev.txt
    python -m pytest tests -v          # from this directory (resources/python)
"""
import glob
import os
import re
import subprocess
import sys
import time
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
PY_DIR = HERE.parent                       # .../python_api/resources/python
JCE_ROOT = PY_DIR.parents[6]               # jce repo root (src/de/jare/... -> root)
JCE_CLASSES = Path(os.environ.get("JCE_CLASSES", JCE_ROOT / "target" / "classes"))
JAVA = os.environ.get("JAVA", "java")
TOKEN = "test-token"

sys.path.insert(0, str(PY_DIR))            # jce_api, jce_model_export importable


def _find_jc_jar():
    env = os.environ.get("JC_JAR")
    if env:
        return env
    hits = [h for h in glob.glob(str(Path.home() / ".m2/repository/de/jare/jsoncasted/"
                                     "jsoncasted/*/jsoncasted-*.jar"))
            if not h.endswith("sources.jar")]
    return sorted(hits)[-1] if hits else None


JC_JAR = _find_jc_jar()

CONFIG_JSON = ('{\n  "name": "alpha",\n  "count": 1,\n'
               '  "mainLogging": { "level": "10", "path": "./" },\n'
               '  "comments": ["a", "b"]\n}\n')


@pytest.fixture(scope="session")
def jce_classpath():
    if not JCE_CLASSES.is_dir():
        pytest.skip(f"jce classes not found at {JCE_CLASSES} — run `mvn compile` in the jce repo first")
    if not JC_JAR:
        pytest.skip("jc jar not found in ~/.m2 — run `mvn install` in the jc repo first")
    return os.pathsep.join([str(JCE_CLASSES), JC_JAR])


@pytest.fixture(scope="session")
def data_dir(tmp_path_factory):
    d = tmp_path_factory.mktemp("data")
    (d / "config.json").write_text(CONFIG_JSON, encoding="utf-8")
    (d / "broken.json").write_text('{\n  "broken": 1\n', encoding="utf-8")
    return d


@pytest.fixture(scope="session")
def rest_server(jce_classpath, data_dir):
    """A real RestServer on an ephemeral port; yields (RestClient, data_dir)."""
    cmd = [JAVA, f"-Djsoncasted.rest.token={TOKEN}", "-cp", jce_classpath,
           "de.jare.jsoncasted.server.rest.RestServer", str(data_dir)]
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True, cwd=str(data_dir))
    port = None
    deadline = time.time() + 30
    while time.time() < deadline and port is None:
        line = proc.stdout.readline()
        m = re.search(r"127\.0\.0\.1:(\d+)", line)
        if m:
            port = int(m.group(1))
        elif proc.poll() is not None:
            break
    if port is None:
        proc.kill()
        pytest.skip("RestServer did not start (no port line)")
    from jce_api import RestClient
    yield RestClient(port=port, token=TOKEN), data_dir
    proc.terminate()
    try:
        proc.wait(timeout=10)
    except subprocess.TimeoutExpired:
        proc.kill()


@pytest.fixture()
def rest(rest_server):
    """Function-scoped client + pristine config.json (tests may save into it)."""
    client, data_dir = rest_server
    (data_dir / "config.json").write_text(CONFIG_JSON, encoding="utf-8")
    return client, data_dir


@pytest.fixture(scope="session")
def jvm(jce_classpath):
    """JPype-hosted JVM with jce+jc on the classpath (for in-process hook e2e)."""
    jpype = pytest.importorskip("jpype")
    if not jpype.isJVMStarted():
        jpype.startJVM(classpath=jce_classpath.split(os.pathsep))
    return jpype


@pytest.fixture(scope="module")
def hooked_file(tmp_path_factory):
    """A JSON file with a _woodScript entry pointing at the upper_name hook asset."""
    hook = (HERE / "assets" / "hooks" / "upper_name.py").resolve()
    f = tmp_path_factory.mktemp("hook") / "hooked.json"
    f.write_text(
        '{\n  "_woodScript": { "scripts": [ { "file": "%s", "on": ["edit"], '
        '"debounceMs": 50, "timeoutMs": 5000 } ] },\n'
        '  "name": "alpha", "count": 1\n}\n' % str(hook).replace("\\", "/"),
        encoding="utf-8")
    return f
