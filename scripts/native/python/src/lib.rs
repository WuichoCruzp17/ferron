#[path = "../../session.rs"]
mod session;

use pyo3::exceptions::PyRuntimeError;
use pyo3::prelude::*;
use pyo3::types::PyBytes;
use session::{Response, Session};
use std::path::PathBuf;

#[pyfunction]
fn active_sessions() -> usize {
    session::active()
}

#[pyfunction]
fn execute<'py>(
    py: Python<'py>,
    path: PathBuf,
    config: String,
    callback: &Bound<'py, PyAny>,
) -> PyResult<Bound<'py, PyBytes>> {
    let mut session = py
        .detach(|| Session::open(path, &config))
        .map_err(PyRuntimeError::new_err)?;
    loop {
        match py
            .detach(|| session.next())
            .map_err(PyRuntimeError::new_err)?
        {
            Response::Work(bytes) => {
                let reply = callback.call1((PyBytes::new(py, &bytes),))?;
                session
                    .complete(reply.cast::<PyBytes>()?.as_bytes())
                    .map_err(PyRuntimeError::new_err)?;
            }
            Response::Report(bytes) => return Ok(PyBytes::new(py, &bytes)),
        }
    }
}

#[pymodule]
fn ferron_pyo3(module: &Bound<'_, PyModule>) -> PyResult<()> {
    module.add_function(wrap_pyfunction!(execute, module)?)?;
    module.add_function(wrap_pyfunction!(active_sessions, module)?)
}
