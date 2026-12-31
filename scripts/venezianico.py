"""Parse the technical specifications block on Venezianico product pages."""
import re
from collections import defaultdict


def detail_facts(lines):
    fields = defaultdict(dict)

    def add(name, value, unit=''):
        fields[name].setdefault((value, unit), line)

    for line in lines:
        key, _, raw = ' '.join(line.split()).partition(':')
        value = raw.strip()
        if key in ('CASE', 'CASE MATERIAL', 'MATERIAL'):
            material = re.match(r'(?:316L )?Stainless Steel|Titanium|(?:QAl9-4 )?Bronze(?: QAI9-4)?', value, re.I)
            if material:
                add('case_material', material[0].lower())
        if key in ('DIMENSIONS', 'CASE', 'THICKNESS'):
            for match in re.finditer(r'Ø\s*(\d+(?:\.\d+)?)\s*mm', value, re.I):
                add('case_diameter', match[1], 'mm')
            for match in re.finditer(r'lug[ -]to[ -]lug (\d+(?:\.\d+)?)\s*mm|(\d+(?:\.\d+)?)\s*mm lug[ -]to[ -]lug', value, re.I):
                add('lug_to_lug', match[1] or match[2], 'mm')
            for match in re.finditer(r'thickness:?\s*(\d+(?:\.\d+)?)\s*mm|(\d+(?:\.\d+)?)\s*mm thickness', f'{key}: {value}', re.I):
                add('case_thickness', match[1] or match[2], 'mm')
        if key == 'CRYSTAL' and re.search(r'\bsapphire\b', value, re.I):
            add('crystal', 'sapphire')
        if key == 'DIAL' and value.startswith('Guilloché'):
            add('dial_finish', 'Guilloché')
        if key == 'MOVEMENT':
            if re.search(r'\bautomatic\b', value, re.I):
                add('movement', 'automatic')
            for match in re.finditer(r'\b(?:Miyota \d{4}|Sellita SW\d{3}-\d|NH\d{2}A|V\d{4})\b', value):
                add('caliber', match[0])
        # WR may share a line with the bezel on the rendered page.
        for match in re.finditer(r'\b(?:WR|WATER RESISTANCE):\s*(\d+)\s*(ATM|meters?)\b', ' '.join(line.split()), re.I):
            add('water_resistance', match[1], 'atm' if match[2].lower() == 'atm' else 'm')
    return {
        name: dict(value=value, unit=unit, evidence=evidence)
        for name, values in fields.items() if len(values) == 1
        for (value, unit), evidence in values.items()
    }
