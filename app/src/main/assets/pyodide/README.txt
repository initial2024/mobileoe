Optional: Python runtime for the "运行" button on ```python code blocks.

Put the Pyodide core files here (the GitHub Actions workflow does it for you):
  pyodide.js  pyodide.asm.js  pyodide.asm.wasm  python_stdlib.zip  pyodide-lock.json
e.g. from https://cdn.jsdelivr.net/pyodide/v0.26.4/full/
Without them the Python button just explains that the runtime is not installed (JavaScript still works).
