"""Check the exact signed artifacts used by the host and reject modified payloads."""
import base64
import pathlib
import os
import subprocess
import tempfile

root = pathlib.Path(__file__).resolve().parent
key = (root / 'public.key').read_text().strip()
host = root.parent / 'app/src/main/java/dev/fast/files/Modules.kt'
assert f'private const val key = "{key}"' in host.read_text()
with tempfile.TemporaryDirectory() as temp:
    public_key = pathlib.Path(temp) / 'key.der'
    public_key.write_bytes(base64.b64decode(key, validate=True))
    signature = pathlib.Path(temp) / 'signature'
    for name in ('storage', 'archives'):
        data = (root / (name + '.pixmodule')).read_bytes()
        assert 400 <= len(data) <= 24 * 1024 * 1024
        signature.write_bytes(data[:384])
        content = data[384:]
        version = int((root / name / 'version').read_text())
        assert content.startswith(f'PIX1\n{name}\n{version}\ndex\n'.encode())
        payload = content.split(b'\n', 3)[3]
        assert int.from_bytes(payload[32:36], "little") == len(payload)
        if os.getenv('ANDROID_HOME'):
            dex = pathlib.Path(temp) / 'module.dex'
            dex.write_bytes(payload)
            dump = pathlib.Path(os.environ['ANDROID_HOME']) / 'build-tools/35.0.0/dexdump'
            listing = subprocess.check_output([str(dump), str(dex)])
            entry = f"Lcom/pixelgig/pixfiles/{name}/ToolActivity;".encode()
            assert b"Class descriptor  : '" + entry + b"'" in listing
            assert b"Ldev/fast/files/ModuleTool;" in listing
        command = ['openssl', 'dgst', '-sha256', '-keyform', 'DER', '-verify',
                   str(public_key), '-signature', str(signature)]
        subprocess.run(command, input=content, check=True)
        altered = content[:-1] + bytes([content[-1] ^ 1])
        assert subprocess.run(command, input=altered, capture_output=True).returncode != 0
        print(name, len(data), 'bytes, tampering rejected')
