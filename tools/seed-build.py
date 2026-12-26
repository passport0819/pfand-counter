#!/usr/bin/env python3
"""
Turns the harvested Open Food Facts records into res/raw/deposits.tsv — the list the app
ships with, so it asks fewer questions on day one.

Statements, packaging rules, manufacturer patterns and manual checks produce amounts.
A manual request to ask beats every rule. A separate table records the winning rule (C-034, C-035).
"""
import glob, hashlib, json, os, re, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import syrup_rule  # noqa: E402
import dairy_jar_rule  # noqa: E402

# Dieselbe Standarddatei wie in seed-from-parquet.sh. Vorher stand hier
# off-raw.jsonl: die Kette las stillschweigend einen alten Restbestand von 600 Sätzen
# statt der 38015 frisch abgezogenen. Gemessen am 22.09.2026.
RAW = os.environ.get("HARVEST_OUT", os.path.join(os.environ.get("TMPDIR", "/tmp"), "off-de-beverages.jsonl"))
# Dairy candidates from the same script (reusable yogurt, cream and milk jars, 0.15).
DAIRY_RAW = os.environ.get("HARVEST_DAIRY_OUT", os.path.join(os.environ.get("TMPDIR", "/tmp"), "off-de-dairy.jsonl"))
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                   "res", "raw", "deposits.tsv")

CAN_SHAPES = {"en:can", "en:drink-can", "en:beverage-can", "en:canned", "en:drinks-can"}
CAN_MATERIALS = {"en:aluminium", "en:aluminum", "en:steel", "en:metal"}
GLASS = {"en:glass", "en:clear-glass", "en:brown-glass", "en:green-glass", "en:dark-glass"}
BOTTLE_SHAPES = {"en:bottle", "en:glass-bottle"}
# Parts that sit ON a container and say nothing about its shape. Found 22.09.2026: a beer that
# lists glass plus a "bottle-cap" and nothing else made the old check read the cap as the
# container's shape, call it "not a glass bottle" and ship it at 0.15.
CLOSURES = {"en:lid", "en:label", "en:bottle-cap", "en:lid-or-cap", "en:seal", "en:sleeve",
            "en:capsule", "en:flip-top", "en:unknown", "de:Schraubverschluss", "de:Kronkorken", "de:Banderole"}
# Beer for the 0.08 rule. Non-alcoholic beer and Radler travel in the same pooled bottles;
# found 22.09.2026 via an alcohol-free wheat beer and a Radler shipped at 0.15. Ginger beer is not
# beer, which is why this is a fixed set and not a substring match.
BEER_CATEGORIES = {"en:beers", "en:non-alcoholic-beers", "en:beer-based-alcoholic-beverages",
                   "en:radler-beers", "en:non-alcoholic-radler-beers"}
# No deposit because it is not a drink sold for drinking, or because the law exempts it.
# Measured 22.09.2026: without the cooking block, 78 tins of coconut milk and plant cream
# landed in the list as 0.25 EUR cans. German deposit law covers BEVERAGE packaging only.
# Milk drinks are NOT in here on purpose: their exemption ended on 01.01.2024, so a
# single-use plastic bottle or can of drinking milk does carry the 0.25 EUR (a carton still does not).
EXCLUDE_CATEGORIES = ("en:wines", "en:sparkling-wines", "en:spirits", "en:liqueurs",
                      "en:champagnes", "en:syrups", "en:concentrated",
                      "en:coconut-milks-and-creams", "en:coconut-milks",
                      "en:plant-based-creams", "en:plant-based-creams-for-cooking",
                      "en:soups", "en:dairy-desserts", "en:fermented-dairy-desserts",
                      "en:non-dairy-desserts", "en:non-dairy-yogurts",
                      "en:soy-milk-yogurts", "en:sauces", "en:condiments")
# Plastic for the large-bottle rule. Measured 22.09.2026 on every plastic bottle whose data
# states its deposit: above 1.0 l, 148 of 149 are single-use; 0.5-1.0 l, 41 % are reusable;
# up to 0.5 l, 12 %. So size settles it above one litre and nowhere else.
PLASTIC = {"en:pet-1-polyethylene-terephthalate", "en:plastic", "en:polyethylene"}
CARTONS = {"en:brick", "en:tetra-pak", "en:paperboard", "en:cardboard"}
# "kloster" was in here until 23.09.2026. Measured then: it changed exactly two entries, and
# both are ordinary 0.08 bottles (see data/geprueft.tsv).
# A monastery name says nothing about the cap.
SWING_TOP = ("flensburger", "grolsch", "buegel", "bügel")

def gtin_ok(code):
    """The GS1 check digit adds up. A code that fails it is a typo in Open Food Facts or a short
    UPC-E read off an EAN-13 (29.09.2026: 11051204 for a 4105120... beer); either way no scan of
    a German bottle should match it, and a UPC-E phantom would count the wrong bottle."""
    n = len(code)
    total = sum((3 if (n - 1 - i) % 2 == 1 else 1) * int(code[i]) for i in range(n - 1))
    return (10 - total % 10) % 10 == int(code[-1])

def norm_code(code):
    code = (code or "").strip()
    if not code.isdigit():
        return None
    if len(code) == 12:          # UPC-A is read as a 13 digit EAN with a leading zero
        code = "0" + code
    return code if len(code) in (8, 13) and gtin_ok(code) else None

# Same pattern as MakerHint.VOLUME in the app: a number starts only where no digit stands
# before it and takes its digits whole, so a long digit run cannot backtrack (Python 3.11+).
VOLUME = re.compile(r"((?<![0-9])[0-9]++(?:\.[0-9]++)?|\.[0-9]++)\s*+(l|liter|litre|ml|cl)(?![a-zäöüß0-9_])")

def litres(quantity):
    q = (quantity or "").lower().replace(",", ".")
    m = VOLUME.search(q)
    if not m:
        return None
    value, unit = float(m.group(1)), m.group(2)
    if unit == "ml":
        value /= 1000.0
    elif unit == "cl":
        value /= 100.0
    return value

# What the source SAYS, as opposed to what we infer from shape and material. For 1325 German
# drinks, labels_tags / packaging_text / packaging_recycling_tags spell the answer out in
# German. A stated fact beats a derived one, so these override the shape rules below — and
# they beat a model answer too: measured 22.09.2026, they contradicted the model in 18 cases,
# every one of them among those the model itself had flagged as uncertain.
# "Pfandflasche" is NOT in here. It only says the bottle carries a deposit — single-use PET
# says it too ("1 PET-Pfandflasche. Rückgabe." on a juice and a milk drink). Found
# 22.09.2026: it turned those into 0.15 reusable bottles, in the list and in the controls.
# Keep a veto separate from missing data so shape rules cannot undo it (C-019).
EXCLUDED, CONFLICT = "excluded", "conflict"
SAYS_REUSABLE = re.compile(r"mehrweg|re-?usable|wiederverwendbar", re.I)
# Found 22.09.2026: a swing-top beer said "Bügelverschluss" in its packaging, not in its name,
# and went out at 0.08 instead of 0.15. "flip-top" is Open Food Facts' own shape for it.
SAYS_SWING_TOP = re.compile(r"b[uü]gel|swing.?top|flip.?top", re.I)
PACKAGING_FIELDS = ("labels_tags", "packaging_text", "packaging_recycling_tags", "packaging",
                    "packaging_tags", "packagings")
SAYS_SINGLE_USE = re.compile(
    r"einweg|single[-\s]*use|no[nt][-\s]*(?:returnable|re-?usable|refillable)|nicht[-\s]+(?:wiederverwendbar|mehrweg)", re.I)
# Soft-drink categories for the small-bottle case in stated_deposit (not beer, not water or juice).
SOFT_DRINK = re.compile(r"soda|lemonade|limonade|cola|iced-tea|eistee|tea-based|malt|malz|fassbrause|"
                        r"energy|ginger|tonic|bitter-lemon|mate", re.I)
SAYS_NO_DEPOSIT = re.compile(
    r"pfand[-\s]*frei|(?:kein|ohne)[-\s]+pfand|no[-\s]+deposit|deposit[-\s]*free", re.I)
# A stand-up pouch or a tube bag carries no deposit (§ 46 VerpackDG: "Folien-Standbodenbeutel",
# "Getränke-Polyethylen-Schlauchbeutel"), even when its data says "Einweg". Found 27.09.2026: a
# pouch labelled "Einweg-Trinkpäckchen" went out at 0.25. Same words as the app's maker hint
# (POUCH_WORDS in the private maker rule) plus the plain ones.
SAYS_POUCH = re.compile(r"trinkp[äa]c?k|trinkpa(ck|ket)|saftp[äa]c?k|trinkt[üu]te|standbodenbeutel|"
                        r"stand.?up.?pouch|schlauchbeutel|pouch", re.I)

# Nor does a drink carton, and a pot or a cup with a lid is neither bottle nor can. The export often
# names only their parts: the plastic spout and the aluminium in the wall made a carton pass for one
# of its maker's plastic bottles or for a can, a coffee cup with a foil lid too. Found 26.12.2026:
# an oat drink in a brick was counted at 0,25.
CARTON = re.compile(r"brick|tetra|elo.?pak|combibloc|pure.?pak", re.I)
CUP = re.compile(r"(?<![a-z])(?:pot|cup|becher)s?(?![a-z])", re.I)
PAPER = re.compile(r"paper|cardboard|karton|pappe", re.I)
BOTTLE_WORD = re.compile(r"bottle|flasche|(?<![a-z])pet(?![a-z])", re.I)
# Exempt in glass, whatever the glass: a "single-use" on it means no deposit.
EXEMPT_IN_GLASS = {"en:wines", "en:spirits", "en:liqueurs", "en:distilled-beverages", "en:hard-liquors",
                   "en:juices-and-nectars", "en:fruit-juices", "en:fruit-nectars"}
# "240 ml (12 x 20 ml)": deposit starts at 0.1 l for each piece, not for the pack.
PIECES = re.compile(r"(?<![0-9.])[0-9]+\s*[x×]\s*((?:[0-9]+(?:\.[0-9]+)?)\s*(?:ml|cl|l))(?![a-zäöüß0-9_])")

def is_carton_or_cup(product):
    shapes, materials = parts(product)
    words = " ".join(sorted(shapes | materials)) + " " + flatten(product.get("packaging_tags"))
    if shapes & BOTTLE_SHAPES or (shapes | materials) & GLASS:
        return False
    if shapes & CAN_SHAPES:     # a carton called a can: only where nothing in it is metal
        return bool(CARTON.search(words)) and not materials & CAN_MATERIALS
    return bool(CARTON.search(words) or CUP.search(words)
                or PAPER.search(words) and not BOTTLE_WORD.search(words))

def is_pack_of_minis(product):
    pieces = PIECES.search((product.get("quantity") or "").lower().replace(",", "."))
    volume = litres(pieces.group(1)) if pieces else None
    return volume is not None and volume < 0.1

def flatten(value):
    """labels_tags is a list, packaging_text a string, packaging sometimes nested."""
    if value is None:
        return ""
    if isinstance(value, str):
        return value
    if isinstance(value, list):
        return " ".join(flatten(v) for v in value)
    if isinstance(value, dict):
        return " ".join(flatten(v) for v in value.values())
    return str(value)

def stated_deposit(product, volume, categories, name=None):
    """
    An amount, EXCLUDED, CONFLICT or None when nothing is stated (C-019).
    "Mehrweg" alone does not give the amount, so the customary split still applies: a German
    glass beer bottle up to 0.5 l is 0.08, everything else reusable is 0.15.
    name replaces the record's own name in the swing-top check (a nameless record of a known drink).
    """
    text = " ".join(flatten(product.get(k)) for k in PACKAGING_FIELDS + ("product_name",))
    # Even noisy label text can veto a guess. Keep the stricter amount rule below (C-019).
    label = flatten(product.get("ingredients_text"))
    if SAYS_NO_DEPOSIT.search(text) or SAYS_POUCH.search(text) or SAYS_NO_DEPOSIT.search(label) \
            or is_carton_or_cup(product) or is_pack_of_minis(product):
        return EXCLUDED
    # Strip the whole negative phrase before looking for a positive statement (C-019).
    reusable = SAYS_REUSABLE.search(SAYS_SINGLE_USE.sub(" ", text))
    single = SAYS_SINGLE_USE.search(text)
    if reusable and (single or LABEL_SINGLE_USE_25.search(label)):
        return CONFLICT
    if not reusable and not single:
        return None
    if single:
        glass = is_glass_bottle(product) or NAMES_GLASS_BOTTLE.search(flatten(product.get("packaging_tags")))
        return EXCLUDED if glass and EXEMPT_IN_GLASS & set(categories or []) else 25
    # Found on 22.09.2026 by measuring a model against this very function: the stated path
    # skipped the swing-top check that the derived rules have, and shipped a swing-top beer
    # at 0.08. A stated "Mehrweg" settles THAT it is reusable, not for how much — a swing-top
    # bottle is 0.15, so those brands take the 0.15 branch instead of being dropped.
    if any(brand in (name or name_of(product)).lower() for brand in SWING_TOP) \
            or SAYS_SWING_TOP.search(text):
        return 15
    if is_beer(categories) and is_glass_bottle(product) and volume and volume <= 0.5:
        return 8
    # Reusable beer up to 0.5 l whose packaging entry names no glass: still the pooled 0.08 bottle.
    # Measured 28.09.2026 on stated-reusable beer without a glass entry: 18 of 20 are 0.08, and all
    # 20 went out at 0.15 before. Reusable beer in plastic does not occur there.
    if is_beer(categories) and volume and volume <= 0.5 and not (parts(product)[1] & PLASTIC):
        return 8
    # Reusable and above 1 l, but no glass named: measured 28.09.2026, 1 of 10 such products is really
    # 0.15 — most are single-use PET whose entry says "Mehrweg" by mistake. Not a statement to trust.
    if volume and volume > 1.0 and not is_glass_bottle(product):
        return EXCLUDED
    # Small reusable soft drinks (colas, lemonades, iced tea, malt drinks) without a glass entry: the
    # same pooled 0.08 / 0.15 split as the small glass bottles below. Measured 28.09.2026: 6 of 9 are 0.08.
    if volume and volume <= 0.33 and SOFT_DRINK.search(" ".join(categories)):
        return EXCLUDED
    # Small reusable glass says "Mehrweg" but not how much. Measured 22.09.2026 on bottles with
    # a known deposit: up to 0.33 l, 25 of 32 are 0.08 (colas, lemonades and Kölsch in the pooled
    # bottle), not 0.15. The maintainer decided the same day: do not guess these any more — leave
    # them to the app's question. Above 0.5 l, 36 of 36 are 0.15.
    if is_glass_bottle(product) and volume and volume <= 0.33:
        return EXCLUDED
    return 15

# The label text (ingredients_text, read off the photos by OCR) states the deposit on 69 German
# drinks that are not in the list otherwise. Only ONE reading is safe, measured 23.09.2026:
# "Einweg" together with the amount 0,25 printed next to it. "Mehrweg" alone is not — a 0.275 l
# lager says "Mehrwegflasche", the general rule would make it 0.15, and its deposit is 0.08.
# The maintainer decided the same day: take the 0.25 statements only.
LABEL_SINGLE_USE_25 = re.compile(r"einweg\w*.{0,30}?0[,.]25|0[,.]25.{0,30}?einweg", re.I | re.S)

def label_says_25(product):
    text = flatten(product.get("ingredients_text"))
    return bool(LABEL_SINGLE_USE_25.search(text)) and not SAYS_REUSABLE.search(text)

def parts(product):
    """(shapes, materials) from the structured packagings, with the flat tags as fallback."""
    shapes, materials = set(), set()
    for part in product.get("packagings") or []:
        if part.get("shape"): shapes.add(part["shape"])
        if part.get("material"): materials.add(part["material"])
    if not shapes and not materials:
        for tag in product.get("packaging_tags") or []:
            (shapes if tag in CAN_SHAPES or tag in BOTTLE_SHAPES else materials).add(tag)
    return shapes, materials

# A tag that names the glass bottle outright. Found 22.12.2026: a bottle whose only structured part
# was its aluminium cap went out as a 0.25 can.
NAMES_GLASS_BOTTLE = re.compile(r"flasche-glas|glas-?flasche|glass-bottle", re.I)

NOT_METAL = re.compile(r"plastic|poly|(?<![a-z])(?:hdpe|ldpe|pet|pp|ps|pe)(?![a-z])|paper|cardboard|brick|tetra|composite", re.I)

def is_can(product):
    shapes, materials = parts(product)
    if shapes & CAN_SHAPES:
        return True
    # A can without a shape entry: metal in food contact and no bottle anywhere.
    if shapes & BOTTLE_SHAPES or shapes & GLASS:
        return False
    # Glass plus metal and no shape is a bottle with its crown cap, not a can. Measured 28.09.2026:
    # 4 beers of 0.33-0.5 l went out at 0.25 this way; all four are pooled 0.08 bottles.
    if materials & GLASS or NAMES_GLASS_BOTTLE.search(flatten(product.get("packaging_tags"))):
        return False
    # Metal beside plastic or paper is the lid of a cup or the wall of a carton (26.12.2026: 13 of them
    # were listed at 0.25). Real cans name nothing but metal.
    if NOT_METAL.search(" ".join(materials)):
        return False
    for part in product.get("packagings") or []:
        if part.get("material") in CAN_MATERIALS and part.get("food_contact"):
            return True
    return not shapes and bool(materials & CAN_MATERIALS)

def is_large_plastic_bottle(product, volume):
    """A plastic bottle above 1.0 l: single-use in 148 of 149 stated cases (see PLASTIC)."""
    if not volume or volume <= 1.0:
        return False
    shapes, materials = parts(product)
    everything = shapes | materials
    if not (materials & PLASTIC) or (materials & GLASS) or (everything & CARTONS):
        return False
    return not (shapes - CLOSURES) or bool(shapes & BOTTLE_SHAPES)

def is_beer(categories):
    return bool(BEER_CATEGORIES & set(categories or []))

def is_glass_bottle(product):
    shapes, materials = parts(product)
    shapes = shapes - CLOSURES
    if shapes & CAN_SHAPES:
        return False
    return bool(materials & GLASS) and (not shapes or bool(shapes & BOTTLE_SHAPES))

ENTITY = re.compile(r"&(quot|apos|amp|lt|gt|nbsp|#[0-9]{1,6});")
SIGNS = {"quot": '"', "apos": "'", "amp": "&", "lt": "<", "gt": ">", "nbsp": " "}

def plain(text):
    """
    Open Food Facts keeps some signs as in a web page: a quotation mark as "&quot;". Here they are
    the signs again, each once ("&amp;quot;" is "&quot;"). As plain() in ProductName.java.
    """
    def sign(match):
        word = match.group(1)
        if not word.startswith("#"):
            return SIGNS[word]
        number = int(word[1:])
        return " " if number < 32 or 0xD800 <= number <= 0xDFFF else chr(number)
    return ENTITY.sub(sign, text)

def text_of(field):
    """The Parquet export carries names as a list of {lang, text}; the CSV export as plain text."""
    return plain(raw_text_of(field))

def raw_text_of(field):
    if isinstance(field, str):
        return field.strip()
    if isinstance(field, list):
        by_lang = {}
        for entry in field:
            if isinstance(entry, dict) and entry.get("text"):
                by_lang[entry.get("lang") or ""] = entry["text"].strip()
        for lang in ("main", "de", "en"):
            if by_lang.get(lang):
                return by_lang[lang]
        return next(iter(by_lang.values()), "")
    return ""

def name_of(product):
    brand = text_of(product.get("brands")).split(",")[0].strip()
    name = text_of(product.get("product_name"))
    if brand and brand.lower() not in name.lower():
        name = (brand + " " + name).strip()
    name = re.sub(r"\s+", " ", name)
    return name[:46]

def pattern_key(code, product, volume):
    """Maker, material and size: the first 7 digits of a 13-digit code name the company."""
    if not code or len(code) != 13 or not volume:
        return None
    shapes, materials = parts(product)
    material = "glass" if materials & GLASS else "plastic" if materials & PLASTIC else None
    return (code[:7], material, round(volume, 2)) if material else None

def raw_lines(path, expected):
    """Check the very bytes consumed on each pass, even across a concurrent harvest (C-036)."""
    digest = hashlib.sha256()
    with open(path, "rb") as source:
        for line in source:
            digest.update(line)
            yield line.decode("utf-8")
    if expected is not None and digest.hexdigest() != expected:
        sys.exit("Harvest mismatch. Run tools/seed-from-parquet.sh again.")


def learn_patterns(expected=None, blocked=None, known_before=None):
    """
    What each maker states for a material and size. Used only where at least PATTERN_MIN of
    its products agree and none disagrees. Measured 22.09.2026 by leaving each stated product
    out and predicting it from the others: 249 of 254 right (98.0 %); it reaches 242 of the
    products the other rules leave open. The maintainer decided the same day to use it.
    known_before gives a nameless record its earlier name, as in main(), so both passes agree.
    """
    seen, amounts = {}, {}
    if blocked is None:
        blocked = set()
    for line in raw_lines(RAW, expected):
        try:
            p = json.loads(line)
        except Exception:
            continue
        volume = litres(p.get("quantity"))
        cats = p.get("categories_tags") or []
        code = norm_code(p.get("code"))
        name = name_of(p) or (known_before or {}).get(code, (None, ""))[1]
        stated = stated_deposit(p, volume, cats, name)
        if code and stated in (EXCLUDED, CONFLICT):
            # A missing volume on a second record must not hide a veto (C-019).
            blocked.add(code)
            continue
        if volume is None or not (0.1 <= volume <= 3.0) or any(c in cats for c in EXCLUDE_CATEGORIES):
            continue
        if not code or stated is None:
            continue
        # A second record must neither undo a veto nor count as another product (C-019, C-020).
        if amounts.setdefault(code, stated) != stated:
            blocked.add(code)
            continue
        key = pattern_key(code, p, volume)
        if key:
            seen.setdefault(key, set()).add(code)
    patterns = {}
    for key, codes in seen.items():
        codes -= blocked
        votes = {amounts[c] for c in codes}
        if len(votes) == 1 and len(codes) >= PATTERN_MIN:
            patterns[key] = votes.pop()
    return patterns

PATTERN_MIN = 3

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ODBL_HEAD = (
    "# barcodes and product names: (c) Open Food Facts contributors, Open Database License (ODbL) 1.0, "
    "https://opendatacommons.org/licenses/odbl/1-0/",
    "# this list as a whole is made available under the ODbL 1.0, separately from the app's GPL-3.0 code",
)

def hand_files():
    """data/geprueft.tsv, then any further data/geprueft-*.tsv: a later file wins over an earlier one."""
    main_file = os.path.join(ROOT, "data", "geprueft.tsv")
    return sorted(glob.glob(os.path.join(ROOT, "data", "geprueft*.tsv")), key=lambda p: (p != main_file, p))

def hand_entries():
    """{code: (cents as written, name or "")}, the last line for a code deciding, amount or "?"."""
    entries = {}
    for path in hand_files():
        with open(path, encoding="utf-8") as source:
            for line in source:
                parts = line.rstrip("\n").split("\t")
                if line.startswith("#") or len(parts) < 2:
                    continue
                if parts[1].strip() == "?" or (len(parts) >= 3 and re.fullmatch(r"-?\d+", parts[1].strip())):
                    entries[parts[0].strip()] = (parts[1].strip(), parts[2] if len(parts) >= 3 else "")
    return entries


def hand_rows():
    """{code: (cents, name)} from the hand-checked files (code<TAB>cents<TAB>name<TAB>evidence)."""
    return {code: (int(cents), name) for code, (cents, name) in hand_entries().items() if cents != "?"}

def hand_asks(names=None):
    """Codes a hand-checked file marks "?" (cents column): the maintainer decided the app asks for
    these, whatever a rule says. Kept apart from hand_rows(), which holds amounts only."""
    asks = {code: name for code, (cents, name) in hand_entries().items() if cents == "?"}
    if names is not None:
        names.update({code: name for code, name in asks.items() if name})
    return set(asks)

def earlier_rows():
    """{code: (cents, name)} of an earlier shipped list that the export has lost since
    (data/off-earlier.tsv, see its head). Open Food Facts drops a country or a category now and
    then; the bottle and its deposit stay the same."""
    path = os.path.join(ROOT, "data", "off-earlier.tsv")
    rows = {}
    if os.path.exists(path):
        with open(path, encoding="utf-8") as source:
            for line in source:
                if not line.startswith("#") and line.strip():
                    code, cents, name = line.rstrip("\n").split("\t")
                    rows[code] = (int(cents), name)
    return rows

def dairy_jars(expected=None, refused=None):
    """{code: (15, name)} for every dairy jar Open Food Facts marks as reusable glass — the rule the
    app applies to a single barcode (DairyJarCheck), here over the whole export. In the list they
    also give unknown jars of the same maker their 0.15 as a hint (private maker rule, same as the app's MakerHint).
    Measured 27.09.2026: 102 jars in the German export.
    Codes with a veto are added to refused."""
    out, vetoed = {}, set() if refused is None else refused
    for line in raw_lines(DAIRY_RAW, expected):
        r = json.loads(line)
        packaging = [x for x in (r.get("mats") or []) + (r.get("shapes") or []) + (r.get("recs") or [])
                     + (r.get("packaging_tags") or []) if x]
        names = [n for n in (r.get("names") or []) if n]
        # A second path through the dairy harvest must respect the same veto (C-019).
        stated = flatten([packaging, names, r.get("labels_tags"), r.get("product_name")])
        if SAYS_NO_DEPOSIT.search(stated) or SAYS_SINGLE_USE.search(stated):
            vetoed.add(norm_code(r.get("code")))
            continue
        if not dairy_jar_rule.is_deposit_jar(names[0] if names else "", r.get("categories_tags") or [],
                                             packaging, r.get("labels_tags") or []):
            continue
        code, name = norm_code(r.get("code")), name_of(r)
        if code and name:
            out[code] = (15, name)
    # A veto also holds against another record of the same code.
    return {code: jar for code, jar in out.items() if code not in vetoed}

def main():
    if not os.path.exists(RAW):
        sys.exit(f"keine Rohdaten unter {RAW} — erst tools/seed-from-parquet.sh laufen lassen")
    if not os.path.exists(DAIRY_RAW):
        sys.exit(f"keine Milchprodukte unter {DAIRY_RAW} — erst tools/seed-from-parquet.sh laufen lassen")
    # The producer publishes the pair of hashes last (C-036).
    try:
        with open(RAW + ".sha256", encoding="ascii") as stamp:
            drinks_digest, dairy_digest = stamp.read().split()
    except (OSError, ValueError):
        sys.exit("Missing or invalid harvest stamp. Run tools/seed-from-parquet.sh first.")
    blocked = set()
    known_before = earlier_rows()
    patterns = learn_patterns(drinks_digest, blocked, known_before)
    sources = {}  # The final rule must follow every override (C-035).

    refused = set()  # today's data speaks against a deposit: no earlier entry may bring it back
    rows, stats = {}, {"gelesen": 0, "dose": 0, "bierglas": 0, "uebersprungen": 0}
    reasons = {}
    for line in raw_lines(RAW, drinks_digest):
        try:
            p = json.loads(line)
        except Exception:
            continue
        stats["gelesen"] += 1
        code = norm_code(p.get("code"))
        cats = p.get("categories_tags") or []
        volume = litres(p.get("quantity"))
        name = name_of(p) or known_before.get(code, (None, ""))[1]

        def skip(reason):
            stats["uebersprungen"] += 1
            reasons[reason] = reasons.get(reason, 0) + 1

        if not code:
            skip("Barcode unbrauchbar"); continue
        if not name:
            skip("kein Name"); continue
        if any(c in cats for c in EXCLUDE_CATEGORIES):
            refused.add(code)
            skip("kein Getränk oder pfandfrei (Wein, Spirituose, Kochzutat)"); continue
        if volume is None or not (0.1 <= volume <= 3.0):
            skip("Füllmenge fehlt oder außerhalb 0,1–3 l"); continue

        stated = stated_deposit(p, volume, cats, name)
        if code in blocked or stated in (EXCLUDED, CONFLICT):
            skip("Excluded or conflicting statement"); continue
        if stated is not None:
            sources[code] = "statement"
            rows[code] = (stated, name)
            stats["laut Angabe"] = stats.get("laut Angabe", 0) + 1
        elif label_says_25(p):
            sources[code] = "label"
            rows[code] = (25, name)
            stats["laut Etikett"] = stats.get("laut Etikett", 0) + 1
        elif is_can(p):
            sources[code] = "can"
            rows[code] = (25, name); stats["dose"] += 1
        elif is_beer(cats) and is_glass_bottle(p):
            if not code.startswith(("40", "41", "42", "43", "44")):
                skip("Bier im Glas, aber keine deutsche Artikelnummer"); continue
            if any(s in name.lower() for s in SWING_TOP):
                skip("Bügelflasche — 0,15 statt 0,08, nicht sicher genug"); continue
            if volume > 0.75:
                skip("Bierflasche größer als 0,75 l — Pfand uneinheitlich"); continue
            sources[code] = "beer-glass"
            # The same swing-top evidence as in stated_deposit: the closure the data names.
            swing = SAYS_SWING_TOP.search(flatten([p.get(k) for k in PACKAGING_FIELDS]))
            rows[code] = (15 if swing else 8, name); stats["bierglas"] += 1
        elif is_large_plastic_bottle(p, volume):
            sources[code] = "large-plastic"
            rows[code] = (25, name); stats["pet_gross"] = stats.get("pet_gross", 0) + 1
        elif pattern_key(code, p, volume) in patterns:
            sources[code] = "maker"
            rows[code] = (patterns[pattern_key(code, p, volume)], name)
            stats["muster"] = stats.get("muster", 0) + 1
        else:
            skip("Verpackung nicht eindeutig (PET, Glas ohne Bier, unbekannt)")

    jars = {c: v for c, v in dairy_jars(dairy_digest, refused).items() if c not in rows and c not in blocked}
    sources.update(dict.fromkeys(jars, "dairy"))
    rows.update(jars)

    # Only where the current export settles nothing and objects to nothing.
    earlier = {c: v for c, v in known_before.items() if c not in rows and c not in blocked | refused}
    sources.update(dict.fromkeys(earlier, "earlier"))
    rows.update(earlier)

    # The hand-checked entries go in last and win. They are the only ones a person looked at
    # one by one, so neither a rule nor a model answer may quietly replace them.
    hand = hand_rows()
    rows.update(hand)
    sources.update(dict.fromkeys(hand, "manual"))
    von_hand = len(hand)

    # Syrups carry no deposit (see tools/syrup_rule.py). The rule "plastic bottle over 1.0 l =
    # 0.25" put a 1.5 l elderflower syrup in (25.09.2026). Hand-checked entries stay.
    sirup = [c for c, (cents, name) in rows.items() if c not in hand and syrup_rule.is_syrup(name, [])]
    for code in sirup:
        # Only report the number of exclusions, never names or barcodes (C-017, C-019).
        del rows[code]

    # Key by code so applying the same override again cannot duplicate a row (C-034).
    ask_names = {}
    for code in hand_asks(ask_names):
        rows[code] = ("?", ask_names.get(code) or rows.get(code, (None, ""))[1])
        sources[code] = "ask"

    # A fourth column would become part of the product name. In data/, not in res/raw: Android
    # packs everything there into the app (C-035).
    source_path = os.path.join(ROOT, "data", "deposits_src.tsv")
    # Both are complete before either replaces the old one: a failed run must not leave an empty list.
    with open(OUT + ".tmp", "w", encoding="utf-8") as f, open(source_path + ".tmp", "w", encoding="utf-8") as src:
        src.write("# code<TAB>rule\n")
        for line in ODBL_HEAD:
            src.write(line + "\n")
        f.write("# Pfand Counter — shipped deposit list, built by tools/seed-build.py\n")
        f.write("# code<TAB>cents<TAB>name   |  ? = always ask, see data/deposits_src.tsv for the rules\n")
        f.write("# 15 on dairy products: Open Food Facts states dairy, glass and reusable (tools/dairy_jar_rule.py)\n")
        # ODbL 4.4a/4.6: a public derived database stays under ODbL and names its source.
        for line in ODBL_HEAD:
            f.write(line + "\n")
        for code in sorted(rows):
            cents, name = rows[code]
            f.write(f"{code}\t{cents}\t{name}\n")
            src.write(f"{code}\t{sources[code]}\n")
    os.replace(source_path + ".tmp", source_path)
    os.replace(OUT + ".tmp", OUT)

    print(f"Rohsätze gelesen:      {stats['gelesen']}")
    print(f"laut Quellenangabe:    {stats.get('laut Angabe', 0)}")
    print(f"laut Etikett (0,25):   {stats.get('laut Etikett', 0)}")
    print(f"Dosen  -> 0,25 EUR:    {stats['dose']}")
    print(f"Bierglas -> 0,08 EUR:  {stats['bierglas']}")
    print(f"PET über 1 l -> 0,25:  {stats.get('pet_gross', 0)}")
    print(f"Herstellermuster:      {stats.get('muster', 0)}  (aus {len(patterns)} einstimmigen Mustern)")
    print(f"Pfandgläser (Milch):   {len(jars)}")
    print(f"aus früherer Liste:    {len(earlier)}")
    print(f"von Hand geprüft:      {von_hand}")
    print(f"Sirup entfernt:        {len(sirup)}")
    print(f"übersprungen:          {stats['uebersprungen']}")
    for reason, n in sorted(reasons.items(), key=lambda kv: -kv[1]):
        print(f"   {n:6d}  {reason}")
    print(f"geschrieben: {OUT} ({os.path.getsize(OUT)} Bytes, {len(rows)} Einträge)")

if __name__ == "__main__":
    main()
