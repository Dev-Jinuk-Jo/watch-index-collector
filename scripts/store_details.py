"""Product specifications from six storefronts, without storefront recommendations."""
from collections import defaultdict
from html import unescape
import re


_HOSTS = {
    'bellross.com', 'bamfordlondon.com', 'philipstein.com',
    'ice-watch.com', 'mvmt.com', 'undone.com',
}
_INVISIBLE = re.compile(r'<!--.*?-->|<(script|style|svg|noscript|template)\b[^>]*>.*?</\1\s*>', re.I | re.S)
_MM = r'(\d{1,3}(?:[.,]\d{1,3})?)\s*mm\b'
_DIMENSIONS = {
    'case diameter': 'case_diameter_mm',
    'case thickness': 'case_thickness_mm',
    'case width': 'case_width_mm',
    'lug width': 'lug_width_mm',
    'lug to lug length': 'lug_to_lug_mm',
}


def _text(fragment):
    return ' '.join(unescape(re.sub(r'<[^>]+>', ' ', fragment)).split())


def _product(html):
    page = _INVISIBLE.sub(' ', html)
    main = re.search(r'<main(?:\s[^>]*)?>(.*?)</main\s*>', page, re.I | re.S)
    if not main:
        return ''
    content = re.split(
        r'<(?:product-recommendations|product-card|product-block|recommendations-section)\b'
        r'|<(?:section|div)\s[^>]*\b(?:related-products|(?<!strap-)recommendations|recently-viewed|product-card)\b',
        main[1], maxsplit=1, flags=re.I,
    )[0]
    title = re.search(r'<h1\b[^>]*>(.*?)</h1>', content, re.I | re.S)
    if not title or re.search(r'\b(?:strap|bracelet|band|watchband|watchstrap)s?\b', _text(title[1]), re.I):
        return ''
    return ' '.join(content.split())


def _rows(host, content):
    if host in ('bellross.com', 'bamfordlondon.com'):
        french = host == 'bellross.com'
        title = r'spécifications techniques' if french else r'specifications?'
        tag = 'p' if french else 'li'
        for block in re.findall(r'<details\b[^>]*>(.*?)</details>', content, re.I):
            summary = re.search(r'<summary\b[^>]*>(.*?)</summary>', block, re.I)
            if not summary or not re.fullmatch(title, _text(summary[1]), re.I):
                continue
            for item in re.findall(fr'<{tag}\b[^>]*>(.*?)</{tag}>', block, re.I):
                key, _, value = _text(item).partition(':')
                if value.strip():
                    selector = 'main .product-info-accordion details p' if french else 'main details .metafield-rich_text_field li'
                    yield key.strip(), value.strip(), selector
        return
    if host == 'undone.com':
        for block in re.findall(r'<div class="tab-content tab-content-0"[^>]*>(.*?)</div>', content, re.I):
            for key, value in re.findall(r'<h6>([^<]+)</h6>(.*?)(?=<h6>|$)', block, re.I):
                yield _text(key), _text(value), 'main .tab-content-0 .col-md-6 h6'
        return
    if host == 'philipstein.com':
        section = r'<table class="product-specifications__table"[^>]*>(.*?)</table>'
        pair = r'<th\b[^>]*>(.*?)</th>\s*<td\b[^>]*>(.*?)</td>'
        selector = 'main table.product-specifications__table tr'
    elif host == 'ice-watch.com':
        section = r'<ul class="product__accordion-content"[^>]*>(.*?)</ul>'
        pair = r'<li>\s*([^<]+)<span>(.*?)</span>\s*</li>'
        selector = 'main .product__features ul.product__accordion-content li'
    else:
        section = r'<dl class="specification-rows"[^>]*>(.*?)</dl>'
        pair = r'<dt\b[^>]*>(.*?)</dt>\s*<dd\b[^>]*>(.*?)</dd>'
        selector = 'main dl.specification-rows dt + dd'
    for block in re.findall(section, content, re.I):
        if host == 'ice-watch.com' and not re.search(r'<li>\s*Model\s*<span>', block, re.I):
            continue
        for key, value in re.findall(pair, block, re.I):
            yield _text(key), _text(value), selector


def _movement(raw, add):
    if re.search(r'\b(?:automatic|automatique|self[- ]winding)\b', raw, re.I):
        add('energy_source', 'automatic')
    if re.search(r'\b(?:mechanical[- ]quartz hybrid|meca[- ]quartz)\b', raw, re.I):
        add('timekeeping_type', 'meca-quartz')
    elif re.search(r'\bquartz\b', raw, re.I):
        add('timekeeping_type', 'quartz')
    if re.search(r'\b(?:mécanique|mechanical)\b', raw, re.I) and not re.search('quartz', raw, re.I):
        add('timekeeping_type', 'mechanical')
    if not re.search(r'\bor\b|/', raw, re.I):
        code = re.search(
            r'\b(BR-CAL\.\d{3}(?:-[A-Z0-9]+)?|SW\d{3}-\d+|Ronda \d+\.[A-Z]|'
            r'(?:VK|NH|VH|VJ|VX)\d{2}[A-Z]?)\b(?![-/])', raw, re.I)
        if code:
            add('caliber_raw', code[1])
    for match in re.finditer(r'(?:réserve de marche de (\d+) heures|(\d+)[ -]hours? power reserve)\b', raw, re.I):
        add('power_reserve_hours', match[1] or match[2], 'h')


def _measurements(label, raw, add):
    if label in _DIMENSIONS:
        measurement = re.fullmatch(_MM, raw, re.I)
        if measurement:
            add(_DIMENSIONS[label], measurement[1].replace(',', '.'), 'mm')
    elif label in ('boîtier', 'dimensions'):
        for term, field in ((r'largeur|case width', 'case_width_mm'),
                            (r'diamètre|case diameter', 'case_diameter_mm'),
                            (r'[ée]paisseur|case thickness', 'case_thickness_mm')):
            for measurement in re.finditer(fr'\b(?:{term})\s*[-:]?\s*{_MM}', raw, re.I):
                add(field, measurement[1].replace(',', '.'), 'mm')
    elif label in ('étanchéité', 'water resistance', 'water-resistance', 'waterproofness'):
        # Keep the primary published rating. An IP rating is not a pressure or depth.
        rating = re.fullmatch(
            r'(\d+)\s*(m|meters?|mètres?|atm|bar)\.?(?:\s*[/|]\s*\d+\s*(?:atm|ft|meters?|m))*',
            raw, re.I)
        if rating:
            unit = rating[2].lower()
            add('water_resistance', rating[1], 'm' if unit.startswith('m') else unit)
    elif label == 'weight' and (weight := re.fullmatch(r'(\d+(?:\.\d+)?)\s*g', raw, re.I)):
        add('total_weight_g', weight[1], 'g')


def _materials(host, label, raw, add):
    if label == 'boîtier' and host == 'bellross.com':
        # Only the material immediately following case dimensions, never the case back.
        match = re.search(r'[ÉE]paisseur\s*' + _MM + r'\.\s*(Acier|Céramique|Titane|Bronze)\b', raw, re.I)
        if match:
            add('case_materials', match[2])
    elif label == 'case material':
        material = re.split(r',\s*Sapphire Crystal\b', raw, flags=re.I)[0]
        material = re.sub(r'\s*& ceramic bezel$', '', material, flags=re.I)
        if re.search(r'\b(?:steel|ceramic|alloy|alumini?um|titanium|carbon|resin|plastic|silicone|brass|bronze)\b', material, re.I):
            add('case_materials', material)
        if host == 'bamfordlondon.com' and re.search(r',\s*Sapphire Crystal\b', raw, re.I):
            add('crystal_material', 'sapphire')
    elif label == 'materials' and host == 'undone.com':
        case = re.fullmatch(r'Case\s*-\s*(.+?),?\s+Lens\s*-\s*(.+)', raw, re.I)
        if case:
            add('case_materials', case[1])
            add('crystal_material', case[2])
    elif label == 'verre' and re.match(r'Saphir\b', raw, re.I):
        add('crystal_material', 'sapphire')
    elif label in ('verre', 'glass type', 'crystal'):
        add('crystal_material', raw)
    elif label in ('dial color', 'dial colour'):
        add('dial_colors', raw)


def extract(host, html):
    """Return only unambiguous, explicitly labelled product evidence."""
    host = host.lower().removeprefix('www.')
    if host not in _HOSTS:
        return []
    facts = defaultdict(dict)
    if isinstance(html, bytes):
        html = html.decode('utf-8', errors='replace')
    for key, raw, selector in _rows(host, _product(html)):
        evidence = f'{key}: {raw}'
        if raw.casefold() in ('', '-', 'none', 'n/a', 'no', 'not available', 'na') or len(evidence) > 1000 or '\ufffd' in evidence:
            continue

        def add(field, value, unit=''):
            if unit and float(value) <= 0:
                return
            facts[field].setdefault((value.casefold(), unit), dict(
                field=field, value=value, unit=unit,
                evidence=evidence, location=selector,
            ))

        label = key.lower()
        if label in ('type', 'fonctions', 'features', 'movement', 'subdials'):
            for pattern, function in (
                (r'chronographe?', 'chronograph'), (r'GMT', 'GMT'),
                (r'phases de lune', 'moonphase'), (r'date (?:indicator|display)', 'date'),
                (r'dual timezone', 'dual time'), (r'flyback', 'flyback'),
            ):
                if re.search(fr'\b{pattern}\b', raw, re.I):
                    add('functions', function)
        if label in ('movement', 'mouvement', 'movement type', 'type', 'features'):
            _movement(raw, add)
        else:
            _measurements(label, raw, add)
            _materials(host, label, raw, add)
    return [item for field, values in facts.items() if len(values) == 1 or field == 'functions'
            for item in values.values()]
