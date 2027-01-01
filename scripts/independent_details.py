"""Read only a watch's own specification block from a stored official page."""
from collections import defaultdict
from html.parser import HTMLParser
import re


class _Visible(HTMLParser):
    def __init__(self):
        super().__init__()
        self.parts = []
        self.skip = None

    def handle_starttag(self, tag, attrs):
        if not self.skip and tag in ('script', 'style', 'svg', 'template', 'noscript', 'nav', 'footer'):
            self.skip = tag

    def handle_endtag(self, tag):
        if tag == self.skip:
            self.skip = None

    def handle_data(self, data):
        if not self.skip and data.strip():
            self.parts.append(data.strip())


# Start and end at site-specific headings. Never parse the entire product page as specs.
_SECTIONS = {
    'autodromo.com': (r'Specifications Anodized Aluminum Case', r'Ships free worldwide'),
    'deepbluewatches.com': (r'Description (?:OMNI CHRONOGRAPH|PRO SUN DIVER)', r'Free U\.S\. Shipping'),
    'jackmasonbrand.com': (r'Specifications All of the technical details', r'Attachment Material:'),
    'roamer.ch': (r'Key Features \d+(?:\.\d+)? mm case diameter', r'Watch Care'),
    'stuhrling.com': (r'Stuhrling [\w .-]{1,70} Rectangle watch Sale price', r'Product Details'),
    'zinvo.us': (r'SPECS MOVEMENT', r'Strap adjusts|On the wrist'),
    'www.benrus.com': (r'Specifications - Case Diameter:', r'User Guide'),
    'vulcain.ch': (r'Called Vulcain Cricket|The Vulcain Cricket is a watch', r'CLICK HERE TO ORDER YOURS'),
    'avi-8.com': (r'Specifications MOVEMENT|Overview \d+ Pieces Only Per Variant', r'Warranty'),
    'humism.com': (r'Specifications Our watches are meticulously', r'Straps :'),
    'nubeowatches.com': (r'Specifications Movement', r'Warranty'),
    'www.traskawatch.com': (r'SAPPHIRE CRYSTAL Cut', r'THE BRACELET'),
    'anordain.com': (r'SPECIFICATIONS Case diameter', r'Warranty'),
    'underd0g.com': (r'Specifications Serious about', r'Functions'),
    'www.eskawatches.com': (r'Case materials?:|Matériaux du bo[iî]tier', r'Facilités|Contenu de la boite'),
    'luminox.com': (r'Watch Details \S+', r'Strap (?!Swiss Made)'),
    'mondaine.com': (r'Watch Details \S+', r'Strap '),
    'www.stratonwc.com': (r'Technical Specifications Case Material', r'Warranty'),
    'rotarywatches.com': (r'Movement: (?:Quartz|Connected|Automatic) Band:', r'Description'),
    'www.marloewatchcompany.com': (r'Product Specification', r'Quantity|Delivery|Shipping'),
    'danhenrywatches.com': (r'Specifications Watch User Guide CASE', r'Story'),
    'rouewatch.com': (r'Caliber Japanese', r'Pressure-Resistant|Warranty|Strap Specifications'),
    'nivadagrenchenofficial.com': (r'Specifications (?:Case Size/ )?Diameter', r'Size Guide|Ask a question'),
    'www.maenwatches.com': (r'SPECIFICATIONS MODEL / CASE DIAMETER', r'FUNCTIONS'),
    'www.shinola.com': (r'Technical Data Product SKU:', r'STRAP |BRACELET |Shipping'),
}

_NUMBER = r'(\d+(?:[.,]\d+)?)'
_DIMENSIONS = {
    'case_diameter_mm': (r'(?:Case diameter|Diamètre du bo[iî]tier|Diameter) *:? *{} *mm',
                         r'{} *mm diameter x'),
    'case_thickness_mm': (r'(?:Thickness|Case depth|Case Height|Épaisseur) *:? *{} *mm',
                          r'{} *mm (?:thickness|depth)'),
    'lug_to_lug_mm': (r'(?:Lug to lug(?: length| height)?|Cornes à cornes|Lugs Distance|Horns to horns) *(?:[:\-] *)?{} *mm',
                      r'{} *mm lug to lug'),
    'lug_width_mm': (r'(?:lug width|entre-corne) *:? *{} *mm', r'{} *mm lug width'),
}


def extract(host, html):
    if host not in _SECTIONS or not html:
        return []
    page = _Visible()
    page.feed(html)
    page.close()
    text = ' '.join(' '.join(page.parts).split())
    start, end = _SECTIONS[host]
    heading = re.search(start, text, re.I)
    if not heading:
        return []
    block = text[heading.start():heading.start() + (4500 if host == 'www.traskawatch.com' else 2200)]
    boundary = re.search(rf'\b(?:{end}|Related products|You may also like|Recommendations|Customer reviews)', block, re.I)
    if not boundary:
        return []
    block = block[:boundary.start()]
    facts = defaultdict(dict)

    def add(field, value, evidence, unit=''):
        facts[field].setdefault((value, unit), dict(field=field, value=value, unit=unit,
                                                    evidence=evidence, location='text=' + heading[0]))

    def measure(field, pattern, unit='mm'):
        for match in re.finditer(r'\b' + pattern.format(_NUMBER) + r'\b', block, re.I):
            if not re.search(r'^(?: *\+ *\d| *or *\d| */ *\d)', block[match.end():], re.I):
                add(field, match[1].replace(',', '.'), match[0], unit)

    # The shared block on these pages includes sizes for other selectable variants.
    mixed = host == 'humism.com' or (host == 'anordain.com' and text.count('Wrist Size') > 1)
    if not mixed and host != 'zinvo.us':
        for field, patterns in _DIMENSIONS.items():
            # In a table "38mm Thickness 11mm" is label-first. Reversing it
            # would assign the previous cell's diameter to the thickness.
            reversed_units = host in ('danhenrywatches.com', 'www.marloewatchcompany.com')
            measure(field, patterns[int(reversed_units)])
    if host == 'stuhrling.com':
        if re.search(r'\bSKU:\s*[\w.-]+', block):
            add('case_shape', 'rectangular', heading[0])
    if host == 'www.benrus.com':
        measure('power_reserve_hours', r'{}-hour power reserve', 'h')
        for m in re.finditer(r'\bETA \d{4}\b', block):
            add('caliber_raw', m[0], m[0])
        for m in re.finditer(r' - (\d+(?:\.\d+)?) ATM water resistance', block):
            add('water_resistance', m[1], m[0].strip(' -'), 'atm')
        if re.search(r'316L stainless steel (?:vertical brushed mid-)?case', block, re.I):
            add('case_materials', '316L stainless steel', '316L stainless steel')
        if 'Open case back' in block:
            add('caseback_type', 'open', 'Open case back')
    if host == 'zinvo.us':
        measure('case_diameter_mm', r'{} MM CASE DIAMETER')
        measure('case_thickness_mm', r'{} MM THICKNESS')
        for m in re.finditer(r'MOVEMENT (Seiko NH\d{2}[A-Z]?), auto-winding', block):
            add('caliber_raw', m[1], m[0])
            add('energy_source', 'automatic', m[0])
        for m in re.finditer(r'CASE [\d.]+mm stainless steel', block):
            add('case_materials', 'stainless steel', m[0])
        if 'CRYSTAL Scratch-resistant Sapphire' in block:
            add('crystal_material', 'sapphire', 'CRYSTAL Scratch-resistant Sapphire')
    if host == 'autodromo.com':
        measure('case_diameter_mm', r'Case Diameter - {}mm')
        measure('case_thickness_mm', r'Case Thickness - {}mm')
        measure('lug_to_lug_mm', r'Lug to Lug Distance - {}mm')
        measure('water_resistance', r'Water Resistant to {} Meters', 'm')
        add('case_materials', 'anodized aluminum', heading[0])
        if '1 Analog, 2 Digital' in block:
            add('display_type', 'analog-digital', '1 Analog, 2 Digital')
    if host == 'roamer.ch':
        measure('case_diameter_mm', r'{} mm case diameter')
        for m in re.finditer(r'\bSoprod P\d+ Caliber\b', block):
            add('caliber_raw', m[0].removesuffix(' Caliber'), m[0])
        if 'Stainless Steel case' in block:
            add('case_materials', 'stainless steel', 'Stainless Steel case')
        if 'black Dial' in block:
            add('dial_colors', 'black', 'black Dial')
    if host == 'vulcain.ch':
        measure('case_diameter_mm', r'{}mm-diameter case')
        measure('limited_quantity', r'made in just {} examples', 'pieces')
        measure('limited_quantity', r'Each version is limited to only {} pieces', 'pieces')
        if 'manually winding mechanical alarm' in block:
            add('energy_source', 'manual winding', 'manually winding mechanical alarm')
            add('functions', 'alarm', 'manually winding mechanical alarm')
    if host == 'jackmasonbrand.com':
        measure('power_reserve_hours', r'Power Reserve: {} Hours', 'h')
        measure('total_weight_g', r'Weight: {}g \(including bracelet\)', 'g')
        for m in re.finditer(r'Movement: (La Joux Perret G\d{3})\b', block):
            add('caliber_raw', m[1], m[0])
        if 'Movement Type: Swiss Made Automatic' in block:
            add('energy_source', 'automatic', 'Movement Type: Swiss Made Automatic')
        if 'Crystal Type: Sapphire' in block:
            add('crystal_material', 'sapphire', 'Crystal Type: Sapphire')
    if host == 'deepbluewatches.com':
        measure('case_width_mm', r'Watch width is {}mm')
        measure('case_length_mm', r'Length is {}mm, Rotating bezel')
        measure('case_thickness_mm', r'Total Height is {}mm')
        measure('case_thickness_mm', r'{}MM Thick')
        measure('lug_to_lug_mm', r'{}MM Lug To Lug \(TOP TO BOTTOM\)')
        measure('total_weight_g', r'Weight is {}gm', 'g')
        measure('water_resistance', r'{} Meters/660 FEET', 'm')
        measure('water_resistance', r'{} Meters AISI 316L', 'm')
        for m in re.finditer(r'Miyota Quartz (OS-10) Movement|(VX 43) QUARTZ D/D movement', block):
            add('timekeeping_type', 'quartz', m[0])
            add('caliber_raw', m[1] or m[2], m[0])
        if '316L stainless steel divers watch' in block:
            add('case_materials', '316L stainless steel', '316L stainless steel divers watch')
        if '3 Year battery life' in block:
            add('battery_life_months', '36', '3 Year battery life')
        for m in re.finditer(r'\b(BLUE|BLACK) DIAL BRACELET', block):
            add('dial_colors', m[1].lower(), m[0])
    if host in ('nubeowatches.com', 'avi-8.com'):
        measure('case_thickness_mm', r'Case Thickness \(mm\) {}')
        measure('lug_to_lug_mm', r'Lug to Lug \(mm\) {}')
        measure('total_weight_g', r'Watch Weight \(g\) {}', 'g')
        if 'MOVEMENT Japanese Quartz' in block:
            add('timekeeping_type', 'quartz', 'MOVEMENT Japanese Quartz')
        if 'bi-directional turning bezel' in block:
            add('bezel_function', 'bi-directional', 'bi-directional turning bezel')
        for m in re.finditer(r'(\d+) Pieces Only Per Variant', block):
            add('limited_quantity', m[1], m[0], 'pieces')
            add('limited_quantity_scope', 'per variant', m[0])
    if host in ('mondaine.com', 'luminox.com'):
        measure('total_weight_g', r'{} g Swiss Made', 'g')
        measure('battery_life_months', r'{} months', 'months')
        measure('water_resistance', r'{} ATM, individually tested', 'atm')
        # In these accordions the units are visible but the labels are icons.
        accordion = html.partition('Technical Information')[2]
        accordion = re.split(r'Customer reviews|Related products|You may also like|recommendations', accordion, 1, flags=re.I)[0]
        for icon, field in (('case_diameter', 'case_diameter_mm'), ('case_height', 'case_thickness_mm'),
                            ('lug_width', 'lug_width_mm')):
            pattern = rf'Icon_{icon}_\d+\.svg[^>]*>.{{0,350}}?<p>\s*(\d+(?:\.\d+)?) mm\s*</p>'
            for cell in re.finditer(pattern, accordion, re.I | re.S):
                add(field, cell[1], cell[1] + ' mm', 'mm')
                facts[field][(cell[1], 'mm')]['location'] = f'.product__callouts-item:has(img[src*="{icon}"]) p'
        # Do not infer the main crystal from the sapphire insert on a bezel.
        block = re.sub(r'protected colored light tube and sapphire crystal', '', block, flags=re.I)
    if host == 'www.marloewatchcompany.com':
        measure('total_weight_g', r'{}g - 2 year warranty', 'g')
        measure('water_resistance', r'{} *ATM water resistance', 'atm')
    if host == 'www.traskawatch.com':
        measure('water_resistance', r'{} ATM-rated case', 'atm')
        measure('power_reserve_hours', r'{} hour power reserve', 'h')
    if host == 'nivadagrenchenofficial.com':
        measure('power_reserve_hours', r'Power Reserve {} Hours', 'h')
    if host == 'www.eskawatches.com':
        measure('power_reserve_hours', r'{}-hour power reserve', 'h')
        measure('power_reserve_hours', r'{} hours of power reserve', 'h')

    for m in re.finditer(r'\b(?:water[ -]resistance|waterproof(?:ing)?|étanchéité|WR|Depth Rating) *(?:[:\-] *)?(\d+) *(ATM|meters?|m)\b', block, re.I):
        add('water_resistance', m[1], m[0], 'atm' if m[2].lower() == 'atm' else 'm')
    for m in re.finditer(r'(?<![.,])\b(\d+) *ATM (?:water resistance|Launch Edition|Crown & Glass)', block, re.I):
        add('water_resistance', m[1], m[0], 'atm')

    for pattern, field, value in (
            (r'(?:case(?: materials?| finish)?|material) *(?:[:\-] *)?(?:polished |brushed )?316L (?:surgical |stainless )?steel|stainless steel 316L|acier 316L|316L hardened stainless steel', 'case_materials', '316L steel'),
            (r'Case Material Stainless Steel\b(?! 316)|Material Stainless Steel Plating', 'case_materials', 'stainless steel'),
            (r'Case CARBONOX™', 'case_materials', 'CARBONOX'),
            (r'Closed screw-down|screw-back case|caseback (?:solid )?screw-in', 'caseback_type', 'screw-down'),
            (r'Display caseback', 'caseback_type', 'display'),
            (r'(?:K1 )?mineral (?:crystal|glass|lens)|Glass: Mineral', 'crystal_material', 'mineral'),
            (r'(?:glass|crystal|verre|Crystal Material & Shape) *:? *(?:double[- ]dome[d]? |double curve |domed |box domed )?sapphire\b(?! coated)|sapphire (?:crystals?|glass|lens)|synthetic sapphire|verre : saphir', 'crystal_material', 'sapphire'),
            (r'(?:Swiss |fully )?mechanical (?:with|movement)', 'timekeeping_type', 'mechanical'),
            (r'meca[- ]?quartz', 'timekeeping_type', 'meca-quartz'),
            (r'Movement: Quartz|Technical Information Quartz|Swiss Quartz|High precision quartz|MOVEMENT Quartz', 'timekeeping_type', 'quartz'),
            (r'automatically wound|automatic (?:Swiss Made )?movement|winding automatic|SW200, automatic|NH35A Automatic|Miyota \d{4} automatic|Movement Type Self-winding', 'energy_source', 'automatic'),
            (r'Hand-Wound Movement', 'energy_source', 'manual winding'),
            (r'Bezel Fixed', 'bezel_function', 'fixed'),
            (r'Bi-Directional [\w-]+ Bezel', 'bezel_function', 'bi-directional'),
            (r'uni-directional rotating bezel', 'bezel_function', 'unidirectional')):
        match = re.search(pattern, block, re.I)
        if match:
            add(field, value, match[0])

    if host == 'www.stratonwc.com':
        # Automatic and quartz versions share one page and differ in thickness.
        for key in ('energy_source', 'timekeeping_type', 'case_thickness_mm'):
            facts.pop(key, None)
    elif not (host == 'www.traskawatch.com' and 'no-date variants' in block
              or host == 'anordain.com' and ' / ' in block):
        for m in re.finditer(r'\b(?:Miyota \d{4}|Seiko (?:\(SII\) )?(?:NH35A|VK63|VD78)|Sellita SW\d{3}(?:-\d)?|La Joux-Perret [DGL]\d{3}|Ronda \d{3}(?:\.24H)?|Argonite \d{3,4}|ST-2115B|TMI VK63|Seiko Japan cal\. VK\d{2}|ETA F06\.412|P024)\b', block, re.I):
            add('caliber_raw', m[0], m[0])
    for m in re.finditer(r'\b(?:Dial Colour|Dial:|Dial Dark|Dial Matte) (Black|White|Cream|Blue|Green|Multicolor|Silver)\b', block, re.I):
        add('dial_colors', m[1].lower(), m[0])
    return [next(iter(options.values())) for options in facts.values() if len(options) == 1]
