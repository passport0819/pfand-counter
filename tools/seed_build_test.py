"""Offline regression tests for the list builder. Run with python3 tools/seed_build_test.py."""
import contextlib
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest


def code(n):
    body = f"410000007{n:03}"
    check = -sum(int(d) * (1 if i % 2 == 0 else 3) for i, d in enumerate(body)) % 10
    return body + str(check)


def drink(n, label="", pack="en:can"):
    return {"code": code(n), "product_name": "Drink", "quantity": "0.5 l",
            "categories_tags": ["en:beverages"], "labels_tags": [label],
            "packaging_tags": [pack]}


def table(path, width):
    rows = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) != width or parts[0] in rows:
            raise AssertionError(line)
        rows[parts[0]] = parts[1:]
    return rows


class SeedBuildTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        root = Path(work.name)
        spec = importlib.util.spec_from_file_location("seed", Path(__file__).with_name("seed-build.py"))
        seed = self.seed = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(seed)
        self.drinks = root / "drinks.jsonl"
        self.dairy = root / "dairy.jsonl"
        self.stamp = root / "drinks.jsonl.sha256"
        self.output = root / "deposits.tsv"
        self.source = root / "data" / "deposits_src.tsv"
        (root / "data").mkdir()
        self.hand = root / "data" / "geprueft.tsv"
        seed.ROOT, seed.OUT = str(root), str(self.output)
        seed.RAW, seed.DAIRY_RAW = str(self.drinks), str(self.dairy)

    def inputs(self, records, dairy=()):
        with self.stamp.open("w", encoding="ascii") as stamp:
            for path, data in [(self.drinks, records), (self.dairy, dairy)]:
                path.write_text("".join(json.dumps(p) + "\n" for p in data), encoding="utf-8")
                stamp.write(hashlib.sha256(path.read_bytes()).hexdigest() + "\n")

    def build(self):
        with contextlib.redirect_stdout(io.StringIO()):
            self.seed.main()
        rows = table(self.output, 3)
        sources = table(self.source, 2)
        self.assertEqual(rows.keys(), sources.keys())
        return rows, sources

    def test_signs_of_a_web_page(self):
        """The same cases as in ProductNameTest: "&quot;" is a quotation mark, before the cut."""
        plain = self.seed.plain
        self.assertEqual(plain("Lemonade &quot;Lemon&#34; &amp; Lime&#039;s"), 'Lemonade "Lemon" & Lime\'s')
        self.assertEqual(plain("A &amp;quot; B"), "A &quot; B")
        self.assertEqual(plain("Rock&Rye, R&D; &unknown; &#55357; &#7;"), "Rock&Rye, R&D; &unknown;    ")
        name = self.seed.name_of({"brands": "Brand", "product_name": "Green tea &quot;Blueberry and lavender&quot;"})
        self.assertEqual(name, 'Brand Green tea "Blueberry and lavender"')

    def test_veto_and_negation(self):
        # A veto must survive every fallback, even a second record for the same code (C-019).
        seed = self.seed
        for label, decision in [("pfandfrei", seed.EXCLUDED), ("Mehrweg Einweg", seed.CONFLICT), ("", None)]:
            self.assertEqual(decision, seed.stated_deposit(drink(1, label), 0.5, ["en:beverages"]))
        self.inputs([drink(1, "pfandfrei"), drink(2, "ohne Pfand"), drink(3, "Mehrweg Einweg"),
                     drink(4, "non-reusable", "en:plastic"), drink(5, "nicht wiederverwendbar", "en:plastic"),
                     drink(6, "kein Pfand"), drink(1), drink(7),
                     drink(15, "not reusable", "en:plastic"),
                     drink(14), dict(drink(14, "kein Pfand"), quantity=""), drink(8, "Mehrweg non-reusable"),
                     dict(drink(9, "pfandfrei"), ingredients_text="Einweg 0,25"),
                     dict(drink(10, "Mehrweg", "en:plastic"), quantity="1.5 l"),
                     dict(drink(11), ingredients_text="kein Pfand"),
                     dict(drink(12), packagings=[{"recycling": "pfandfrei", "shape": "en:can"}])],
                    [dict(drink(1, "Mehrweg", "en:glass"), categories_tags=["en:dairy"]),
                     dict(drink(16, "Mehrweg", "en:glass"), categories_tags=["en:dairy"]),
                     dict(drink(16, "pfandfrei", "en:glass"), categories_tags=["en:dairy"]),
                     dict(drink(13, "nicht wiederverwendbar Pfand", "en:glass"), categories_tags=["en:dairy"])])
        rows, sources = self.build()
        self.assertEqual({code(n): ["25", "Drink"] for n in (4, 5, 7, 15)}, rows)
        self.assertEqual(["statement"], sources[code(4)])
        self.assertEqual(["statement"], sources[code(5)])
        self.assertEqual(["can"], sources[code(7)])

    def test_cartons_cups_and_minis(self):
        # Records as in the export (26.12.2026): what is neither bottle nor can gets no amount, not
        # even from the maker's plastic bottles beside it.
        def of(n, *parts, tags=(), label="", quantity="1 l", categories=("en:beverages",)):
            return dict(drink(n, label), quantity=quantity, categories_tags=list(categories), packaging_tags=list(tags),
                        packagings=[dict(zip(("shape", "material"), p.split("/"), strict=True)) for p in parts])
        bottles = [of(n, "en:bottle/en:pet-1-polyethylene-terephthalate", label="Einweg") for n in (1, 2, 3)]
        juice = ("en:beverages", "en:juices-and-nectars")
        self.inputs(bottles + [
            of(4, "en:brick/en:tetra-pak", "en:lid/en:plastic"),
            of(5, "en:lid/en:plastic", "en:unknown/xx:elopak"),
            of(6, "/en:plastic", "/en:paper", "/en:aluminium"),
            of(7, "/en:sig", "/en:plastic", tags=["en:plastic", "de:sig-combibloc"], quantity="1.5 l"),
            of(8, "en:pot/en:plastic", "en:lid/en:aluminium", tags=["en:plastic", "en:pot"], quantity="0.5 l"),
            of(18, "en:drink-can/en:tetra-prisma-aseptic", tags=["en:tetra-pak"], quantity="330 ml"),
            dict(of(19, tags=["fr:einwegglasflasche"], categories=juice), packaging="Einwegglasflasche"),
            of(9, "/en:pp-5-polypropylene", "/en:aluminium", quantity="250 ml"),
            of(10, "en:bottle/en:glass", tags=["de:einweg-flasche"], categories=juice),
            of(11, "en:can/en:metal", "en:bottle/en:brown-glass", quantity="240 ml (12 x 20 ml)"),
            of(12, "en:brick/en:tetra-pak", label="Einweg"),
            # and what still is one:
            of(13, "en:bottle/en:plastic", "en:label/en:paper"),
            of(14, "/en:metal", "/en:aluminium", "/en:recyclable-metals", quantity="330 ml"),
            of(15, "en:drink-can/en:aluminium", "en:sleeve/en:cardboard", quantity="330 ml", categories=juice),
            of(16, "en:bottle/en:plastic", label="Einweg", categories=juice),
            of(17, "en:can/en:aluminium", quantity="6 x 330 ml"),
            of(20, "/en:pet-1-polyethylene-terephthalate", "/en:paper", label="Einweg")])
        rows, sources = self.build()
        self.assertEqual({code(n): ["25", "Drink"] for n in (1, 2, 3, 13, 14, 15, 16, 17, 20)}, rows)
        self.assertEqual(["maker"], sources[code(13)])

    def test_distinct_codes(self):
        # Duplicate rows and spelling variants must not manufacture a quorum (C-020).
        one = drink(1, "Mehrweg", "en:glass")
        other = drink(4, "", "en:glass")
        self.inputs([one, one, dict(one, code=" " + code(1)), other])
        self.assertNotIn(code(4), self.build()[0])
        # UPC-A and its zero-padded EAN form share a single vote.
        padded = "0100000070017"
        self.assertEqual(padded, self.seed.norm_code(padded[1:]))
        same_maker = [next(b + d for d in "0123456789" if self.seed.gtin_ok(b + d))
                      for b in ("010000007002", "010000007003")]
        votes = [dict(one, code=c) for c in (padded, padded[1:], same_maker[0])]
        self.inputs(votes)
        self.assertEqual({}, self.seed.learn_patterns())
        self.inputs(votes + [dict(one, code=same_maker[1])])
        self.assertEqual(1, len(self.seed.learn_patterns()))
        records = [drink(n, "Mehrweg", "en:glass") for n in (1, 2, 3)] + [other]
        self.inputs(records)
        rows, sources = self.build()
        self.assertEqual(["15", "Drink"], rows[code(4)])
        self.assertEqual(["maker"], sources[code(4)])
        self.inputs(records + [drink(3, "Einweg", "en:glass")])
        self.assertNotIn(code(4), self.build()[0])

    def test_priority_and_sources(self):
        # A second application of ? must leave exactly one row. The reason follows it (C-034, C-035).
        self.hand.write_text(f"{code(1)}\t?\tAsk\n{code(1)}\t8\tChecked\n{code(1)}\t?\tAsk\n"
                             f"{code(2)}\t15\tChecked\n{code(3)}\t?\n", encoding="utf-8")
        self.inputs([drink(1), drink(2), drink(4),
                     dict(drink(5, "", "en:plastic"), ingredients_text="Einweg 0,25"),
                     dict(drink(6, "", "en:plastic"), quantity="1.5 l"),
                     dict(drink(7, "", "en:glass"), categories_tags=["en:beers"])],
                    [dict(drink(8, "Mehrweg", "en:glass"), categories_tags=["en:dairy"])])
        rows, sources = self.build()
        self.assertEqual(["?", "Ask"], rows[code(1)])
        self.assertEqual(["15", "Checked"], rows[code(2)])
        self.assertEqual(["?", ""], rows[code(3)])
        rules = ["ask", "manual", "ask", "can", "label", "large-plastic", "beer-glass", "dairy"]
        self.assertEqual({code(i): [r] for i, r in enumerate(rules, 1)}, sources)
        self.assertEqual((rows, sources), self.build())

    def test_earlier_entries(self):
        # Entries of an earlier list stay when the export lost them, but never against today's data.
        earlier = self.hand.with_name("off-earlier.tsv")
        earlier.write_text("# head\n" + "".join(f"{code(n)}\t15\tEarlier\n" for n in (*range(1, 9), 10, 11))
                           + f"{code(9)}\t25\tElderflower syrup\n{code(12)}\t15\tBügel beer\n", encoding="utf-8")
        self.hand.write_text(f"{code(2)}\t8\tChecked\n{code(3)}\t?\tAsk\n", encoding="utf-8")
        self.inputs([drink(4), drink(5, "pfandfrei"), dict(drink(6), categories_tags=["en:wines"]),
                     dict(drink(7), quantity="250 g"),
                     # No name today: the earlier name serves, but today's category and statement decide.
                     dict(drink(10), product_name="", categories_tags=["en:wines"]),
                     dict(drink(11, "Einweg", "en:plastic"), product_name=""),
                     # The earlier name also tells the swing-top bottle (0.15) from the pooled one (0.08).
                     dict(drink(12, "Mehrweg", "en:glass"), product_name="", categories_tags=["en:beers"])],
                    [dict(drink(8, "pfandfrei", "en:glass"), categories_tags=["en:dairy"])])
        rows, sources = self.build()
        self.assertEqual({code(1): ["15", "Earlier"], code(2): ["8", "Checked"], code(3): ["?", "Ask"],
                          code(4): ["25", "Drink"], code(7): ["15", "Earlier"],
                          code(11): ["25", "Earlier"], code(12): ["15", "Bügel beer"]}, rows)
        self.assertEqual([["earlier"], ["manual"], ["ask"], ["can"], ["earlier"]],
                         [sources[code(n)] for n in (1, 2, 3, 4, 7)])
        # The amount comes from today's statement, not from the earlier entry kept as a fallback.
        self.assertEqual(["statement"], sources[code(12)])

    def test_earlier_name_in_patterns(self):
        # Nameless swing-top beers must teach the maker's pattern the same 0.15 they get themselves.
        earlier = self.hand.with_name("off-earlier.tsv")
        earlier.write_text("".join(f"{code(n)}\t15\tBügel beer\n" for n in (1, 2, 3)), encoding="utf-8")
        self.inputs([dict(drink(n, "Mehrweg", "en:glass"), product_name="", categories_tags=["en:beers"])
                     for n in (1, 2, 3)] + [drink(4, pack="en:glass")])
        rows, sources = self.build()
        self.assertEqual(["maker"], sources[code(4)])
        self.assertEqual({code(n): "15" for n in (1, 2, 3, 4)}, {c: r[0] for c, r in rows.items()})

    def test_swing_top_from_packaging(self):
        # The closure the data names counts like the word in the name: 0.15, not the pooled 0.08.
        beer = dict(drink(1, "", "en:glass"), categories_tags=["en:beers"])
        self.inputs([dict(beer, packaging="Glas, Bügelverschluss"),
                     dict(beer, code=code(2), packagings=[{"shape": "en:flip-top"},
                                                          {"material": "en:glass"}]),
                     dict(beer, code=code(3)),
                     dict(beer, code=code(4), labels_tags=["de:mehrweg"],
                          packagings=[{"shape": "en:flip-top"}])])
        rows, _ = self.build()
        self.assertEqual({code(1): "15", code(2): "15", code(3): "8", code(4): "15"},
                         {c: r[0] for c, r in rows.items()})

    def test_aluminium_cap_is_no_can(self):
        cap = [{"material": "en:aluminium"}]
        self.inputs([dict(drink(1, pack="de:1-flasche-glas-zum-wiederverwenden"), packagings=cap),
                     dict(drink(2, pack="de:glasflasche"), packagings=cap),
                     dict(drink(3, pack="de:dose"), packagings=cap)])
        self.assertEqual({code(3)}, set(self.build()[0]))

    def test_further_hand_file_wins(self):
        # A local extra file decides over the main one, amount or "?", in both directions.
        self.hand.write_text(f"{code(1)}\t?\tA\tx\n{code(2)}\t15\tB\tx\n{code(3)}\t?\tC\tx\n", encoding="utf-8")
        (self.hand.parent / "geprueft-extra.tsv").write_text(
            f"{code(1)}\t15\tA\tx\n{code(2)}\t?\tB\tx\n", encoding="utf-8")
        self.inputs([drink(4)])
        rows, _ = self.build()
        self.assertEqual({code(1): "15", code(2): "?", code(3): "?", code(4): "25"},
                         {c: r[0] for c, r in rows.items()})

    def test_paired_inputs(self):
        # A changed or incomplete harvest must leave the previous list untouched (C-036).
        self.inputs([drink(1)])
        self.build()
        before = self.output.read_bytes(), self.source.read_bytes()
        for path in (self.drinks, self.dairy, self.stamp):
            self.inputs([drink(2)])
            path.write_text("" if path == self.stamp else "{}\n", encoding="utf-8")
            with self.assertRaises(SystemExit):
                self.build()
            self.assertEqual(before, (self.output.read_bytes(), self.source.read_bytes()))
        # So must an output that cannot be written.
        self.inputs([drink(2)])
        blocked = self.source.with_name(self.source.name + ".tmp")
        blocked.mkdir()
        with self.assertRaises(OSError):
            self.build()
        self.assertEqual(before, (self.output.read_bytes(), self.source.read_bytes()))


if __name__ == "__main__":
    unittest.main()
