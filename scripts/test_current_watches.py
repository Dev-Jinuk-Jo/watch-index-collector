from pathlib import Path
from collections import Counter
from hashlib import sha256
from tempfile import TemporaryDirectory
from unittest import TestCase, skipUnless
from unittest.mock import patch
import json
import runpy

from fetch_official import collect
from venezianico import detail_facts

catalog = runpy.run_path(str(Path(__file__).with_name('current-watches.py')))


class CatalogTests(TestCase):
    def classify(self, name='Pilot', category='Watches', body='', tags=()):
        item = dict(product_type=category, vendor='Brand', handle='pilot', tags=tags)
        return catalog['kind']('testbrand', item, name, body)

    def test_exclusions(self):
        self.assertEqual(self.classify(), 'watch')
        for title in ('Vintage Pilot', 'Pilot Pre-Owned', 'Pilot (Archived)', 'Pilot Gift Set'):
            self.assertNotEqual(self.classify(name=title), 'watch')
        for body in ('Pre-order today', 'Sold out', 'Discontinued', 'No longer produced'):
            self.assertEqual(self.classify(body=body), 'lifecycle_review')
        self.assertEqual(self.classify(tags=['preorderauto']), 'lifecycle_review')
        self.assertEqual(self.classify(category='Watch Straps'), 'non_watch')

    def test_available_physical_option(self):
        item = dict(price='129', available=True, requires_shipping=True)
        self.assertTrue(catalog['valid'](item))
        for change in [dict(price='0'), dict(available=False), dict(requires_shipping=False)]:
            self.assertFalse(catalog['valid']({**item, **change}))

    def test_evidence(self):
        item = dict(product_type='Watches', tags=['case-width:32 mm','movement-automatic'])
        facts = catalog['specifications']('test', item, 'Pilot 40mm', 'Case width 34 mm')
        self.assertNotIn('case_width', facts)
        self.assertNotIn('case_diameter', facts)
        self.assertEqual(facts['movement']['evidence'], 'movement-automatic')

    def facts(self, body, title='Pilot', store='test'):
        return catalog['specifications'](store, dict(product_type='Watch', tags=[]), title, body)

    def test_localized_description_preserves_evidence(self):
        facts = self.facts('Edelstahlgehäuse satiniert, Ø 38,5 mm, wasserdicht 5 atm, '
                           'Schweizer Automatic-Werk Sellita SW 200-1', store='aristo')
        self.assertEqual(facts['case_diameter']['value'], '38.5')
        self.assertEqual(facts['case_material']['value'], 'stainless steel')
        self.assertEqual(facts['water_resistance'], dict(value='5', unit='atm', evidence='wasserdicht 5 atm'))
        self.assertEqual(facts['movement']['value'], 'automatic')
        self.assertEqual(facts['caliber']['value'], 'Sellita SW 200-1')
        facts = self.facts('Calibre Initial®, réserve de marche de 65 heures, étanchéité 5 ATM.', store='pequignet')
        self.assertEqual(facts['power_reserve']['value'], '65')
        self.assertEqual(facts['caliber']['value'], 'Calibre Initial')
        self.assertEqual(facts['water_resistance']['unit'], 'atm')

    def test_water_rating_and_title(self):
        facts = self.facts('50 Meter / 5 ATM water rating.', title='Chronograph Quartz')
        self.assertEqual(facts['water_resistance']['value'], '5')
        self.assertEqual(facts['water_resistance']['unit'], 'atm')
        self.assertEqual(facts['movement']['value'], 'quartz')

    def test_explicit_case_dial_and_pressure_labels(self):
        facts = self.facts('At 40mm, the case diameter of the SUB 600T remains unchanged. '
                           'The case is pressure-resistant to 60 bar (600 meters).', store='doxa')
        self.assertEqual(facts['case_diameter']['value'], '40')
        self.assertEqual(facts['water_resistance']['unit'], 'bar')
        self.assertEqual(facts['water_resistance']['value'], '60')
        facts = self.facts('A cushion-shaped case with a sunray dial. Waterproof to a depth of 100 metres (10 ATM)')
        self.assertEqual(facts['case_shape']['value'], 'cushion-shaped')
        self.assertEqual(facts['dial_finish']['value'], 'sunray')
        self.assertEqual(facts['water_resistance']['value'], '100')
        self.assertEqual(self.facts('Square case back. Silver sunray dials. Bracelet 20 mm.'), {})
        self.assertNotIn('case_diameter', self.facts('40mm case', 'Arthur 40mm'))
        self.assertNotIn('case_shape', self.facts('Square case or round case.'))

    def test_polish_watch_labels(self):
        facts = self.facts('Średnica zegarka to 34mm. Mechanizm automatyczny, szafirowe szkiełko. '
                           'Wodoszczelność na poziomie 10 ATM.', store='balticus')
        self.assertEqual(facts['case_diameter']['value'], '34')
        self.assertEqual(facts['movement']['value'], 'automatic')
        self.assertEqual(facts['crystal']['value'], 'sapphire')
        self.assertEqual(facts['water_resistance']['value'], '10')
        self.assertEqual(self.facts('Z wodoszczelnością 20 ATM')['water_resistance']['value'], '20')

    def test_series_only_for_stores_using_vendor_as_collection(self):
        item = dict(product_type='Watches', tags=[], vendor='Orbiter Automatic Limited Edition')
        extract = catalog['specifications']
        self.assertEqual(extract('nubeo', item, 'Ocean', '')['movement']['evidence'], item['vendor'])
        self.assertEqual(extract('other', item, 'Ocean', ''), {})
        self.assertEqual(extract('avi8', item, 'Quartz', ''), {})

    def test_ambiguous_and_unrelated_specs_are_omitted(self):
        self.assertEqual(self.facts('Steel dial Ø 32 mm, titanium case back. 1.5 ATM water rating.',
                                    title='Mecha-quartz', store='aristo'), {})
        self.assertEqual(self.facts('Miyota 9015 or Miyota 9075. Water resistant 5 ATM, '
                                    '10 ATM water resistance. Quartz movement.', title='Pilot Automatic'), {})
        self.assertNotIn('movement', self.facts('', title='Automatic / Quartz'))
        self.assertNotIn('caliber', self.facts('Sellita SW200-1a and Miyota 9100/9015'))
        self.assertNotIn('caliber', self.facts('Thinner than a Seiko NH34.'))

    def test_preserves_more_specific_material_tag(self):
        item = dict(product_type='Watch', tags=['Case Material_Stainless steel polished'])
        facts = catalog['specifications']('test', item, 'Pilot', 'Stainless steel case')
        self.assertEqual(facts['case_material']['value'], 'stainless steel polished')

    @patch('fetch_official.subprocess.run')
    def test_resume(self, curl):
        with TemporaryDirectory() as root:
            raw = Path(root)
            (raw/'a.json').write_text('{"products":[]}')
            (raw/'http.json').write_text(json.dumps({'a':'200','b':'403'}))
            collect({'a':['A','a.example'],'b':['B','b.example']}, raw)
            curl.assert_not_called()

    def test_export_keeps_product_and_variant_ids_distinct(self):
        product = dict(product_id='123', brand='A', name='Pilot', url='https://a.example/products/pilot',
                       observed='2026-12-24T00:00:00Z', snapshot='a.json', sha256='abcd', facts='{}')
        option = dict(product_id='123', identity='unique_sku', sku='A1')
        products = {('a', 123): product}
        variants = {('a', 456): option}
        export = catalog['service_rows']
        self.assertEqual(next(export(products, variants))['sku'], 'A1')
        variants['a', 789] = dict(option, sku='A2')
        rows = list(export(products, variants))
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]['productId'], '123')
        self.assertEqual(rows[0]['sku'], '')


class SnapshotTests(TestCase):
    def test_venezianico_labels(self):
        facts = detail_facts(['CASE: Ø 40 mm, 44 mm lug-to-lug', 'THICKNESS: 9.95 mm, including crystal',
                              'CRYSTAL: Sapphire, 1.4 mm thickness', 'BEZEL: 120 clicks WR: 20ATM (= 200mt)'])
        self.assertEqual(facts['case_thickness']['value'], '9.95')
        self.assertEqual(facts['lug_to_lug']['value'], '44')
        self.assertEqual(facts['case_diameter']['value'], '40')
        self.assertEqual(facts['water_resistance']['value'], '20')
        self.assertNotIn('case_material', detail_facts(['BEZEL: Stainless Steel']))
        self.assertNotIn('case_diameter', detail_facts(['CASE: Ø39mm', 'DIMENSIONS: Ø42mm']))

    @skipUnless((catalog['ROOT'] / '.run/venezianico/sources.jsonl').exists(), 'No product detail snapshots')
    def test_venezianico_snapshots(self):
        root = catalog['ROOT'] / '.run/venezianico'
        with (catalog['OUT'] / 'service.jsonl').open() as stream:
            listings = {r['productId']: r for r in map(json.loads, stream) if r['store'] == 'venezianico'}
        checked = {}
        with (root / 'sources.jsonl').open() as stream:
            for source in map(json.loads, stream):
                product = source['productId']
                self.assertNotIn(product, checked)
                listing = listings[product]
                self.assertEqual(source['url'], listing['url'])
                self.assertEqual(source['sku'], listing['sku'])
                self.assertEqual(source['snapshot'], product + '.txt')
                raw = (root / source['snapshot']).read_bytes()
                identity, *lines = raw.decode().splitlines()
                if source['sku']:
                    self.assertEqual(identity, 'Ref. ' + source['sku'])
                else:
                    self.assertTrue(listing['name'].replace(' - ', ' ').startswith(identity))
                facts = detail_facts(lines)
                for fact in facts.values():
                    self.assertIn(fact['evidence'], lines)
                    self.assertLessEqual(len(fact['evidence']), 140)
                self.assertTrue({'case_diameter', 'lug_to_lug', 'case_material', 'caliber', 'crystal'} <= facts.keys(), product)
                checked[product] = dict(listing, observed=source['observed'], snapshot=source['snapshot'],
                                        sha256=sha256(raw).hexdigest(), facts=facts)
        self.assertEqual(checked.keys(), listings.keys())
        print('Venezianico', len(checked), Counter(key for row in checked.values() for key in row['facts']))
        with (root / 'service.tmp').open('w', encoding='utf-8') as stream:
            for row in checked.values():
                stream.write(json.dumps(row, ensure_ascii=False) + '\n')
        (root / 'service.tmp').replace(root / 'service.jsonl')

    @skipUnless((catalog['OUT'] / 'service.jsonl').exists(), 'Local service snapshot unavailable')
    def test_snapshot_coverage(self):
        # Compare identical product IDs against their original feed, without rewriting exports.
        source = None
        added, removed = Counter(), Counter()
        checked = []
        total = before = after = lost = 0
        unsupported = {'title_size', 'case_size', 'band_width'}
        with (catalog['OUT'] / 'service.jsonl').open() as stream:
            for row in map(json.loads, stream):
                if source != row['snapshot']:
                    source = row['snapshot']
                    self.assertEqual(Path(source).name, source)
                    raw = (catalog['RAW'] / source).read_bytes()
                    digest = sha256(raw).hexdigest()
                    items = {str(item['id']): item for item in json.loads(raw)['products']}
                self.assertEqual(digest, row['sha256'])
                item = items[row['productId']]
                title = catalog['text'](item['title'])
                body = catalog['text'](item['body_html'])
                facts = catalog['specifications'](row['store'], item, title, body)
                old = row['facts'].keys() - unsupported
                new = facts.keys() - unsupported
                checked.append(dict(row, facts=facts))
                for key in new - old:
                    evidence = facts[key]['evidence']
                    self.assertTrue(evidence and (evidence in title or evidence in body or evidence == catalog['text'](item['vendor'])), (row['url'], evidence))
                added.update(new - old)
                removed.update(old - new)
                total += 1
                before += bool(old)
                after += bool(new)
                lost += bool(old) and not new
        print(f'{total} listings, importable facts: {before} -> {after}, lost all: {lost}')
        print(f'Added: {dict(added)}, removed: {dict(removed)}')
        self.assertGreater(total, 0)
        self.assertGreaterEqual(after, before)
        output = catalog['ROOT'] / '.run' / 'catalog-check'
        output.mkdir(exist_ok=True)
        with (output / 'service.tmp').open('w', encoding='utf-8') as stream:
            for row in checked:
                stream.write(json.dumps(row, ensure_ascii=False) + '\n')
        (output / 'service.tmp').replace(output / 'service.jsonl')
