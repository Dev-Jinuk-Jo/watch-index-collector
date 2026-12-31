"""Fetch missing public pages only. Stop on redirects, errors or repeated pages."""
import json
import re
import subprocess
import time
from concurrent.futures import ThreadPoolExecutor
from threading import Lock


def collect(stores, raw):
    raw.mkdir(parents=True, exist_ok=True)
    log = raw / 'http.json'
    status = json.loads(log.read_text()) if log.exists() else {}
    lock = Lock()
    if len({domain for _, domain in stores.values()}) != len(stores):
        raise ValueError('Duplicate store host')

    def visit(key):
        _, domain = stores[key]
        if not re.fullmatch('[a-z0-9.-]+', domain) or not re.fullmatch('[a-z0-9-]+', key):
            raise ValueError(key)
        seen = set()
        earliest = 0
        for page in range(1, 101):
            stem = key if page == 1 else f'{key}-p{page}'
            path = raw / (stem + '.json')
            if stem not in status and not path.exists():
                time.sleep(max(0, earliest - time.time()))
                url = f'https://{domain}/products.json?limit=250'
                if page > 1:
                    url += f'&page={page}'
                tmp = path.with_suffix('.part')
                result = subprocess.run([
                    'curl', '-q', '-sS', '--connect-timeout', '6', '--max-time', '25',
                    '--max-filesize', '16000000', '-o', str(tmp), '-w',
                    '%{http_code} %{size_download} %{content_type}', url
                ], capture_output=True, text=True)
                if not result.returncode:
                    tmp.replace(path)
                with lock:
                    status[stem] = '000' if result.returncode else result.stdout
                    staged = log.with_suffix('.tmp')
                    staged.write_text(json.dumps(status, indent=2))
                    staged.replace(log)
            if not status.get(stem, '200').startswith('200') or not path.exists():
                break
            earliest = path.stat().st_mtime + 31
            try:
                products = json.loads(path.read_bytes())['products']
                ids = {row['id'] for row in products}
            except (ValueError, KeyError, TypeError):
                break
            if len(products) != 250 or ids <= seen:
                break
            seen.update(ids)

    with ThreadPoolExecutor(max_workers=4) as pool:
        list(pool.map(visit, stores))
