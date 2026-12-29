"""Every bundled MCP endpoint should resolve to its own offline service icon."""
from pathlib import Path
import runpy
import struct

root = Path(__file__).resolve().parents[1] / 'app/src/main'
entries = runpy.run_path(str(root / 'python/a0lite_android/catalog.py'))['CONNECTORS']
source = (root / 'java/ai/agentzero/a0lite/ConnectorIcons.java').read_text()
icons = set()
for entry in entries:
    endpoint = entry['endpoint'].rstrip('/')
    icon = 'connector_' + entry['id'].replace('-', '_')
    assert f'case "{endpoint}": return R.drawable.{icon};' in source, endpoint
    data = (root / f'res/drawable-nodpi/{icon}.png').read_bytes()
    assert data.startswith(b'\x89PNG\r\n\x1a\n') and struct.unpack('>II', data[16:24]) == (128, 128), icon
    assert data not in icons, icon
    icons.add(data)
assert 'default: return 0;' in source
print(f'PASS {len(icons)} distinct connector icons')
