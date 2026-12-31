from pathlib import Path
from collections import Counter
from hashlib import sha256
from tempfile import TemporaryDirectory
from unittest import TestCase, skipUnless
from unittest.mock import patch
import json
import runpy

from fetch_official import collect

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
                    self.assertTrue(evidence and (evidence in title or evidence in body), (row['url'], evidence))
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
