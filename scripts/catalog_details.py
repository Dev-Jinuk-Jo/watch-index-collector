"""Replay verified storefront product pages, keeping citations separate from listing evidence."""
from collections import Counter, defaultdict
from datetime import datetime, timezone
from hashlib import sha256
from html import unescape
import json
import re
from urllib.parse import urlsplit
from independent_details import extract as independent
from store_details import extract as storefront


DB_NAMES = {
    'movement': 'energy_source', 'case_material': 'case_materials', 'dial_color': 'dial_colors',
    'crystal': 'crystal_material', 'caliber': 'caliber_raw', 'power_reserve': 'power_reserve_hours',
    'case_height': 'case_thickness_mm', 'weight': 'total_weight_g',
    **{k: k + '_mm' for k in ('case_diameter', 'case_width', 'case_length',
                              'case_thickness', 'lug_to_lug', 'lug_width')},
}


def normalized(url):
    parts = urlsplit(url)
    path = re.sub(r'%[0-9a-fA-F]{2}', lambda m: m[0].upper(), parts.path)
    return parts._replace(netloc=parts.netloc.removeprefix('www.'), path=path)


def verify(row, address, html, redirect=None):
    original, actual = normalized(row['url']), normalized(address)
    same = actual.netloc == original.netloc and actual.path.endswith(original.path)
    forwarded = (redirect == address and (actual.netloc == original.netloc or
                 (original.netloc, actual.netloc) == ('pequignet.com', 'showroom.pequignet.com')))
    if (actual.scheme != 'https' or not (same or forwarded) or actual.query or actual.fragment
            or not re.fullmatch(r'/products/[\w.%-]+', original.path)
            or not re.fullmatch(r'(?:/[a-z]{2}(?:-[a-z]{2,3})?)?/products/[\w.%-]+', actual.path)
            or '</html>' not in html.lower()):
        return False
    links = re.findall(r'<link\b[^>]*\brel=["\x27]canonical["\x27][^>]*>', html, re.I)
    canonicals = {unescape(url) for link in links for url in re.findall(r'\bhref=["\x27]([^"\x27]+)', link)}
    ids = set(re.findall(r'"rtyp"\s*:\s*"product"\s*,\s*"rid"\s*:\s*(\d+)', html))
    if not ids and original.netloc == 'benrus.com' and row.get('sku'):
        # The first Hydrogen product is followed by recommendations. Check the visible SKU too.
        first = re.search(r'gid://shopify/Product/(\d+)\b', html)
        visible = re.sub(r'<[^>]*>', ' ', re.sub(r'<script\b.*?</script>', '', html, flags=re.I | re.S))
        if first and re.search(r'\b' + re.escape(row['sku']) + r'\s+User Guide', ' '.join(visible.split())):
            ids.add(first[1])
    return {normalized(url) for url in canonicals} == {actual} and ids == {row['productId']}


def french_store(host, html):
    if host == 'depancel.com':
        pattern = r'<span class="accordion-mf__spec-label">([^<]*)</span>\s*<span>([^<]*)</span>'
        location = '.accordion-mf__spec-label + span'
    elif host == 'pequignet.com':
        pattern = (r'<div class="product-tabs__table-row-title">\s*([^<]+)</div>\s*'
                   r'<div class="product-tabs__table-row-value">([^<]+)</div>')
        location = '.product-tabs__table-row-value'
    else:
        return []
    labels = {
        'Épaisseur du boîtier (en mm)': ('case_thickness_mm', 'mm'),
        'Dimensions (diamètre boîtier en mm)': ('case_diameter_mm', 'mm'),
        'Entre corne (dimension en mm)': ('lug_width_mm', 'mm'),
        'Corne à corne (dimension en mm)': ('lug_to_lug_mm', 'mm'),
        'Étanchéité (ATM)': ('water_resistance', 'atm'),
        'Réserve de marche': ('power_reserve_hours', 'h'),
        'Lug to lug': ('lug_to_lug_mm', 'mm'), 'Lug width': ('lug_width_mm', 'mm'),
        'Thickness': ('case_thickness_mm', 'mm'), 'Power reserve': ('power_reserve_hours', 'h'),
        'Water resistance': ('water_resistance', 'm'),
        'Matière du boîtier': ('case_materials', ''), 'Case material': ('case_materials', ''),
        'Crystal': ('crystal_material', ''), 'Functions': ('functions', ''),
    }
    for key, raw in re.findall(pattern, html):
        key, raw = unescape(key).strip(), unescape(raw).strip()
        field, unit = labels.get(key, ('', ''))
        value = raw
        if key in ('Mouvement', 'Movement') and re.match(r'(?:Calibre |Miyota \d)', raw):
            field = 'caliber_raw'
        if not field or not raw or raw.lower() in ('-', 'n/a', 'none'):
            continue
        if unit:
            suffix = r' heures?' if key == 'Réserve de marche' else ''
            if host == 'depancel.com':
                suffix = {'mm': r' mm(?: \([\d.]+ mm without glass\))?', 'h': r' hours?',
                          'm': r' m(?: / \d+ ATM)?'}[unit]
            match = re.fullmatch(r'(\d+(?:[.,]\d+)?)' + suffix, raw, re.I)
            if not match:
                continue
            value = match[1].replace(',', '.')
        yield dict(field=field, value=value, unit=unit, evidence=f'{key}: {raw}', location=location)


def localized_specs(row, html):
    host = urlsplit(row['url']).netloc
    if host == 'nordgreen.com':
        for block in re.findall(r'<dl class="ogs__list">(.*?)</dl>', html, re.S):
            for key, raw in re.findall(r'<dt>([^<]+)</dt>\s*<dd>([^<]+)</dd>', block):
                if key == '시계 케이스' and raw == '스테인리스 스틸 316L':
                    field, value = 'case_materials', '316L stainless steel'
                elif key == '무브먼트' and re.fullmatch(r'Miyota [A-Z0-9-]+', raw):
                    field, value = 'caliber_raw', raw
                elif key == '다이얼' and raw.startswith('샌드블라스트 마감'):
                    field, value = 'dial_finish', 'sandblasted'
                else:
                    continue
                yield dict(field=field, value=value, unit='', evidence=f'{key}: {raw}',
                           location='dl.ogs__list .ogs__row dt + dd')
    if host != 'olivergreen.com':
        return
    blocks = re.findall(r'<script type="application/json" id="stape-product-data">(.*?)</script>', html, re.S)
    if len(blocks) != 1:
        return
    try:
        item = json.loads(blocks[0])
        if str(item['id']) != row['productId'] or '/products/' + item['handle'] != urlsplit(row['url']).path:
            return
        specs = item['metafields']['custom']
    except (KeyError, TypeError, ValueError):
        return
    if not isinstance(specs, dict):
        return
    for key, raw in specs.items():
        if not isinstance(raw, str):
            continue

        def fact(field, value, unit=''):
            return dict(field=field, value=value, unit=unit, evidence=f'{key}: {raw}',
                        location='#stape-product-data metafields.custom.' + key)

        if key == 'size' and (m := re.fullmatch(r'([\d.]+) *mm wide, ([\d.]+) *mm thick', raw)):
            if specs.get('filter_size') == m[1] + 'mm':
                yield fact('case_width_mm', m[1], 'mm')
                yield fact('case_thickness_mm', m[2], 'mm')
        if key == 'movement' and (m := re.fullmatch(r'(Miyota [A-Z0-9-]+)(?: daydate)? \(Quartz\)', raw)):
            yield fact('caliber_raw', m[1])
            yield fact('timekeeping_type', 'quartz')
        if key == 'glass' and 'sapphire crystal' in raw:
            yield fact('crystal_material', 'sapphire')
        if key == 'dial' and 'sunray dial' in raw:
            yield fact('dial_finish', 'sunray')
        if key == 'case' and raw.lower().startswith('316l high precision stainless steel'):
            yield fact('case_materials', '316L stainless steel')
            if 'screw down caseback' in raw.lower():
                yield fact('caseback_type', 'screw-down')


def mathey(html):
    sections = re.findall(r'<ul class="features">\s*(.*?)</ul>', html, re.S)
    if len(sections) != 1:
        return []
    fields = {
        'Movement Name': 'caliber_raw', 'Case Color': 'case_colors', 'Bezel Colour': 'bezel_colors',
        'Dial Colour': 'dial_colors', 'Movement Function': 'functions', 'Glass': 'crystal_material',
        'Case Material': 'case_materials', 'Thickness': 'case_thickness_mm',
        'Case Diameter': 'case_diameter_mm', 'Water Resistance': 'water_resistance',
    }
    result = []
    for label, original in re.findall(r'<li>\s*<span>([^<]*):</span>\s*([^<]*)</li>', sections[0]):
        raw = unescape(original).strip()
        value, unit = raw.strip(' -'), ''
        field = fields.get(label)
        if label == 'Movement Type':
            value = value.lower()
            field = {'automatic': 'energy_source', 'quartz': 'timekeeping_type',
                     'manual winding': 'energy_source'}.get(value)
        if not field or value.casefold() in ('', 'none', 'n/a', 'no', 'not available', 'na'):
            continue
        if field.endswith('_mm') or field == 'water_resistance':
            match = re.fullmatch(r'(\d+(?:[.,]\d+)?)\s*(mm|atm|bar|m)', value, re.I)
            if not match or field.endswith('_mm') != (match[2].lower() == 'mm'):
                continue
            value, unit = match[1].replace(',', '.'), match[2].lower()
        result.append(dict(field=field, value=value, unit=unit, location='ul.features > li > span',
                           evidence=f'{label}: {raw}'))
    return result


def normalize(item):
    key, value = item['field'], str(item['value']).strip()
    field = DB_NAMES.get(key, key)
    if key in ('case_size', 'band_width', 'title_size') or not value:
        return None
    if key == 'movement':
        if value in ('quartz', 'mechanical', 'meca-quartz'):
            field = 'timekeeping_type'
        elif value not in ('automatic', 'solar', 'manual winding', 'hand-wound', 'hand winding'):
            return None
    if not all(0 < len(item[k]) <= 1000 for k in ('location', 'evidence')):
        return None
    return dict(item, field=field, value=value)


def merge(*groups):
    # Prefer the dedicated specification table; reject contradictory readings within a table.
    seen = set()
    for group in groups:
        candidates = defaultdict(dict)
        for raw in group:
            item = normalize(raw)
            if item and item['field'] not in seen:
                candidates[item['field']].setdefault((item['value'].casefold(), item['unit']), item)
        for field, values in candidates.items():
            seen.add(field)
            if len(values) == 1 or field == 'functions':
                yield from values.values()


def multiple_sizes(root, listings):
    snapshots = defaultdict(dict)
    for row in listings:
        if row.get('snapshot') and row.get('sha256'):
            snapshots[row['snapshot'], row['sha256']][row['productId']] = row['url']
    for (name, digest), urls in snapshots.items():
        path = root / 'current' / name
        if path.name != name or not path.is_file():
            continue
        raw = path.read_bytes()
        if sha256(raw).hexdigest() != digest:
            raise ValueError(f'Changed catalog snapshot: {name}')
        for product in json.loads(raw)['products']:
            url = urls.get(str(product['id']))
            if url and any(option['name'].lower() in ('size', 'diameter', 'case size', 'case diameter')
                           and len(option['values']) > 1 for option in product['options']):
                yield url


def replay(root, listings, extractors=(independent, storefront, french_store)):
    index = {row['url']: row for row in listings}
    mixed = set(multiple_sizes(root, index.values()))
    common, report = defaultdict(list), Counter()
    if (root / 'coverage-html.jsonl').exists():
        with (root / 'coverage-html.jsonl').open() as stream:
            for item in map(json.loads, stream):
                common[item['url'], item.get('bodySha256')].append(item)
    temp = root / 'coverage-verified.tmp'
    with temp.open('w', encoding='utf-8') as out:
        for meta in sorted((root / 'coverage-detail').glob('*/*/response.json')):
            response = json.loads(meta.read_text())
            body = meta.parent / 'body.bin'
            host = meta.parent.parent.name
            url = 'https://' + host + '/products/' + meta.parent.name
            redirect = None
            follow = root / 'coverage-follow' / host / meta.parent.name
            if response.get('status') in (301, 302) and (follow / 'response.json').exists():
                headers = json.loads((meta.parent / 'headers.json').read_text())
                redirect = headers.get('Location', [''])[0].split('?')[0]
                response = json.loads((follow / 'response.json').read_text())
                body = follow / 'body.bin'
            if response.get('status') != 200 or not body.exists() or url not in index:
                report['unavailable'] += 1
                continue
            raw = body.read_bytes()
            html = raw.decode('utf-8', errors='replace')
            if not verify(index[url], response['url'], html, redirect):
                report['identity_review'] += 1
                continue
            specific = mathey(html) if host == 'matheytissot.com' else []
            extras = [fn(host, html) for fn in extractors]
            digest = sha256(raw).hexdigest()
            facts = list(merge(specific, localized_specs(index[url], html), *extras, common[url, digest]))
            if url in mixed:
                facts = [fact for fact in facts if not fact['field'].endswith(('_mm', '_g'))]
            report['matched' if facts else 'no_fields'] += 1
            if facts:
                source = dict(address=response['url'], edition='official-detail/' + digest,
                              observed=datetime.fromtimestamp(body.stat().st_mtime, timezone.utc).date().isoformat())
                out.write(json.dumps(dict(url=url, source=source, facts=facts), ensure_ascii=False) + '\n')
    temp.replace(root / 'coverage-verified.jsonl')
    return report
