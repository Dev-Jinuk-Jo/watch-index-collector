"""Replay public manufacturer catalogs offline. Never auto-publish product candidates."""
from pathlib import Path
from collections import Counter, defaultdict
from datetime import datetime, timezone
from decimal import Decimal, InvalidOperation
import csv, hashlib, html, json, re, sqlite3
from urllib.parse import quote
from catalog_extras import candidates
from catalog_details import replay

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
STORES = json.loads((HERE/'official-stores.json').read_text())
RAW = ROOT/'.run/current'
OUT = RAW/'catalog'
EXISTING = ROOT.parent.parent/'.work/watch-brand-collector/public-replay/brands.csv'
VERSION = 'official-catalog-v1'

def text(s):
    return ' '.join(html.unescape(re.sub(r'<[^>]*>', ' ', s or '')).split())

def rx(pattern, s):
    return bool(re.search(pattern, s, re.I))

HOLD = (r'\b(?:discontinued|decommissioned|retired|archived?|archives|archival|past collection|outlet|clearance|end[ -]of[ -](?:line|life)|last[ -]?(?:chance|call|pieces?|units?)|sold[ -]?out|out[ -]of[ -]stock|soldout|final[ -]sale|no longer available|while stocks last|vault|pre[ -]?(?:owned|loved|order|sale)|second[ -]hand(?: watch)?s? marketplace|used watches|refurbished|reconditioned|open[ -]box|ex[ -]display|sample|prototype|marketplace|returns?|trade[ -]in|coming[ -]soon|waitlist|waiting list|lottery|raffle|reservation|deposit|sandbox|dummy|test|private sale|employee|members only|repair|restored|not for sale|hidepdp|ucd-hidden|hidden product|do not publish|hidden from|password protected|exclusive access|hide-product|hidden|unpublished|not available|retour|épuisé|ausverkauft)\b')
PART = (r'\b(?:accessories|accessory|straps?|watch bands?|watch roll|watch winders?|watch box|bracelets?|buckles?|clasps?|bezels?|keychain|books?|wallet|notebook|gift card|warranty|clocks?|stopwatch(?:es)?|pocket watch(?:es)?|timer|sunglasses|giftset|bundles?|kits?|pendant|ring|shirts?|hats?|caps?|merch|band|chain|replacement|parts?|displays?|services?|apparel|tool kit|caseback|jewelry|jewellery|earrings?|necklace|jacket|pin|spring bars?|travel pouch|bags?|glasses|custodia|armband|winder|uhrenarmbänder|paski|boucle|porte-clés)\b')
TYPES = (r'(?:(?:automatic|mechanical|analog|quartz|solar|sport|manual wind|classic|diver|automatic wrist) )?(?:wrist)?watch(?:es)?(?:$| [|>—]|, new| for (?:men|women)| - (?:analog|digital)| \(w/o strap\))|(?:montres?|zegarek|timepiece|automatiku[h]?ren|quarzuhren|(?:mechanische |quarz )?chronographen|handaufzug|(?:in|col)-watch)$')
RULES = {
    'danish':r'^Horloges$', 'delma':r'^(Gents|Ladies) Collection$', 'detroit':r'^Timepieces$',
    'ice':r'^201$', 'aquatico':r'^Watches,', 'mwc':r'^(Classic Range|Divers Watches)',
    'maven':r'^(Analog|Marble)$','knot':r'^(Thin solar|automatic power reserve)$',
    'about':r'^(?:Quartz|Automatic|Mechanical)$','astor':r'^Mechanical$',
    'aristo':r'uhren$|chronographen$','jackmason':r'^GMT$|^Canton$|^Strat-o-timer',
    'nivada':r'^Watches >','wolbrook':r' - Watch$','lil':r'^(?:Chronograph|Huxley|Octachrono)',
    'elliot':r'^(?:Holton|Canford|Bloxworth|Kimmeridge|Beachmaster|Tyneham|Broadstone)',
    'maen':r'^(Manhattan|Hudson|Brooklyn|Skymaster)', 'dwiss':r'^([RM]\d|C2)$',
    'swc':r'^SWC ARK', 'william':r'^(Valiant|Triumph|Fearless|Fire Exit|Bronze) Collection',
    'bravur':r'^(Grand Tour|BW003)$','bausele':r'^Watch —','straton':r'Automatic or Quartz',
    'undone':r'^(IN|COL)-watch$', 'isotope':r' watch$', 'rze':r'^(?:Quartz|Automatic) Watches$',
}

def kind(k,p,title,body):
    cat = text(p.get('product_type')).strip()
    vendor = text(p.get('vendor'))
    tags = ' | '.join(p.get('tags') or [])
    marker = ' '.join([title,cat,p['handle'].replace('-',' '),tags])
    marker=marker.replace('_',' ')
    if rx(r"\bkill\b|preorderauto|shareholder|unreleased|owner.s group|build your|custom build|collector set|formation pack|time ring|restricted|display only|club only|back[ -]?order|unlisted|factory seconds|b.stock|ex.demo|last stock|pre.launch",marker) or rx('vintage',title):
        return 'lifecycle_review'
    if rx(r'\b(?:pre[ -]?(?:orders?|sale|loved)|sold[ -]?out|out of stock|currently unavailable|new old stock|last chance|last units|retiring|past collection|waitlist|back[ -]?order|no longer in production)\b',body):
        return 'lifecycle_review'
    if any(t.casefold() in ('vintage','vintage dive watches','style:vintage') for t in p.get('tags',[])):
        return 'lifecycle_review'
    if rx(HOLD,marker.replace('Hidden recommendation','')) or rx(r'\b(?:vintage|preowned|preloved|new old stock|NOS|previously owned|second.hand watch|used watch|preworn)\b',cat+' '+title):
        return 'lifecycle_review'
    if rx(r'\b(?:discontinued|has been retired|end.of.line|while stocks last|no longer (?:available|produced)|is sold out|mint condition|pre.owned|previously owned|refurbished|second.hand watch|pre.order only|out of production|used condition)\b',body):
        return 'lifecycle_review'
    if rx(PART,cat) or rx(r'^(?:watch - (?!analog|digital)|access|.*(?:strap|winder|accessor|band|clocks?|pocket|buckle|bracelet)s?$)',cat):
        return 'non_watch'
    if rx(r'\b(?:gift set|mystery watch|mystery automatic watch|mystery quartz watch|watch winder|watch roll|wristband only|strap only|bracelet only|pocket watch|stopwatch|clock|gift card|test product|travel case|notebook|gift box|service kit|dummy|raffle)\b',title):
        return 'non_watch'
    if k in ('gruppo','mwc') and not vendor.lower().startswith({'gruppo':'gruppo gamma','mwc':'mwc'}[k]):
        return 'vendor_review'
    if k=='maven' and rx(r'\b(?:pair|1[468]mm|20mm|22mm)\b',title):return 'unclassified'
    if k=='danish' and 'Case_WidthMM-' in tags:return 'watch'
    if k=='eska' and 'montre' in p['tags']:return 'watch'
    if k=='vague' and rx('quartz|automatic',tags) and cat!='tuning':return 'watch'
    if k=='fears' and rx('facebook|whatsapp',marker):return 'lifecycle_review'
    if k=='braun' and rx(r'^BN\d+ .*\bwatch\b',title) and not rx('replacement|strap only',title):return 'watch'
    if k=='roue' and rx(r'^(TPS|Cal|HDS|CHR|SSD) [a-z]+$',title):return 'watch'
    if k=='doxa':
        return 'watch' if vendor.lower()=='watches' else 'non_watch'
    if k=='stuhrling' and not rx(r'^st[üu]hrling$',vendor):
        return 'vendor_review'
    if k=='nixon' and not rx(r'^Watch - (?:Analog|Digital)',cat):
        return 'non_watch'
    if rx('^'+TYPES,cat) or (k in RULES and rx(RULES[k],cat)):
        return 'watch'
    if rx(PART,title) or rx(r'bracelet|strap|accessor|gift|case only|bezel|dial only|watch.band|caseback|repair|buckle|band.only|watch.box|wallet|tool.kit',p['handle']):
        return 'unclassified'
    if k=='stuhrling' and (rx(r"^(men|women)'s watches$",cat) or rx(r'\b(?:quartz|automatic|mechanical)\b',title)):return 'watch'
    if k=='venezianico' and rx(r'^(Arsenale|Redentore|Nereide|Bucintoro|Ultraleggero).* - \d{7}[A-Z]*$',title):return 'watch'
    if k=='aquatico' and rx(r'^(Westport Automatic|Eagle Ridge Bronze).* Dial$',title):return 'watch'
    if k=='shinola' and rx(r'\bwatch - ',title):return 'watch'
    if k=='mathey' and rx(r"(?:Women's|Men's) Watches",tags):
        return 'watch'
    if k=='graham' and 'Watches:' in tags and 'strap' not in tags.lower():
        return 'watch'
    if k=='seagull' and rx('wristwatch',body):
        return 'watch'
    if k=='raymond' and rx(r'\bwatch\b',tags) and not rx(r'^Z',str(p['variants'][0]['sku'])):
        return 'watch'
    if k=='ingersoll' and rx(r'\bI\d{3,}',title):
        return 'watch'
    if k in ('aquatico','crafter','roue','venezianico','mwc','shinola','vincero','marloe','vario','sangin','mrjones','zelos','brew','fears','lejour','isotope','ciga','raven','autodromo','panzera','ventus','seagull','heron','zinvo','william','bravur','maen','swc','rze','jackmason','straton','vulcain','benrus','dwiss','boldr','eterna','bausele','wise','wisetime','aristo','excelsior','oak'):
        if rx(r'\b(?:chronograph|mechanical watch|automatic watch|wristwatch|quartz watch|dive watch|diver.s watch)\b',title) or (rx(r'\b(?:watch|chronograph|automatic|quartz|calibre|caliber|movement|miyota|uhrwerk)\b',body+' '+title) and rx(r'\b(?:dial|case diameter|case size|sapphire|power reserve|water resistance|caliber|calibre|mechanical movement|automatic movement)\b',body)):
            return 'watch'
    return 'unclassified'

def description_facts(store, title, body, add):
    # Keep the literal match for review even when the catalog uses English field values.
    if not rx(r'\b(?:mech?a[- ]?quartz|rose quartz|quartz dial|solar|kinetic|hybrid|non[- ]automatic)\b', title):
        for match in re.finditer(r'\b(automatic|quartz)\b', title, re.I):
            add('movement', match[1].lower(), '', title if len(title) <= 140 else match[0])
    for value, pattern in (
            ('automatic', r'automatic jump hour movement|mouvement automatique|automatic-werk|mechanizm automatyczny'),
            ('manual winding', r'schweizer handaufzug'),
            ('quartz', r'mouvement à quartz|quarz-werk|mechanizm kwarcowy')):
        for match in re.finditer(r'\b(?:' + pattern + r')\b', body, re.I):
            add('movement', value, '', match[0])

    for match in re.finditer(r'\b(stainless[- ]steel|titanium) (?:watch )?case\b(?![- ]back)|\b(Edelstahl|Titan)gehäuse\b', body, re.I):
        value = 'titanium' if match[0].lower().startswith('titan') else 'stainless steel'
        add('case_material', value, '', match[0])
    for match in re.finditer(r'\b(square|rectangular|round|octagonal|cushion[- ]shaped) case\b(?![- ]back)', body, re.I):
        add('case_shape', match[1].lower(), '', match[0])
    for match in re.finditer(r'\b(sun[- ]?ray|sunburst|brushed|waffle textured) dial\b(?!s|[- ]ring)', body, re.I):
        add('dial_finish', match[1].lower(), '', match[0])
    for match in re.finditer(r'\b(?:diameter of the case:|średnica zegarka to) (\d{2}(?:[.,]\d+)?)\s*mm\b', body, re.I):
        add('case_diameter', match[1].replace(',', '.'), 'mm', match[0])
    for match in re.finditer(r'\bcase measures (\d{2}(?:[.,]\d+)?)\s*mm in width\b', body, re.I):
        add('case_width', match[1].replace(',', '.'), 'mm', match[0])
    if store == 'doxa':
        for match in re.finditer(r'\bat (\d{2}(?:[.,]\d+)?)\s*mm, the case diameter\b', body, re.I):
            add('case_diameter', match[1].replace(',', '.'), 'mm', match[0])
    if store == 'balticus':
        for match in re.finditer(r'\bszafirow(?:e szkiełko|e szkło|ym szkłem)\b', body, re.I):
            add('crystal', 'sapphire', '', match[0])
    if store == 'bellross':
        for match in re.finditer(r'\bcalibre (BR-CAL\.\d{3})\b(?![-/])', body, re.I):
            add('caliber', match[1], '', match[0])
    if store == 'aristo':
        for match in re.finditer(r'(?:Edelstahl(?:gehäuse)?|Titangehäuse|Gehäuse)(?: (?:poliert|satiniert|gebürstet))?, Ø\s*(\d{2}(?:[.,]\d+)?)\s*mm\b', body, re.I):
            add('case_diameter', match[1].replace(',', '.'), 'mm', match[0])
    for match in re.finditer(r'\bréserve de marche de (\d{2,3})\s*(?:heures|h)\b', body, re.I):
        add('power_reserve', match[1], 'h', match[0])

    for match in re.finditer(
            r'\b(?:wasserdicht(?:heit)?|étanchéité|étanche)(?: (?:bis|à|de))?[: ]+\s*(\d{1,4})\s*(atm|bar|m)\b'
            r'|\b(?:wodoszczelnoś(?:ć|cią)(?: na poziomie)?|pressure-resistant to|waterproof to a depth of|water resistance at) (\d{1,4})\s*(atm|bar|m|metres?|meters?)\b'
            r'|(?<![\d.,])\b(\d{1,4})\s*(atm|bar|m|meters?|metres?) (?:of )?(?:water (?:rating|resistance|resistant)|waterproof rating)\b',
            body, re.I):
        number, unit = [g.lower() for g in match.groups() if g]
        add('water_resistance', number, 'm' if unit.startswith('m') else unit, match[0])
    for match in re.finditer(r'\brated at (\d{1,3})\s*ATM for dives\b', body, re.I):
        add('water_resistance', match[1], 'atm', match[0])

    # Restrict identifiers to movement families with explicit manufacturer and model.
    for match in re.finditer(
            r'\b(?:Miyota [0-9][A-Z0-9]\d\d|Sellita SW[ -]?\d{3}(?:-\d+)?|'
            r'(?:TMI|Seiko) (?:NH|VH|VK)\d{2}[A-Z]?|Argonite \d{3,4})\b(?![-/]|[.]\d)',
            body, re.I):
        prefix = body[max(0, match.start() - 40):match.start()]
        if not rx(r'\b(?:than|unlike|compared to|based on|similar to|previously|instead of|not|module for)\b[^.,;:]*$', prefix):
            add('caliber', match[0], '', match[0])
    if store == 'pequignet':
        for match in re.finditer(r'\bCalibre (?:Initial|Royal)\b(?:\s?®)?(?: Chronographe| Tourbillon)?', body):
            add('caliber', match[0].replace('®', '').strip(), '', match[0])

def specifications(k,p,title,body):
    facts = {}
    def add(field,num,unit,source):
        # Keep the more specific manufacturer tag if prose only repeats its base metal.
        if field == 'case_material' and num == 'stainless steel':
            if any(v.replace(' ', '') in ('stainlesssteel', 'stainlesssteelpolished') for v, _ in facts.get(field, {})):
                return
        facts.setdefault(field,{}).setdefault((num,unit),source[:140])
    tags=' | '.join(p.get('tags') or [])
    if k in ('avi8', 'nubeo', 'spinnaker'):
        series = text(p.get('vendor'))
        if rx(r'\bautomatic\b', series) and not rx(r'\b(?:quartz|solar|hybrid)\b', series):
            add('movement', 'automatic', '', series)
    for tag in p.get('tags') or []:
        m=re.fullmatch(r'(?:(?:movement(?: type)?|mvmt|type)[ _:-]+)?(automatic|quartz|solar|manual winding)(?: powered)?',tag,re.I)
        if m:add('movement',m[1].lower(),'',tag)
        m=re.fullmatch(r'(?:water[ -]?resistan(?:ce|t)[ _:=-]+)?(\d{1,4})\s*(atm|bar|m)',tag,re.I)
        if m:add('water_resistance',m[1],m[2].lower(),tag)
        m=re.fullmatch(r'(straplug|lug size|bandwidth|case_widthmm)[ _:-]+(\d{2}(?:\.\d+)?)\s*mm',tag,re.I)
        if m:add({'straplug':'lug_width','lug size':'lug_width','bandwidth':'band_width','case_widthmm':'case_width'}[m[1].lower()],m[2],'mm',tag)
        m=re.fullmatch(r'(case[- _]?material|dial[- _](?:filter-)?colou?r)[ _:-]+([\w /&.-]{2,45})',tag,re.I)
        if m:add('case_material' if tag.lower().startswith('case') else 'dial_color',m[2].lower(),'',tag)
        if tag.lower()=='sapphire crystal':add('crystal','sapphire','',tag)
    for m in re.finditer(r'\bcase[- _]?(width|diameters?|size)[: _-]+\s*(\d{2}(?:[.,-]\d{1,2})?)\s*mm\b',tags,re.I):
        add('case_'+m[1].lower().rstrip('s'),m[2].replace('-','.').replace(',','.'),'mm',m[0])
    for m in re.finditer(r'\b(?:case\s+)?(diameter|case size|case width|case thickness|case height|lug width|lug.to.lug|case length|gehäusedurchmesser)\s*(?:of|is|:|=|-|Ø)?\s*(\d{1,2}(?:[.,]\d{1,2})?)\s*mm\b',body,re.I):
        label=m[1].lower().replace(' ','_')
        if label in ('diameter','gehäusedurchmesser'):
            if not m[0].lower().startswith(('case','gehäuse')):continue
            label='case_diameter'
        label=re.sub(r'lug.to.lug','lug_to_lug',label)
        value=m[2].replace(',','.')
        if label.startswith('case_') and label not in ('case_thickness','case_height') and float(value)<12:continue
        add(label,value,'mm',m[0])
    for m in re.finditer(r'\b(?:power reserve(?: of| up to)?\s*[:=-]?\s*(\d{2,3})\s*(?:h|hours?|hrs?)|(\d{2,3})[- ](?:hour|hours|h)\s+power reserve)\b',body,re.I):
        add('power_reserve',m[1] or m[2],'h',m[0])
    for m in re.finditer(r'\b(?:water[- ]?resistan(?:ce|t)|waterproof)(?:\s+(?:of|to|up to|rated to))?\s*[:=-]?\s*(\d{1,4})\s*(atm|bar|m|metres?|meters?)\b',body,re.I):
        add('water_resistance',m[1],m[2].lower() if m[2].lower() in ['atm','bar'] else 'm',m[0])
    for m in re.finditer(r'\b(\d{2}(?:[.,]\d+)?)\s*mm\b',title,re.I):
        if 24<=float(m[1].replace(',','.'))<=55 and not rx('strap|bracelet|band|lug',title):
            add('title_size',m[1].replace(',','.'),'mm',m[0])
    for m in re.finditer(r'\b(automatic|quartz|solar|manual winding|hand[- ]wound|hand[- ]winding)(?:\s+(?:mechanical|chronograph|gmt))?\s+(?:movement|caliber|calibre)\b',body,re.I):
        add('movement',m[1].lower(),'',m[0])
    for m in re.finditer(r'\b(?:movement|antrieb)[_:-](automatic|quartz|solar|manual winding)\b',tags,re.I):
        add('movement',m[1].lower(),'',m[0])
    if rx(r'\b(?:automatic|quartz)\b',p['product_type']):
        m=re.search(r'\b(automatic|quartz)\b',p['product_type'],re.I)
        add('movement',m[1].lower(),'',p['product_type'])
    if rx(r'\bsapphire (?:crystal|glass)\b',body) and not rx('coated|caseback|case back|back glass|rear|display back',body):
        add('crystal','sapphire','',re.search(r'\bsapphire (?:crystal|glass)\b',body,re.I)[0])
    description_facts(k, title, body, add)
    return {f:{'value':v,'unit':u,'evidence':e} for f,items in facts.items() if len(items)==1 for (v,u),e in items.items()}

def valid(v):
    try:return v['available'] is True and v['requires_shipping'] is True and Decimal(v['price'])>0
    except (KeyError,TypeError,InvalidOperation):return False

def export_csv(path,rows,fields):
    with path.open('w',encoding='utf-8-sig',newline='') as f:
        writer=csv.DictWriter(f,fieldnames=fields,extrasaction='ignore')
        writer.writeheader()
        for row in rows:
            writer.writerow({key:("'"+v if isinstance(v,str) and v.lstrip().startswith(('=','+','-','@')) else v) for key,v in row.items()})

def service_rows(products, variants):
    # One product per official listing. Sparse or shared option codes are not model numbers.
    options=defaultdict(list)
    for (key,_),v in variants.items():
        options[key,v['product_id']].append(v)
    for (key,_),row in products.items():
        group=options[key,row['product_id']]
        sku=group[0]['sku'] if len(group)==1 and group[0]['identity']=='unique_sku' else ''
        yield dict(version=VERSION,store=key,brand=row['brand'],productId=row['product_id'],
                   sku=sku,name=row['name'],url=row['url'],observed=row['observed'],
                   snapshot=row['snapshot'],sha256=row['sha256'],facts=json.loads(row['facts']))


def database(tables):
    temp=OUT/'current.tmp'
    temp.unlink(missing_ok=True)
    db=sqlite3.connect(temp)
    try:
        for name,rows in tables.items():
            if not rows:continue
            keys=list(rows[0])
            columns=', '.join('"'+key+'" '+('INTEGER' if isinstance(rows[0][key],int) else 'TEXT') for key in keys)
            db.execute(f'CREATE TABLE {name} ({columns})')
            placeholders=','.join('?' for key in keys)
            db.executemany(f'INSERT INTO {name} VALUES ({placeholders})',([row[key] for key in keys] for row in rows))
        db.execute('CREATE UNIQUE INDEX product ON products(brand,product_id)')
        db.execute('CREATE UNIQUE INDEX variant ON variants(brand,variant_id)')
        db.execute('CREATE INDEX sku ON variants(brand,sku)')
        db.execute('CREATE INDEX options ON variants(brand,product_id)')
        db.execute("CREATE VIEW blocked AS SELECT * FROM brands WHERE feed!='complete' OR products=0")
        db.commit()
        if db.execute('PRAGMA integrity_check').fetchone()!=('ok',):raise ValueError('Invalid SQLite database')
    finally:
        db.close()
    temp.replace(OUT/'current.sqlite3')

def main():
    OUT.mkdir(exist_ok=True)
    products, variants, holds, feeds, stats = {},{},[],[],{}
    supplemental = []
    log=RAW/'http.json'
    http=json.loads(log.read_text()) if log.exists() else {}
    old={r['브랜드'].casefold() for r in csv.DictReader(EXISTING.open(encoding='utf-8-sig'))} if EXISTING.exists() else set()
    for k,(brand,domain) in STORES.items():
        stat=stats[k]=dict(brand=brand,official='https://'+domain,new=brand.casefold() not in old if old else None,feed='missing',products=0)
        seen=set()
        for page in range(1,101):
            file=RAW/(k+('-p'+str(page) if page>1 else '')+'.json')
            code=http.get(file.stem,'')[:3]
            if code and code!='200':
                stat['feed']={'401':'authentication','403':'denied','429':'rate_limit','404':'feed_not_found','000':'transport_error'}.get(code,'redirect' if code.startswith('3') else 'http_error')
                stat['http']=code
                break
            if not file.exists():break
            raw=file.read_bytes()
            digest=hashlib.sha256(raw).hexdigest()
            dt=datetime.fromtimestamp(file.stat().st_mtime,timezone.utc).isoformat()
            origin='https://'+domain+'/products.json?limit=250'+('&page='+str(page) if page>1 else '')
            feeds.append(dict(version=VERSION,brand=brand,url=origin,snapshot=file.name,sha256=digest,observed=dt))
            try: rows=json.loads(raw)['products']
            except (ValueError,KeyError,TypeError):
                stat['feed']='no_catalog';break
            stat['feed']='more_pages' if len(rows)==250 else 'complete'
            if rows and all(p['id'] in seen for p in rows):stat['feed']='repeated_page';break
            for p in rows:
                if p['id'] in seen:continue
                seen.add(p['id'])
                title=text(p['title'])
                body=text(p['body_html'])
                path=stat['official']+'/products/'+quote(p['handle'],safe='-')
                common=dict(brand=brand,product_id=str(p['id']),name=title,category=p['product_type'],vendor=p['vendor'],url=path,observed=dt,snapshot=file.name,sha256=digest)
                result=kind(k,p,title,body)
                if not p.get('published_at') or datetime.fromisoformat(p['published_at'].replace('Z','+00:00'))>datetime.fromisoformat(dt):result='publication_review'
                active=[v for v in p['variants'] if valid(v) and not rx(HOLD,v['title'])]
                if result=='watch' and not active:result='availability_review'
                if result!='watch':
                    holds.append(dict(common,reason=result));continue
                specs=specifications(k,p,title,body)
                if not specs.keys() - {'case_size', 'title_size', 'band_width'}:
                    sku = (active[0].get('sku') or '').strip() if len(active) == 1 else ''
                    supplemental.extend(candidates(dict(store=k, url=path, sku=sku), p, body))
                series=common['vendor'] if k in ('spinnaker','avi8','nubeo') else common['category'] if k=='doxa' else ''
                common['original_name']=title
                if series and series.lower() not in title.lower():common['name']=series+' · '+title
                common['facts']=json.dumps(specs,ensure_ascii=False)
                products[k,p['id']]=dict(common,description=body,options=len(active))
                for v in active:
                    sku=(v.get('sku') or '').strip()
                    if sku.lower() in ('n/a','none','null','na','default','-','0'):sku=''
                    entry=dict(common,variant_id=str(v['id']),sku=sku,option='' if v['title']=='Default Title' else text(v['title']),url=path+'?variant='+str(v['id']))
                    variants[k,v['id']]=entry
            if len(rows)<250:break
        stat.setdefault('http',http.get(k,'')[:3])
        stat['raw']=len(seen)
    counts=Counter((k,v['sku'].casefold()) for (k,_),v in variants.items() if v['sku'])
    for (k,_),v in variants.items():
        v['identity']='no_sku' if not v['sku'] else 'unique_sku' if counts[k,v['sku'].casefold()]==1 else 'shared_sku'
    for k,s in stats.items():
        rows=[p for (a,_),p in products.items() if k==a]
        opts=[v for (a,_),v in variants.items() if k==a]
        s.update(products=len(rows),variants=len(opts),unique_sku=sum(v['identity']=='unique_sku' for v in opts),with_specs=sum(r['facts']!='{}' for r in rows))
    for s in stats.values():
        reasons=Counter(r['reason'] for r in holds if r['brand']==s['brand'])
        s['reason']=s['feed'] if s['feed']!='complete' else '' if s['products'] else (reasons.most_common(1)[0][0] if reasons else 'empty_catalog')
    tables=dict(products=list(products.values()),variants=list(variants.values()),holds=holds,feeds=feeds,brands=list(stats.values()))
    if not products:raise ValueError('No usable snapshots')
    database(tables)
    staged=OUT/'service.tmp'
    with staged.open('w',encoding='utf-8') as stream:
        for row in service_rows(products,variants):
            stream.write(json.dumps(row,ensure_ascii=False)+'\n')
    staged.replace(OUT/'service.jsonl')
    with (OUT/'supplemental.tmp').open('w', encoding='utf-8') as stream:
        for fact in supplemental:
            stream.write(json.dumps(fact, ensure_ascii=False)+'\n')
    (OUT/'supplemental.tmp').replace(OUT/'supplemental.jsonl')
    if RAW == ROOT/'.run/current' and (ROOT/'.run/coverage-detail').is_dir():
        with (OUT/'service.jsonl').open() as stream:
            print('Detail coverage', replay(ROOT/'.run', map(json.loads, stream)))
    options=defaultdict(list)
    for v in variants.values():
        options[v['brand'],v['product_id']].append([v['sku'],v['option']])
    data=[[r['brand'],r['name'],r['url'],json.loads(r['facts']),options[r['brand'],r['product_id']],r['observed'][:10]] for r in products.values()]
    payload=json.dumps(sorted(data,key=lambda r:(r[0],r[1])),ensure_ascii=False).replace('<','\\u003c')
    (OUT/'index.html').write_text((HERE/'current-view.html').read_text().replace('__DATA__',payload))
    export_csv(OUT/'blocked.csv',sorted((s for s in stats.values() if s['reason']),key=lambda s:s['reason']),list(next(iter(stats.values()))))
    for name,rows in tables.items():
        if not rows:continue
        export_csv(OUT/(name+'.csv'),rows,list(rows[0]))
        if name in ('products','variants'):
            with (OUT/(name+'.jsonl')).open('w') as f:
                for row in rows:f.write(json.dumps(dict(row,facts=json.loads(row['facts'])),ensure_ascii=False)+'\n')
    print('brands,new,products,variants,SKU,with_specs:',sum(s['products']>0 for s in stats.values()),sum(s['new'] and s['products']>0 for s in stats.values()),len(products),len(variants),sum(s['unique_sku'] for s in stats.values()),sum(s['with_specs'] for s in stats.values()))
    print('holds',Counter(r['reason'] for r in holds))
    print('unresolved',[k for k,s in stats.items() if s['feed']!='complete' or not s['products']])
if __name__=='__main__':
    import argparse
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--fetch',action='store_true',help='Fetch only missing public catalog pages')
    parser.add_argument('--snapshot',default='current',type=lambda name: name if re.fullmatch(r'[a-zA-Z0-9_-]+',name) else parser.error('Invalid snapshot name'))
    args=parser.parse_args()
    RAW=ROOT/'.run'/args.snapshot
    OUT=RAW/'catalog'
    if args.fetch:
        from fetch_official import collect
        collect(STORES,RAW)
    main()
