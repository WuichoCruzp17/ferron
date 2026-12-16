"""Experimental in-process transport for the Python client."""
import json
from pathlib import Path

import ferron_pyo3
from ferron import WorkerError
from ferron.client import _chunk, _complete, _encode, _report


def execute(source, config, dispatcher):
    """Accept a complete worker v1 configuration and a synchronous dispatcher."""
    if not callable(dispatcher):
        raise TypeError("dispatcher must be callable")
    if config.get("concurrency") != 1:
        raise ValueError("Native experiment requires concurrency 1")

    def dispatch(data):
        chunk = _chunk(json.loads(data), None)
        return _encode(_complete(chunk, dispatcher))

    try:
        result = ferron_pyo3.execute(Path(source), _encode(config).decode("utf-8"), dispatch)
    except RuntimeError as error:
        raise WorkerError(str(error)) from error
    return _report(json.loads(result))
