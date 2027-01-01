"""Conservative DB-field candidates for listings without mapped specifications."""
from collections import defaultdict
import re


def candidates(row, product, body):
    store = row['store']
    title = product['title']
    handle = product['handle']
    if store in ('seagull', 'breda', 'stuhrling', 'straton') or 'montre bague' in body.lower():
        return []
    facts = defaultdict(dict)

    def add(field, value, evidence, location='body_html', unit=''):
        facts[field].setdefault(value, dict(url=row['url'], field=field, value=value, unit=unit,
                                            evidence=evidence, location=location))

    # Explicit dial and bezel labels are separate from strap or general product colour.
    if store in ('oliver', 'nordgreen', 'aquatico'):
        for m in re.finditer(r'\b(black|blue|green|white|brown|silver-rose-gold|rose-gold|gold|silver|navy|orange|burgundy)(?:-fume)?-(dial|bezel)\b', handle):
            add(m[2] + '_colors', m[1], m[0], 'handle')
        if '-steel-case-' in handle:
            add('case_materials', 'steel', 'steel-case', 'handle')
        if '-fume-dial' in handle:
            add('dial_finish', 'fumé', 'fume-dial', 'handle')
    if store == 'mathey':
        if re.search(r'\bAuto\b', title) or '-automatic-' in handle:
            if 'Auto' in title:
                add('energy_source', 'automatic', title, 'title')
            else:
                add('energy_source', 'automatic', handle, 'handle')
        if '-quartz-' in handle and handle.endswith('-' + row['sku'].lower()):
            add('timekeeping_type', 'quartz', handle, 'handle')
    if store == 'nixon' and product['product_type'] in ('Watch - Analog', 'Watch - Digital'):
        category = product['product_type']
        add('display_type', category.split()[-1].lower(), category, 'product_type')
    if store in ('avi8', 'nubeo', 'spinnaker'):
        series = product['vendor']
        for phrase in ('chronograph', 'dual time'):
            if phrase in series.lower():
                add('functions', phrase, series, 'vendor')
        if 'meca-quartz' in series.lower():
            add('timekeeping_type', 'meca-quartz', series, 'vendor')

    for index, tag in enumerate(product['tags']):
        location = f'tags[{index}]'
        if store == 'philip' and tag == 'Movement Type_Swiss Ronda':
            add('movement_maker', 'Ronda', tag, location)
        if tag in ('Automatic Watches', 'Automatique') and store in ('aquatico', 'ice'):
            add('energy_source', 'automatic', tag, location)
        if tag == 'Movement Type_Swiss Quartz' or (store == 'nixon' and tag.endswith('-quartz-watches')):
            add('timekeeping_type', 'quartz', tag, location)
        if tag in ('Blue Dial Watches', 'dial-white', 'dial-cream', 'dial-black'):
            add('dial_colors', 'blue' if tag.startswith('Blue') else tag[5:], tag, location)
        if tag in ('solar-watches', 'solar'):
            add('energy_source', 'solar', tag, location)
        if tag == 'Movement: mechanical':
            add('timekeeping_type', 'mechanical', tag, location)
        if tag == 'Movement: jump hour':
            add('functions', 'jump hour', tag, location)
        if tag == 'manual wind':
            add('energy_source', 'manual winding', tag, location)
        if tag in ('Movement GMT', 'gmt', 'GMT', 'chronograph', 'chronograph-watches', 'Chronograph'):
            add('functions', 'GMT' if 'gmt' in tag.lower() else 'chronograph', tag, location)
    for index, option in enumerate(product['options']):
        if option['name'].lower() != 'movement' or not option['values']:
            continue
        # A single product can have several different calibres. Only keep common facts.
        values = option['values']
        location = f'options[{index}].values'
        if all(re.search(r'\bG100\b', value) for value in values):
            add('caliber_raw', 'G100', ' / '.join(values), location)
        if all(re.search(r'\bG101\b', value) for value in values):
            add('caliber_raw', 'G101', ' / '.join(values), location)
        if all('(automatic)' in value.lower() for value in values):
            add('energy_source', 'automatic', ' / '.join(values), location)

    for pattern, function in (
            (r'chrono(?:graph)?', 'chronograph'), (r'GMT', 'GMT'), (r'dual time', 'dual time'),
            (r'day-date', 'day-date'), (r'moonphase', 'moonphase'), (r'flyback', 'flyback')):
        if re.search(r'\b' + pattern + r'\b', title, re.I):
            add('functions', function, title, 'title')
    if re.search(r'\bsolar\b', title, re.I) and store in ('nixon', 'mvmt', 'vaer', 'vero'):
        add('energy_source', 'solar', title, 'title')
    if store == 'shinola':
        for m in re.finditer(r'\b(?:white mother of pearl dial|dial in white mother of pearl)\b', body, re.I):
            add('dial_colors', 'white', m[0])
        for m in re.finditer(r'\bpolished two-tone case\b', body, re.I):
            add('case_colors', 'two-tone', m[0])
        if re.search(r'\bWhite Mother of Pearl\b', title, re.I) and re.search(r'\bMother of Pearl dial\b', body, re.I):
            add('dial_colors', 'white', title, 'title')
    if store == 'pequignet':
        for m in re.finditer(r'\bbo[iî]tier et d.un bracelet acier\b', body, re.I):
            add('case_materials', 'steel', m[0])
        for m in re.finditer(r'\bindique le jour, les heures, les minutes et les secondes\b', body, re.I):
            add('functions', 'day', m[0])
    if store == 'philip':
        # A collection can include both square and round watches. Require a case description.
        for m in re.finditer(r'\b(square|round) case\b(?![- ]back)', body, re.I):
            add('case_shape', m[1].lower(), m[0])
        for m in re.finditer(r'\b(white|black|red) mother of pearl dial\b|\b(purple) dial\b', body, re.I):
            add('dial_colors', (m[1] or m[2]).lower(), m[0])
        for pattern, field, value in (
                (r'stainless[- ]steel case(?![- ]back)', 'case_materials', 'stainless steel'),
                (r'rose gold plated case(?![- ]back)', 'case_coating', 'rose gold plated'),
                (r'dual-time zone dials?', 'functions', 'dual time'),
                (r'Japanese mechanical movement', 'timekeeping_type', 'mechanical')):
            match = re.search(r'\b' + pattern + r'\b', body, re.I)
            if match:
                add(field, value, match[0])
    if store == 'deepblue':
        for pattern, field, unit in (
                (r'watch width is (\d+(?:\.\d+)?)mm', 'case_width_mm', 'mm'),
                (r'(\d+)mm Lug To Lug', 'lug_to_lug_mm', 'mm'),
                (r'(\d+)mm Thick', 'case_thickness_mm', 'mm'),
                (r'Weight is (\d+)gm', 'total_weight_g', 'g')):
            match = re.search(pattern, body, re.I)
            if match:
                add(field, match[1], match[0], unit=unit)
        for match in re.finditer(r'Miyota Quartz OS-10 Movement|VX 43 QUARTZ D/D movement', body):
            add('caliber_raw', 'OS-10' if 'Miyota' in match[0] else 'VX 43', match[0])
            add('timekeeping_type', 'quartz', match[0])
        if '3 Year battery life' in body:
            add('battery_life_months', '36', '3 Year battery life', unit='months')
    if store == 'eterna':
        for pattern, field, unit in (
                (r'Diameter: (\d+(?:\.\d+)?) mm', 'case_diameter_mm', 'mm'),
                (r'W/R: (\d+(?:\.\d+)?) m', 'water_resistance', 'm'),
                (r'Case Material: (Stainless Steel)', 'case_materials', ''),
                (r'Dial Color: (Black|Silver)', 'dial_colors', ''),
                (r'Glass: (Sapphire)', 'crystal_material', ''),
                (r'Shape: (Round)', 'case_shape', ''),
                (r'Finish: (Sunburst)', 'dial_finish', ''),
                (r'Back: (Open)', 'caseback_type', ''),
                (r'Coating: (PVD Gold)', 'case_coating', '')):
            match = re.search(pattern, body)
            if match:
                add(field, match[1].lower(), match[0], unit=unit)
    if store in ('roue', 'aera', 'vulcain'):
        for m in re.finditer(r'\b(?:limited to(?: only)?|edition of just) (\d+) pieces\b', body, re.I):
            add('limited_quantity', m[1], m[0], unit='pieces')
    if store == 'bellross':
        for m in re.finditer(r'\bdiamètre de (\d{2}) mm\b', body, re.I):
            add('case_diameter_mm', m[1], m[0], unit='mm')
    if store == 'twsteel':
        for m in re.finditer(r'\bDiameter of the case (\d{2})mm\b', body, re.I):
            add('case_diameter_mm', m[1], m[0], unit='mm')
        for m in re.finditer(r'\bbattery life \((\d+) months\)', body, re.I):
            add('battery_life_months', m[1], m[0], unit='months')
        for m in re.finditer(r'\bRonda \d{4}\.D\b', body):
            add('caliber_raw', m[0], m[0])
    for m in re.finditer(r'\b(\d{2})mm[- ]diameter case\b', body, re.I):
        add('case_diameter_mm', m[1], m[0], unit='mm')
    for m in re.finditer(r'\bETA (7001|2892)\b', body):
        add('caliber_raw', m[0], m[0])
        add('movement_maker', 'ETA', m[0])
    colours = {'blanc': 'white', 'bleu': 'blue', 'noir': 'black', 'vert': 'green',
               'rose': 'pink', 'turquoise': 'turquoise', 'argent': 'silver', 'doré': 'gold'}
    for m in re.finditer(r'\bcadran (blanc|bleu|noir|vert|rose|turquoise|argent|doré)\b', body, re.I):
        add('dial_colors', colours[m[1].lower()], m[0])
    for m in re.finditer(r'\b(black|blue|green|white|silver|pink|orange|champagne|cream|maize|nude) (?:enamel |velvet )?dial\b', body, re.I):
        add('dial_colors', m[1].lower(), m[0])
    for m in re.finditer(r'\bbo[iî]tier (?:fin )?(rond|carré|rectangulaire)\b', body, re.I):
        add('case_shape', {'rond': 'round', 'carré': 'square', 'rectangulaire': 'rectangular'}[m[1].lower()], m[0])
    for m in re.finditer(r"\b(?:étanche jusqu['’]à|résistante à|waterproof guarantee \() *(\d+) ATM\b", body, re.I):
        add('water_resistance', m[1], m[0], unit='atm')
    for pattern, field, value in (
            (r'dual time ?zone(?:s| dials?)?|second time zone', 'functions', 'dual time'),
            (r'chronograph movement|signature du chronographe|this chronograph|a chronograph|dress chronograph|racing chronograph|sport chronograph|gran turismo chronograph', 'functions', 'chronograph'),
            (r'date window|date display|guichet (?:de )?date|date est signalée|secondes et date', 'functions', 'date'),
            (r'mechanical alarm|timers, alarms|and an alarm', 'functions', 'alarm'),
            (r'suivi (?:du rythme )?cardiaque', 'functions', 'heart rate monitoring'),
            (r'(?:analyse|suivi) du sommeil', 'functions', 'sleep tracking'),
            (r'montre connectée et géolocalisable', 'functions', 'geolocation'),
            (r'podomètre', 'functions', 'pedometer'),
            (r'notifications instantanées', 'functions', 'notifications'),
            (r'écran digital|cadran sobre et digital', 'display_type', 'digital'),
            (r'écran amoled', 'display_type', 'AMOLED'),
            (r'meca-quartz movement', 'timekeeping_type', 'meca-quartz'),
            (r'hand-wound mechanical movement|manually winding mechanical alarm', 'timekeeping_type', 'mechanical'),
            (r'montre à quartz|solar[- ]powered quartz watch', 'timekeeping_type', 'quartz'),
            (r'bo[iî]tier (?:[\w-]+ )?en acier inoxydable', 'case_materials', 'stainless steel'),
            (r'case: 316L stainless steel', 'case_materials', '316L stainless steel'),
            (r'(?<!stainless[ -])steel case(?![- ]back)', 'case_materials', 'steel'),
            (r'ceramic case(?![- ]back)', 'case_materials', 'ceramic'),
            (r'TR90 resin case', 'case_materials', 'TR90 resin'),
            (r'Côtes de Genève dial', 'dial_finish', 'Côtes de Genève'),
            (r'hammered style dial', 'dial_finish', 'hammered'),
            (r'cushion cases', 'case_shape', 'cushion'),
            (r'tonneau-shaped case', 'case_shape', 'tonneau'),
            (r'spherical case', 'case_shape', 'spherical'),
            (r'open case back|glass caseback', 'caseback_type', 'open'),
            (r'screw[- ]down caseback|screw case-back', 'caseback_type', 'screw-down'),
            (r'tachymeter bezel', 'bezel_function', 'tachymeter'),
            (r'PVD (?:black |blue |gunmetal )?case', 'case_coating', 'PVD'),
            (r'anti reflective sapphire crystal|double-domed sapphire crystal|SAPPHIRE crystal, [Ss]uperluminous', 'crystal_material', 'sapphire')):
        match = re.search(r'\b(?:' + pattern + r')\b', body, re.I)
        if match:
            add(field, value, match[0])
    return [fact for field, group in facts.items() if len(group) == 1 or field == 'functions'
            for fact in group.values()]
