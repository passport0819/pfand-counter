# Privacy policy / Datenschutzhinweise

[English](#english) · [Deutsch](#deutsch)

The same text, in short cards, is in the app under Settings › About and data sources › Privacy.

## English

**In short:** Pfand Counter has no account, no ads, no tracking and no server of its own. Your
count stays on your phone. On its own the app sends only the scanned barcode, to the open product
database Open Food Facts, so it can show the product name. If you choose to contribute barcodes to
the shipped list, you send them yourself by e-mail.

### Who is responsible?

The app is published by a private individual as free software (GPL 3). The developer runs no
server and receives no data from the app, except what you e-mail yourself as a contribution to the
list (below). Contact:

- E-mail: pfand-counter@tuta.com
- GitHub: https://github.com/passport0819/pfand-counter/issues

### Camera

The app uses the camera to read barcodes. The images are processed only in the phone's memory. No
photo is saved and no image is sent anywhere.

### Open Food Facts (product names)

When you scan a barcode (or type one in), the app asks the open database Open Food Facts about the product. It sends:

- the barcode number,
- an app name with its version (for example "PfandCounter/1.5.2") and a link to the source code,
- your IP address, which every internet request unavoidably carries.

If Open Food Facts does not know the product, the app asks its sister databases Open Beauty Facts
and Open Products Facts with the same data. All three are run by the non-profit Open Food Facts
association (France); one privacy policy covers all three: https://world.openfoodfacts.org/privacy

The app may ask for a product name even when it knows the deposit. It reuses cached answers,
but may ask again after a failed request or when the answer has left the cache. As long as a name
is in Saved names, the app skips the lookup and asks you directly if it needs the deposit.
Without internet the app still counts and shows the names it kept.

**Only on this phone:** with this switch on (Settings), the app sends nothing at all: no barcode
goes to Open Food Facts or its sister databases. Counting, learned barcodes and the shipped list
work as before; new products get no name.

### Only when you tap

- **Share** passes your count as text to the app you pick (messenger, notes, e-mail).
- **Supermarket nearby** hands the word "supermarket" or "beverage store" (you choose) to your map app. Pfand Counter itself has no
  location permission and never learns where you are; what the map app does with your location is
  up to that app.
- **Copy barcode** puts the number on your clipboard. **Open on Open Food Facts** opens that product's
  page in your browser, only when you tap it; Pfand Counter itself sends nothing.
- **Report a translation mistake** opens a GitHub page in your browser, with the language of the app
  already filled in. The report is sent only when you send it there yourself.
- **Contribute to the list** (in Learned barcodes) builds a text of the barcodes you taught the app
  and hands it to your mail app, addressed to pfand-counter@tuta.com; without a mail app, to the
  share sheet or the clipboard. The window can show the exact text first. It holds, per entry, the
  barcode, the deposit and the product name; a name that did not come from a product database (for
  example one you typed) only if you tick the box. Crate labels, entries the shipped list already
  has, your count, statistics, history and settings are not in it. The app sends nothing
  itself: the text leaves your phone only when you send it in the app you chose. If you
  send it to the project, the developer receives the text and, by e-mail, your address, checks the entries and may
  publish them in the list under the Open Database License (ODbL) 1.0, which you agree to by sending
  them. A list of drinks can reveal habits.

### What is stored on your phone

Only in the app's private storage, which other apps cannot read:

- the current count (barcodes, product names, deposits, month and whether you scanned or
  entered the item manually) and one state for undo,
- barcodes whose deposit you taught the app, and whether you chose the amount yourself,
- the crate deposit you chose, the crate sizes you saved and the ones you starred or used last,
- product names of scanned items, as Open Food Facts answered them or as you typed them, with the
  time each was last used (at most 1000, in the file names.json; Settings › Saved names shows
  them with the day, renames and deletes them),
- settings (design, sort order, sounds, "Only on this phone", "Keep a history", whether notices were already
  shown); the language is kept by
  Android itself from Android 13 on, below that in the app's own storage,
- whether you refused the app the camera; this note is never part of a backup,
- the statistics page: how many bottles and crates were counted, per deposit amount and per month,
  how many were scanned or added by hand,
- only if you switch "Keep a history" on in Settings (it is off until then): for every list you reset,
  one line with an ID, local date, time, total and counts of items and crates. Return history under
  Statistics shows the latest 500 entries and lets you delete them. To undo a reset, history.json
  also keeps the entry it displaced. There are no barcodes, product names or places in the history.
  Switching it off stops new entries and keeps existing ones until you delete them.

Next to each of these files the app keeps its previous version (.bak) as a backup, and a copy of a
file it found damaged (.damaged). Deleting the whole history, all saved names, all learned barcodes
or the statistics removes both as well.

This data may be included in your phone's backup if you turned backups on.

On the phone, everything is deleted when you uninstall the app or clear its data in Android's
settings. A backup of the phone keeps its own copy, and Android may bring it back when you install
the app again.

**Backup file of learned barcodes.** Settings › "Save learned barcodes to a file" writes the barcodes
you taught the app, with their deposit, product name, whether each is a crate and whether you chose
the amount yourself, into a JSON file
(e.g. pfand-counter-learned-2026-11-19.json) at a place you choose in Android's file picker, such as
a folder on the phone or a cloud folder. Nothing else goes in: no count, no statistics, no settings,
no keys. From then on the file is yours: the app does not delete it, and if you put it in a cloud
folder, that service holds a copy. "Load learned barcodes from a file" reads only the file you pick,
shows what would change and adds nothing until you choose.

**History file.** On the Return history page, "Save as CSV" and "Save as PDF" write the history
(date, total, items, crates; nothing else) to a place you choose in Android's file picker. From then
on the file is yours: the app does not delete it, and a cloud folder keeps a copy.

### What the app does not do

- no ads, no analytics, no crash reporting; the statistics page is only for you; the app itself
  sends it to no server (the phone's own backup, if switched on, may include it),
- no account, no sign-in,
- no location, no contacts, no access to photos or files; only the one file you pick yourself to
  save or load learned barcodes or to save the history.

### Permissions

- **Camera:** read barcodes.
- **Internet:** ask Open Food Facts and its sister databases about scanned products.
- **Vibrate:** a short buzz as feedback when scanning.

### Your rights

The developer receives no data from the app. If you e-mailed a contribution, you can ask what was
kept of that e-mail and have it deleted; entries already published stay in earlier versions of the
list. You delete the data on your phone yourself (see above). For data held by Open Food Facts,
contact them. You also have the right to complain to a data protection
authority.

### Changes

If what the app sends ever changes, this text will be updated first. Earlier versions can be seen
in the history of this repository.

## Deutsch

**Kurz gesagt:** Pfand Counter hat kein Konto, keine Werbung, keine Überwachung und keinen eigenen
Server. Deine Zählung bleibt auf deinem Handy. Von selbst sendet die App nur den gescannten
Barcode, an die freie Produktdatenbank Open Food Facts, damit sie den Produktnamen anzeigen kann.
Wenn du Barcodes zur mitgelieferten Liste beitragen willst, schickst du sie selbst per E-Mail.

### Wer ist verantwortlich?

Die App wird von einer Privatperson als freie Software (GPL 3) veröffentlicht. Der Entwickler
betreibt keinen Server und erhält von der App keine Daten, außer was du selbst als Beitrag zur
Liste per E-Mail schickst (unten). Kontakt:

- E-Mail: pfand-counter@tuta.com
- GitHub: https://github.com/passport0819/pfand-counter/issues

### Kamera

Die App braucht die Kamera, um Barcodes zu lesen. Die Bilder werden nur im Arbeitsspeicher des
Handys ausgewertet. Es wird kein Foto gespeichert und kein Bild verschickt.

### Open Food Facts (Produktnamen)

Wenn du einen Barcode scannst (oder eintippst), fragt die App die offene Datenbank Open Food Facts nach dem Produkt.
Übertragen werden:

- die Barcode-Nummer,
- ein App-Name mit seiner Version (zum Beispiel „PfandCounter/1.5.2“) und Link zum Quellcode,
- technisch unvermeidbar deine IP-Adresse (wie bei jedem Internetzugriff).

Findet Open Food Facts das Produkt nicht, fragt die App mit denselben Angaben die
Schwesterdatenbanken Open Beauty Facts und Open Products Facts. Alle drei werden vom gemeinnützigen
Verein Open Food Facts (Frankreich) betrieben; für alle drei gilt dieselbe Datenschutzerklärung:
https://world.openfoodfacts.org/privacy

Die App kann den Produktnamen auch bei bekanntem Pfandbetrag abfragen. Sie nutzt Antworten aus
dem Zwischenspeicher. Wenn eine Anfrage scheitert oder die Antwort dort fehlt, kann sie erneut
anfragen. Solange der Name unter „Gemerkte Namen“ steht, entfällt die Abfrage. Fehlt der
Pfandbetrag, fragt die App dich dann direkt. Ohne Internet zählt sie weiter und zeigt gemerkte Namen.

**Nur auf dem Handy:** Ist dieser Schalter (Einstellungen) an, verschickt die App gar nichts: kein
Barcode geht an Open Food Facts oder seine Schwesterdatenbanken. Zählen, gelernte Barcodes und die
mitgelieferte Liste gehen wie gewohnt; neue Produkte bekommen keinen Namen.

### Nur wenn du tippst

- **Teilen** gibt deine Zählung als Text an die App, die du auswählst (Messenger, Notizen, E-Mail).
- **Supermarkt in der Nähe** gibt das Wort „Supermarkt“ oder „Getränkemarkt“ (du wählst) an deine Karten-App. Pfand Counter selbst
  hat keine Standort-Berechtigung und erfährt nie, wo du bist; was die Karten-App mit deinem
  Standort macht, entscheidet diese App.
- **Barcode kopieren** legt die Nummer in die Zwischenablage. **Auf Open Food Facts öffnen** öffnet die
  Produktseite in deinem Browser, nur wenn du darauf tippst; Pfand Counter selbst sendet nichts.
- **Übersetzungsfehler melden** öffnet eine GitHub-Seite in deinem Browser, die Sprache der App ist dort
  schon eingetragen. Die Meldung geht erst ab, wenn du sie dort selbst absendest.
- **Zur Liste beitragen** (bei den gelernten Barcodes) baut aus den Barcodes, die du der App
  beigebracht hast, einen Text und gibt ihn an deine Mail-App, adressiert an pfand-counter@tuta.com;
  ohne Mail-App an das Teilen-Menü oder die Zwischenablage. Im Fenster kannst du dir vorher den
  genauen Text anzeigen lassen. Er enthält je Eintrag Barcode, Pfandbetrag und Produktname; einen Namen, der nicht aus einer
  Produktdatenbank stammt (zum Beispiel selbst eingetippt), nur wenn du das Häkchen setzt.
  Kastenetiketten, Einträge, die die mitgelieferte Liste schon hat, deine Zählung, Statistik,
  Verlauf und Einstellungen sind nicht dabei. Die App sendet nichts selbst:
  Der Text verlässt dein Handy erst, wenn du ihn in der gewählten App absendest. Schickst
  du ihn an das Projekt, erhält der Entwickler den Text und bei einer E-Mail deine Adresse, prüft die Einträge und darf sie in der
  Liste unter der Open Database License (ODbL) 1.0 veröffentlichen; dem stimmst du mit dem Absenden
  zu. Eine Liste von Getränken kann Gewohnheiten verraten.

### Was auf dem Handy gespeichert wird

Nur im privaten Speicher der App, für andere Apps nicht lesbar:

- die aktuelle Zählung (Barcodes, Produktnamen, Pfandbeträge, Monat und ob du gescannt oder
  von Hand gezählt hast) und ein Stand zum Rückgängigmachen,
- Barcodes, deren Pfand du der App beigebracht hast, und ob du den Betrag selbst gewählt hast,
- das gewählte Kastenpfand, gespeicherte Kastengrößen und die markierten oder zuletzt benutzten,
- Produktnamen gescannter Artikel, wie Open Food Facts sie geliefert oder du sie eingetippt hast, mit
  dem Zeitpunkt der letzten Verwendung (höchstens 1000, in der Datei names.json; Einstellungen ›
  Gemerkte Namen zeigt sie mit dem Tag, benennt sie um und löscht sie),
- Einstellungen (Design, Sortierung, Töne, „Nur auf dem Handy“, „Verlauf speichern“, ob Hinweise schon
  gezeigt wurden); die Sprache verwaltet
  ab Android 13 Android selbst, darunter der App-Speicher,
- ob du der App die Kamera verweigert hast; dieser Vermerk kommt nie in eine Sicherung,
- die Statistik-Seite: wie viele Flaschen und Kästen gezählt wurden, je Pfandbetrag und Monat,
  wie viele gescannt und wie viele von Hand,
- nur wenn du in den Einstellungen „Verlauf speichern“ einschaltest (bis dahin ist es aus): zu jeder
  Liste, die du zurücksetzt, eine Zeile mit Kennung, lokalem Datum, Uhrzeit, Summe und Anzahl der
  Artikel und Kästen. Unter Statistik › Rückgabe-Verlauf siehst du die letzten 500 Einträge und
  kannst sie löschen. Für die Rücknahme des Zurücksetzens bewahrt history.json auch den dadurch
  verdrängten Eintrag auf. Der Verlauf enthält keine Barcodes, Produktnamen oder Orte.
  Ausgeschaltet kommt nichts Neues dazu. Gespeicherte Zeilen bleiben, bis du sie löschst.

Neben jeder dieser Dateien hebt die App die vorige Fassung (.bak) als Sicherung auf, dazu eine Kopie
einer Datei, die sie beschädigt vorfand (.damaged). Löschst du den ganzen Verlauf, alle gemerkten Namen,
alle gelernten Barcodes oder die Statistik, verschwinden auch diese beiden.

Diese Daten kann die Sicherungsfunktion deines Handys mitsichern, wenn du sie eingeschaltet hast.

Auf dem Handy wird alles gelöscht, wenn du die App deinstallierst oder in den Android-Einstellungen
ihre Daten löschst. Eine Sicherung des Handys behält ihre eigene Kopie, und Android kann sie
zurückholen, wenn du die App wieder installierst.

**Sicherungsdatei der gelernten Barcodes.** Einstellungen › „Gelernte Barcodes in Datei sichern“
schreibt die Barcodes, die du der App beigebracht hast, mit Pfandbetrag, Produktname, ob es ein
Kasten ist und ob du den Betrag selbst gewählt hast, in eine JSON-Datei (z. B. pfand-counter-learned-2026-11-19.json) an einen Ort, den du in
der Dateiauswahl von Android bestimmst, etwa einen Ordner auf dem Handy oder einen Cloud-Ordner. Sonst
kommt nichts hinein: keine Zählung, keine Statistik, keine Einstellungen, keine Schlüssel. Danach gehört
die Datei dir: Die App löscht sie nicht, und liegt sie in einem Cloud-Ordner, hat dieser Dienst eine
Kopie. „Gelernte Barcodes aus Datei laden“ liest nur die Datei, die du auswählst, zeigt, was sich
ändern würde, und übernimmt nichts, bevor du dich entschieden hast.

**Verlaufsdatei.** Auf der Seite Rückgabe-Verlauf schreiben „Als CSV speichern“ und „Als PDF speichern“
den Verlauf (Datum, Summe, Artikel, Kästen; sonst nichts) an einen Ort, den du in der Dateiauswahl von
Android bestimmst. Danach gehört die Datei dir: Die App löscht sie nicht, und ein Cloud-Ordner behält
eine Kopie.

### Was die App nicht tut

- keine Werbung, keine Analyse- oder Absturzdienste; die Statistik-Seite ist nur für dich; die App selbst
  schickt sie an keinen Server (die Sicherung des Handys, falls eingeschaltet, kann sie
  enthalten),
- kein Konto, keine Anmeldung,
- kein Standort, keine Kontakte, kein Zugriff auf Fotos oder Dateien; nur auf die eine Datei, die du
  selbst zum Sichern oder Laden der gelernten Barcodes oder zum Speichern des Verlaufs auswählst.

### Berechtigungen

- **Kamera:** Barcodes lesen.
- **Internet:** Open Food Facts und seine Schwesterdatenbanken nach gescannten Produkten fragen.
- **Vibration:** kurzes Rütteln als Rückmeldung beim Scannen.

### Deine Rechte

Von der App erhält der Entwickler keine Daten. Hast du einen Beitrag per E-Mail geschickt, kannst du
fragen, was von der E-Mail aufbewahrt wurde, und ihre Löschung verlangen; schon veröffentlichte
Einträge bleiben in früheren Fassungen der Liste.
Deine Daten auf dem Handy löschst du selbst (siehe oben). Für Daten bei Open Food Facts wende dich
an den Verein. Du hast außerdem das Recht, dich bei einer
Datenschutz-Aufsichtsbehörde zu beschweren.

### Änderungen

Ändert sich, welche Daten die App verschickt, wird dieser Text vorher angepasst. Frühere Fassungen
sind im Verlauf dieses Repositorys einsehbar.
