import gzip
import tarfile
import tempfile
from pathlib import Path

archive = Path('app/src/main/assets/rootfs/aarch64.tar.gz')
with tempfile.TemporaryDirectory() as td:
    root = Path(td)
    with tarfile.open(archive, 'r:gz') as tar:
        for m in tar.getmembers():
            if m.issym():
                link = Path(m.linkname.lstrip('/')) if m.linkname.startswith('/') else (root / m.name).parent / m.linkname
                normalized = Path(td) / link if m.linkname.startswith('/') else link
                if not normalized.resolve(strict=False).is_relative_to(root):
                    raise SystemExit(f'escaping symlink: {m.name} -> {m.linkname}')
            elif m.isfile():
                p = (root / m.name).resolve()
                if not p.is_relative_to(root): raise SystemExit(f'escaping path: {m.name}')
    print('validated tar paths and symlink targets')
