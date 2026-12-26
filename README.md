# Pfand Counter

An Android app that counts German bottle and can deposits (*Pfand*) while you scan your empties.

A barcode does not carry its deposit. Single-use containers are identified by the DPG label, not
by the number. So the app ships a list of barcodes with known deposits, looks up unknown ones
in open product databases, and remembers every answer you give it.

Requires Android 8 or newer. On Android 14 and later the app takes its colours from the
wallpaper; older versions show the app's own green.

## Features

- Scan barcodes with the camera, or type one in ("Type code") when the label cannot be read; the
  check digit is checked. The running total is shown with a breakdown by deposit amount.
- A shipped list of barcodes with known deposits; its header names the sources.
- For an unknown barcode, the app looks up the product on Open Food Facts, then on Open Beauty
  Facts and Open Products Facts. Things that are clearly not drinks (sweets, shampoo, batteries)
  are not counted, and neither are syrups. Yogurt or cream in a glass that Open Food Facts marks
  as reusable ("Mehrweg", "Pfand") gets €0.15 suggested; plastic cups and single-use jars do not.
- For drinks it cannot decide, a short guide asks you about the container and learns your
  answer for that barcode.
- QR codes without a product number and other non-product codes are ignored; a GS1 QR or Data
  Matrix code that carries one counts like the barcode.
- If a barcode is unknown but at least three barcodes of the same maker in the list share one
  deposit (two for yogurt, cream or milk in glass), that amount is suggested (never counted until
  you tap it). Cartons, pouches, syrups, and wine or spirits in glass get no such suggestion.
- Crates: the crate deposit, full crates with their bottles in one tap, and your own crate sizes.
- A statistics page; the app itself sends it to no server.
- An optional return history (Settings, "Keep a history", off by default): date, total, items and crates of every reset list, on the phone only; Statistics › Return history deletes it and saves it as CSV or PDF.
- With TalkBack on, every scan is announced (product, deposit, new total), and the barcode digits
  are left out of the dialogs. Counted, no deposit and unknown vibrate differently; sounds are off
  unless switched on in Settings.
- "Supermarket nearby" opens the phone's map app with a search; the app itself needs no location
  permission.
- Every row says where its amount came from: learned from you, the shipped list, by hand or the
  crate window.
- Product names are kept on the phone, so a known barcode shows its name at once, also offline;
  Settings › Saved names lists them to search, rename or delete.
- "Only on this phone" in Settings: no product lookup on the internet at all; counting, learned
  barcodes and the shipped list work as before.
- Long-press +0,08€, +0,15€ or +0,25€ to add several bottles of that deposit at once (+2, +4, +6, +10 or
  a number from 1 to 99); "Undo last" takes them back together.
- The crate window lists the crates you pinned (star) and the one used last at the top; the empty
  crate is one tap, for a crate of mixed bottles you then scan one by one.
- With sounds on, each deposit has its own tone: 8, 15 and 25 cents, and a plain beep for crates.
- "Check a code only" (Settings): scan or type a barcode and see its deposit, where it comes from and
  its name, without adding a line, counting a statistic or learning anything. A banner on the camera
  shows the mode is on, one tap on it ends it, and it is off again after a restart.
- "Copy barcode" and "Open on Open Food Facts" in the unknown-barcode window and in a row's menu; the
  browser opens only on your tap, the app itself sends nothing.
- The map search asks first: supermarket, or beverage store / return machine (preselected when crates
  are in the list).
- Android 13 themed icon and a Quick Settings tile "Scan deposit" that opens the app on the camera.
- Long-press the app icon for "Scan", "Check a code only" and "Add crate" (available after the first
  start). They only open things; nothing is counted by them.
- "Contribute to the list" (Learned barcodes) puts what you taught the app (barcode, deposit, name)
  into an e-mail to the project; you can look at the exact text first and send it yourself. Names you typed
  stay out unless you tick them in; published entries fall under the ODbL 1.0.
- "Undo last" takes back the last count (a scan, a button, a crate) until the list is changed
  otherwise. When that count taught the app a new barcode, the lesson goes too, so the next scan
  asks again. Reset and undo reset. No account, no tracking.

## Building

The app is built with Gradle through the wrapper in the repository:

```bash
./gradlew assembleRelease
```

The APK lands in `build-gradle/outputs/apk/release/`. Requirements: JDK 17 or newer and the Android
SDK with `platforms/android-36` and build-tools 36.0.0, the Android Gradle plugin's default (another installed version can be
passed with `-PbuildTools=<version>`, e.g. `-PbuildTools=37.0.0`; path in `ANDROID_HOME` or in a
`local.properties` line `sdk.dir=…`). The wrapper downloads Gradle 9.8.0 and checks it against the
SHA-256 in `gradle/wrapper/gradle-wrapper.properties`. Every library it fetches (ZXing from Maven
Central; AndroidX AppCompat and Material Components from Google's Maven repository) is pinned by
SHA-256 in `gradle/verification-metadata.xml`, and the build stops if one differs. Of the build tool
aapt2 only the Linux version is pinned: on macOS or Windows add the checksum of yours first.

Without a key the APK stays unsigned. A local build signs it with `keys/debug.keystore` when that
file exists; the folder is not part of the repository.

The APK's application id is `io.github.passport0819.pfandcounter` (the Java package stays
`app.pfandcounter`). To build updates for an installation made under a different id, put that id
on the first line of `app-id.local`.

<!-- C-040: use the same test entry point as the build. -->
After the release build, run the desktop JVM tests and synthetic list-builder tests with
`bash tools/run-public-tests.sh`. The script uses the compiled app and the cached dependencies.
Use a JDK with Java 17 support, Python 3.11 or later, `unzip` and `mkfifo`. The Java tests use
small JSON fixtures under `tools/fixtures` to exercise file mappings on the desktop. Android
provides the real parser on the device. A successful run ends with `TESTS OK`.

## How the shipped list is made

`tools/seed-from-parquet.sh` extracts the German drinks from Open Food Facts' Parquet export, and
`tools/seed-build.py` turns them into `res/raw/deposits.tsv`: what the product data states outright
("Mehrweg", "Einweg"), rule-based decisions (cans, German glass beer, large plastic bottles,
manufacturer patterns) and the hand-checked entries in `data/geprueft.tsv`, each with its source. `data/off-earlier.tsv` keeps
drinks an earlier list had and the export has lost since; anything the current data says wins over it.
The extractor publishes a matching pair of hashes in a `.sha256` file next to the drinks export.
Keep both raw files and that stamp together. Use the same `TMPDIR` for both commands.
The builder records the final rule for each code in `data/deposits_src.tsv`. A manual `?`
always asks, even if an automatic rule would otherwise apply; if several hand-checked files name a
barcode, the last file decides.
Anything else the rules cannot settle stays out of the list, and the app asks instead.

## Privacy

The app itself sends the count and statistics to no server (the phone's own backup, if you
switched it on, may include them). To show product names, the scanned barcode goes to Open Food Facts
(and, if unknown there, Open Beauty Facts and Open Products Facts); with "Only on this phone"
switched on in Settings, nothing is sent. Barcodes you taught leave the phone for the project only
if you e-mail them yourself ("Contribute to the list"). No ads, no analytics, no account. The full text is in [PRIVACY.md](PRIVACY.md) (English and German).

## Licenses

- Code: GNU General Public License v3.0, see [LICENSE](LICENSE).
- ZXing, AndroidX AppCompat, Material Components for Android and the Kotlin standard library they
  bring along (fetched by Gradle, bundled into the APK): Apache License 2.0.
- Settings gear icon (`res/drawable/ic_b_settings.xml`): `ic_settings` from Material Design Icons 3.0.1,
  Apache License 2.0.
- Product names and packaging data: © Open Food Facts, Open Beauty Facts and Open Products Facts
  contributors, under the Open Database License (ODbL). Individual contents are under the Database
  Contents License (DbCL).
- The shipped deposit list (`res/raw/deposits.tsv`) is derived from Open Food Facts and is made
  available as a whole under the ODbL 1.0, separately from the code; the list's header says so.
