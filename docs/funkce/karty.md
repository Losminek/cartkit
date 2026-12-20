# Funkce: karty obchodů

**Milník:** M1. **Stav:** specifikace 2026-12-04.

## 1. Co uživatel dělá

- Přidá kartu: vybere obchod ze seznamu známých řetězců (barva a název, napojení na leták) nebo
  zadá vlastní obchod. Kód naskenuje kamerou, vybere z fotky v galerii nebo napíše ručně
  (číslo a formát).
- Klepnutím na kód v účtence nebo akcí v menu otevře kód přes celou obrazovku. Pod kódem je
  celá zakódovaná hodnota pro ruční zadání, i když se liší od čísla karty. Při šířce modulu
  pod 2 dp se 1D kód i s hodnotou otočí podél delší strany. Pokud se nevejde ani při jednom
  pixelu na modul, aplikace nabídne ruční zadání. Zpět, tlačítko zavření a klepnutí mimo kód
  vrátí detail. Detail i okno kódu udržují displej zapnutý a respektují volbu plného jasu.
- Aktivní seznam obchodu má v liště zkratku na jeho naposledy použitou živou kartu. Systémové
  Zpět i šipka vedou zpět na tentýž dostupný seznam. Archiv, šablony a samostatný detail
  otevřený importem tuto zkratku nemají.
- Detail ukazuje použití před aktuálním otevřením, do 29 dní relativně a od 30 dní datem.
  Při prvním otevření tento řádek vynechá. Přechod ze seznamu nebo z letáků započítá použití
  až po otevření detailu. Zpět během načítání zachová historii i pořadí karet.
  Od 30 dní před koncem platnosti je na kartě
  i v detailu upozornění. Prošlá karta zůstává v peněžence se štítkem „Platnost skončila“.
  Platnost i poslední použití se řídí místním kalendářním dnem.
- Pokud obchod vydává také číslo zákazníka, lze ho vyplnit pod hodnotou kódu. Pole přijímá jeden
  řádek textu do 64 znaků a zachovává počáteční nuly. Vyplněné číslo se v detailu objeví pod číslem
  karty. U každého čísla je tlačítko „Kopírovat“. Hledání najde i část čísla zákazníka bez diakritiky.
  Vlastní záloha číslo zákazníka uchová. Formát Catima ho při importu i exportu vynechává.
- Klepnutím na přední či zadní fotku v detailu nebo na libovolný náhled fotky ve formuláři se otevře
  prohlížeč. Dvojklep přiblíží místo klepnutí, dvěma prsty lze měnit měřítko až do 5×.
- Kód jde naskenovat, načíst z obrázku nebo zadat ručně stejnou trojicí tlačítek v prvním kroku
  nové karty i u čísla ve formuláři. Platnost se vybírá v kalendáři a tlačítko „Vymazat“ ji odstraní.
  Nečitelné datum, například z importu, vypadá jako nevyplněné a uložení jiné změny ho zachová.
- Zpět, Zrušit i přechod na jinou kartu se u rozepsané karty zeptají „Zahodit změny?“. Beze změny
  dotaz nepřijde. Při přechodu se koncept smaže až po otevření cílové karty.
- **Rozepsaná karta** přežije ukončení aplikace včetně nových fotek. Když systém obnovuje předchozí
  obrazovku, formulář se vrátí bez dotazu. Po novém spuštění ji nabídne lišta „Rozepsaná karta“ nad
  peněženkou. Otevření jiné karty z widgetu, dlaždice nebo zkratky se neptá a koncept nechá v nabídce (D59).
  „Přidat kartu“ zvenku otevře rozepsanou.
- Úprava existující karty se při návratu porovná s databází podle verze karty i obchodu. Když se
  mezitím změnily nebo karta zmizela, text a nové fotky pokračují jako nová karta a aplikace to oznámí.
  Stejně se nabídne text, který uložení odmítlo kvůli změně karty během psaní.
- Při dvou otevřených oknech aplikace patří rozepsaná karta jen jednomu. Během ukládání ji druhé okno
  nezahodí ani nenahradí, jeho pokyn počká a vztáhne se na aktuální stav.
- Pod kódem jsou **letáky obchodu** (náhledy aktuálních a příštích), pak „Seznamy pro tento obchod“.
- Seznam karet je řazený podle oblíbených, posledního použití nebo ručně a jde v něm vyhledávat.

### Propojení vlastního obchodu s katalogem (1.2.1, D54)

Pod často používanými obchody nabídne peněženka vlastní obchody s aktivní kartou, jejichž název
přesně odpovídá názvu nebo aliasu volného řetězce. „Zobrazit“ otevře výběr. „Propojit“ přiřadí
zaškrtnuté obchody, „Teď ne“ uloží do místního nastavení UUID všech právě nabídnutých obchodů.
Při vyhledávání se nabídka skryje. I po odmítnutí lze v úpravě karty použít „Vybrat obchod
z katalogu“. Obsazený řetězec je ve výběru označený. Volba se projeví uložením formuláře.

Všechny karty, seznamy, připomínky i naučené uličky nadále odkazují na původní obchod.
Výchozí zelenou vystřídá barva řetězce, vlastní barva se zachová. Podle nastavení vzhledu a obsahu
podepsané sady může karta získat logo. U podporovaných řetězců se propojení promítne také do
výchozího výběru letáků, Hlídání a do výběru seznamu při přidávání z letáku.

## 2. Podporované formáty

Všechny formáty, které umí Catima (kvůli importu): EAN-13, EAN-8, UPC-A, UPC-E, Code128, Code39,
Code93, ITF, Codabar, QR, Aztec, PDF417, DataMatrix. Generuje se lokálně (ZXing core).
MAXICODE, RSS_14 a RSS_EXPANDED zachovají hodnotu pro migraci. Detail u nich ukazuje číslo
a dostupné fotky. Formát NONE je karta pouze s číslem.

Převod variant při skenu vychází z textu, který má přečíst pokladní čtečka.

| Varianta čtečky | Formát karty | Důvod |
|---|---|---|
| CODE_39_STD, CODE_39_EXT | CODE_39 | ZXing core zapíše základní znaky přímo a pro rozšířené ASCII umí vytvořit páry Code 39. Nevratné páry jsou v §3. |
| ISBN | EAN_13 | Knižní symbol nese 13 číslic ISBN včetně kontrolní číslice EAN-13. |
| ITF_14 | ITF | Čtrnáct číslic GTIN tvoří sedm dvojic ITF. Rámeček na obalu obsah čísla nemění. |
| QR_CODE_MODEL_2 | QR_CODE | Generátor QR vytváří model 2 a umí do něj zapsat přečtený text. |
| AZTEC_CODE | AZTEC | Jde o běžný datový symbol Aztec, který generátor používá pro text. |
| COMPACT_PDF_417 | PDF_417 | Kompaktní a plný symbol mají odlišné okraje řádků. Datová část používá stejné kódování PDF417. |
| DATA_BAR, DATA_BAR_OMNI | RSS_14 | Ukládá se původní formát pro migraci. Detail zobrazí číslo a dostupnou fotku. |
| DATA_BAR_EXP | RSS_EXPANDED | Rozšířený DataBar má v modelu vlastní formát. Detail rovněž zobrazí číslo a dostupnou fotku. |

U Code 32 a PZN už čtečka číslo převedla. Zpětný zápis vráceného textu jako Code 39 by
nezachoval význam původních pruhů. Pro DATA_BAR_STK, DATA_BAR_STK_OMNI, DATA_BAR_LTD,
DATA_BAR_EXP_STK, MicroPDF417, Aztec Rune, QR model 1,
Micro QR, rMQR, dodatky EAN-2/5, Telepen a DX Film Edge aplikace nemá odpovídající writer.
U těchto variant i u neznámého typu nabídne přečtené číslo a možnost připojit fotku.
`MAXI_CODE` je přímo formát `MAXICODE` v datovém modelu a zachová se pro migraci.

## 3. Omezení a upozornění

- Dynamické kódy (Lidl Pay, Kaufland Pay, jednorázové QR) nejde okopírovat. Aplikace na to při
  ručním přidání upozorní textem u známých řetězců. Statický zákaznický kód (např. Lidl Plus ID)
  funkční být může, ověří fyzický test u pokladny ([testování](../testovani.md)).
- Laserové čtečky displej nepřečtou → číslo pod kódem.
- **Vzhled dlaždice (D44):** u známého řetězce primárně logo z aktivní ověřené sady (podmínky
  v [bezpečnostním modelu](../bezpecnost.md) §4). Záloha je barva řetězce + iniciála. Uživatel může u karty zvolit
  „Logo / Barva / Fotka karty / Vlastní obrázek“. Loga se nepřibalují.
  Kontrola sady při zobrazení záložky Karty (výchozí záložka, typicky po spuštění aplikace)
  vyžaduje zapnutou volbu „Loga obchodů“ a alespoň jednu kartu známého řetězce. Platí to i při přidání první takové karty.
  Plánovač dovolí další pokus nejdřív 24 h od posledního kontaktu, po chybě před kontaktem za 5 min.
  Po zapnutí log v Nastavení se podmínky vyhodnotí při dalším zobrazení Karet. Po vypnutí log už běžící kontrola doběhne.
  Po aktivaci sady se
  dostupná loga na zobrazených dlaždicích v režimu AUTO objeví i bez restartu.
- **Sken (D18):** CameraX + zxing-cpp, z galerie a screenshotu přes zxing-cpp nad bitmapou.
- Při skenu, ručním zadání a změně kódu se kontroluje celá délka EAN nebo UPC včetně kontrolní číslice.
  Jen při importu z Catimy aplikace dopočte kontrolní číslici, pokud je hodnota právě o jednu číslici kratší.
- Čtečka hlásí UPC-A jako EAN-13 s přidanou úvodní nulou. Při skenu aplikace tuto nulu odebere
  a uloží 12 číslic UPC-A včetně případné vlastní úvodní nuly. Například z `0036000291452`
  uloží `036000291452`. U UPC-E převede rozepsaný GTIN na osm číslic, pokud jeho zpětné rozvinutí přesně sedí.
- U Code 39 se ukládá text z rozšířeného režimu čtečky. Pár `+A` v `AB+A` se přečte jako
  malé `a` a vykreslením `ABa` vzniknou stejné pruhy. Šest párů se dekóduje na znaky
  základní sady (`/D` → `$`, `/E` → `%`, `/K` → `+`, `/M` → `-`, `/N` → `.` a `/O` → `/`).
  Ze samotného textu už původní zápis nepoznáme. Například `12/M3` se uloží jako `12-3`
  a na displeji se pomlčka vykreslí jinými pruhy. Přijetí u pokladny ověřuje fyzický test F1c.
- Po vypnutí log se automatické dlaždice přepnou na iniciálu. Fotka karty a vlastní obrázek
  zůstávají volbou uživatele.

## 4. Akceptační kritéria

- Naskenovaná karta po restartu aplikace ukáže stejný kód (round-trip formát + hodnota).
- Zobrazení karty zvýší jas a po odchodu ho vrátí.
- Import ZIP z Catimy (formát v `zalohy-migrace.md`) vytvoří stejný počet karet se stejnými kódy.
