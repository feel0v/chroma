# Chroma Desktop 1.7.0

Windows 10/11 x64, Python 3.11 + pywebview (Microsoft Edge WebView2).
Native desktop window, local UI based on Chroma Android 1.7. No browser tab is opened.

- FreeCodex and custom HTTPS OpenAI-compatible endpoints; per-provider API keys encrypted with Windows DPAPI.
- SSE streaming, local chat history, automatic titles, light/dark themes, Prism, Ink Genesis, Liquid Glass Beta.
- Requests continue while minimized; closing the process interrupts active requests and preserves checkpointed partial responses.
- Text attachments and project folder operations with explicit file-write confirmation. No shell execution.
- Windows keys and history are independent from Android. Requires a valid user API key and WebView2 runtime.
- The local service binds only to 127.0.0.1 on a random port and validates a per-session token. It sends requests only to the selected HTTPS provider; redirects disabled.

## Run
```powershell
py -3.11 -m pip install -r requirements.txt
py -3.11 main.py
```
## Build on Windows
```powershell
py -3.11 -m pip install -r requirements.txt
py -3.11 -m PyInstaller --noconfirm --clean --onefile --windowed --name ChromaDesktop --add-data "assets;assets" main.py
```
The executable is unsigned. Windows SmartScreen may show a publisher warning; verify the release hash before use.

```powershell
py -3.11 -m unittest discover -s tests -v
```
