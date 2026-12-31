"""Reconcile downloaded public API pages against an official catalog snapshot."""
import csv
import json
from pathlib import Path
from runpy import run_path


def reconcile(root):
    with (root / 'service.jsonl').open() as stream:
        rows = {(r['store'], r['productId']): r for r in map(json.loads, stream)}
    published = {}
    with (root / 'import.tsv').open() as stream:
        for store, product, status, *ids in csv.reader(stream, delimiter='\t'):
            if status == 'PUBLIC':
                published[ids[0]] = rows[store, product]

    seen = set()
    report = []
    count = json.loads((root / 'public-1.json').read_text())['pagination']['totalPages']
    for page in range(1, count + 1):
        result = json.loads((root / f'public-{page}.json').read_text())
        if result['pagination']['page'] != page:
            raise ValueError(f'Unexpected page {page}')
        for item in result['data']:
            variant = item['variantId']
            if variant not in published:
                continue
            row = published[variant]
            content = item['content']
            source = item['sources'][0]
            edition = '/'.join(row[k] for k in ('version', 'store', 'productId', 'sha256'))
            expected = ('SKU', row['sku']) if row['sku'] else ('PAGE_CODE', row['productId'])
            identifier = content['identifiers'][0]
            if (variant in seen or item['status'] != 'APPROVED'
                    or item['brandName'] != row['brand'] or content['name'] != row['name']
                    or source['kind'] != 'OFFICIAL' or source['url'] != row['url']
                    or source['edition'] != edition
                    or (identifier['kind'], identifier['valueRaw']) != expected):
                raise ValueError(f'Unexpected public data for {variant}')
            seen.add(variant)
            fields = [e['field'] for e in content['evidence']
                      if e['field'] not in ('name', 'value_raw', 'water_resistance_unit')]
            report.append(dict(brand=row['brand'], name=row['name'], product_id=row['productId'],
                               sku=row['sku'], specifications=len(fields), fields=','.join(fields),
                               public=f'http://127.0.0.1:13000/watches/{variant}',
                               official=row['url'], edition=edition))
    if not published or seen != published.keys():
        raise ValueError('Missing published products')
    return report


if __name__ == '__main__':
    catalog = run_path(str(Path(__file__).with_name('current-watches.py')))
    root = catalog['OUT']
    report = reconcile(root)
    catalog['export_csv'](root / 'service-results.csv', report, list(report[0]))
    print(len(report), 'verified;', sum(bool(r['specifications']) for r in report), 'with specs')
