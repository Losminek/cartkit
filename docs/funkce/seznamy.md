# Funkce: nákupní seznamy

**Milník:** M2. **Stav:** specifikace 2026-12-04.

## 1. Co uživatel dělá

- Založí seznam podle **obchodu** (vazba na `Store`, zobrazí se i pod kartou), podle **dne**
  („Sobota 6. 12.“) nebo **volný**.
- Píše položky bodově: rychlé psaní, Enter = další položka, našeptávač z historie a volitelně
  množství a jednotka („2 ks“, „1 kg“) parsované z textu („2x mléko“).
- Odškrtnuté položky se přesunou do sekce „V košíku (N)“. Košík se vždy řadí podle pozice a UUID. U zbývajících položek lze využít naučené pořadí obchodu (D51).
  Dlouhé podržení i vlastní akce přístupnosti otevřou úpravy, fotku, přesun nebo smazání.
  Akce Vrátit ve snackbaru vyžaduje shodnou revizi tombstonu a aktivní nearchivovaný seznam.
  Při chybějící fotce nebo miniatuře se položka vrátí bez médií. Obnova zálohy čekající vrácení ruší.
- Našeptávač vychází z posledních 2 000 položek historie. Nabídne nejvýš osm textů, vynechá
  nenakoupené položky tohoto seznamu a při výběru doplní poslední kategorii.
  U seznamu obchodu mají přednost jeho nákupy včetně archivu. Pro prvních 2 000 nákupů
  obchodu se počítají jen živé odškrtnuté položky živých seznamů mimo šablony. Zbývající
  místa doplní globální historie, která zahrnuje i dosud nevyčištěné smazané položky.
- Ručně zadaný název se při odeslání porovná s nenakoupenými položkami seznamu po vyčištění
  mezer a bez rozlišení velikosti písmen a diakritiky. Při shodě lze zvolit **Přidat i tak**.
  Po odeslání lze hned psát a odeslat další položku. Při shodě se název s množstvím a fotkou
  vrátí do prázdného pole. Pokud už píšete další položku, její obsah zůstane v poli a volba
  **Přidat i tak** přidá původní položku. Stejnou kontrolou názvu projdou také předvyplněný
  návrh, naposledy koupená položka a jedna sdílená textová položka.
  Z letáku, Hlídání a sdíleného obrázku se i shodná položka uloží samostatně se svými údaji
  a aplikace na shodu upozorní.
- Odškrtnutí v detailu doprovází krátká haptická odezva podle nastavení systému.
- Při archivaci seznamu se zbylými položkami lze archivaci zrušit,
  uložit seznam do archivu i se zbývajícími položkami nebo je přesunout do jiného aktivního seznamu.
  Nově vytvořený cíl přebírá druh a obchod nebo datum zdroje. Přesun zachová UUID, cenu, fotku
  i odkaz na leták. Nakoupené položky a rozpočet zůstanou v archivu.
- **Fotka u položky (D17):** ke každé položce jde přidat, vyměnit nebo odebrat jednu fotku, aby
  bylo v obchodě jasné, který produkt přesně koupit. Viz §1a.
- Položky archivovaného seznamu jsou jen ke čtení. Celý seznam lze z archivu smazat
  stejně jako aktivní seznam (níže).
  „Použít znovu“ vytvoří seznam stejného typu, u denního nabídne datum.
  Aktivní položky zkopíruje v pořadí pozic jako nenakoupené, s novými UUID, vlastními kopiemi
  fotografií a zdrojem MANUAL. Odkaz na leták se do kopie nepřenáší.

### Řazení podle obchodu (D51)

Při odškrtávání v detailu nebo ve widgetu se telefon učí pořadí nákupu. Odškrtnutí z více
seznamů jednoho obchodu se posuzují společně. Nákup se započítá od tří položek během alespoň
dvou minut. Mezera delší než 45 minut oddělí další návštěvu. Po dvou nákupech se při otevření
detailu použije pořadí prodejny, pokud už má dost dat. Jinak se použije pořadí obchodu.
Položky bez shody v názvu, jeho prvním významovém slově nebo kategorii jsou nahoře.

Štítek nad položkami uvádí počet nákupů. Vypnutím přepínače se detail i widget vrátí
k pořadí přidání. Telefon si volbu pamatuje pro každý obchod zvlášť. Otevřený detail
používá stejná naučená pořadí až do zavření, i když další nákup mezitím učení zpřesní.
Pozice položek, revize i pořadí v textu a QR zůstávají při přepnutí stejné. Šablona
zobrazuje položky podle přidání. Přepínač a reset obchodu nabízí až běžný nákupní seznam.

V menu seznamu lze potvrdit „Zapomenout pořadí obchodu“. U obchodu s řetězcem tato akce
vymaže také naučená pořadí prodejen celého řetězce. Nastavení → Seznamy → Smazat naučená
pořadí vymaže učení všech obchodů včetně rozpracovaných nákupů. Položky a stav košíku
zůstanou v seznamu. Pořadí se počítá pouze v telefonu a nepřenáší se zálohou.

### Smazání a Vrátit (D60)

Seznam, šablona, připomenutí, hlídaný výraz i karta se smažou hned, bez potvrzovacího dialogu.
Snackbar pak asi 10 sekund nabízí **Vrátit**. Otočení obrazovky nabídku zachová, odchod z obrazovky ji ukončí.
Další smazání stejného druhu nabídku nahradí.

- Seznam nebo šablona se vrátí se všemi položkami, které měly v okamžiku smazání, včetně pořadí, cen a fotek.
  Dříve smazané položky zůstanou smazané. Když fotka mezitím chybí, položka se vrátí bez ní.
- Vrácení je nová změna: zvýší `rev` a `updatedAt`, aby při sloučení vyhrálo nad smazáním.
- Když se záznam mezitím změnil, obchod zmizel nebo se mezitím obnovila záloha, aplikace nic nezmění a napíše proč.

### Šablony nákupů (D50)

V menu detailu seznamu vyberte **Uložit jako šablonu**. Název se předvyplní podle seznamu.
Pokud už máte šablonu stejného typu a obchodu, můžete vybrat konkrétní šablonu k nahrazení
nebo uložit další. Od 50 šablon lze stávající dál používat, přejmenovat, nahradit a smazat.
Limit 50 platí při ukládání nové šablony. Obnova i sloučení zálohy zachovají všechny
platné šablony, i když jejich výsledný počet překročí 50. Další novou šablonu lze uložit,
až počet klesne pod 50.

Sekce **Šablony** je nad aktivními seznamy a řadí názvy bez ohledu na velikost písmen a diakritiku.
**Vytvořit** otevře cílový seznam a oznámí počet přidaných položek. Pokud některé přeskočí, uvede i jejich počet.
U obchodu s aktivním seznamem přidá jen položky, které mezi nenakoupenými chybějí podle názvu.
Jinak vznikne nový seznam s rozpočtem šablony. Denní seznam dostane dnešní datum v Praze.
Položky se kopírují jako nenakoupené s vlastními fotkami, bez cen a bez odkazu na leták.
Dlouhým podržením karty lze šablonu přejmenovat nebo smazat (Vrátit viz výše).

### Odhad ceny seznamu a rozpočet (D52)

Pokud má alespoň jedna položka cenu nebo je nastavený rozpočet, pod lištou detailu se zobrazí odhad za celý seznam
a částka za odškrtnuté položky v košíku. U kusů, balení a množství bez jednotky se cena
násobí množstvím (výchozí 1) a zaokrouhlí na haléře za položku. U hmotnosti a objemu se
cena započítá jednou. V takovém případě nebo při chybějící ceně označí odhad znak ≈.
Souhrn uvádí počet položek bez ceny i počet započtených prošlých cen, pokud se v seznamu vyskytují.

V menu aktivního seznamu lze v **Rozpočet…** zadat kladnou částku do 99 999,99 Kč nebo uložený
rozpočet odebrat. Pruh ukazuje podíl odhadu na rozpočtu. Text uvádí zbývající částku, při překročení
ukáže rozdíl ve výstražné barvě. TalkBack přečte odhad, košík i stav rozpočtu společně.
Doplnění existujícího seznamu ze šablony zachová jeho vlastní rozpočet.

V dialogu **Upravit** lze cenu za položku zadat s čárkou i tečkou nebo ji vyprázdněním odebrat.
Ruční položka může mít cenu bez data. U položky z letáku vyžaduje zadání ceny původní datum
platnosti, které zůstane zachované i po odebrání ceny.

## 1a. Fotka u položky (D17)

- **Zdroje fotky:**
  - výřez ze stažené stránky letáku má zdroj FLYER a ukládá se také do vlastní ZIP zálohy;
  - **vyfotit** fotoaparátem v aplikaci;
  - **vybrat z galerie** přes systémový Photo Picker (bez oprávnění k úložišti).
- **Kde se zobrazí:** miniatura 40 dp vpravo v řádku. Klepnutí otevře fotku na celou obrazovku
  se zoomem dvojím klepnutím nebo dvěma prsty. Tlačítko „Otevřít v letáku“ vyhledá stránku a oblast v místní cache.
  Produkt z nestažené stránky má odkaz přímo v řádku. Pokud chybí pouze stránka, aplikace nabídne běžné otevření letáku.
- **Úprava:** dlouhé podržení položky → Fotka → Vyfotit / Z galerie / Odebrat. Rychlé přidání
  fotky jde i hned při psaní položky (ikona fotoaparátu v poli). Klepnutím na náhled rozepsané
  položky lze ještě před uložením otevřít stejný prohlížeč. Po otočení obrazovky zůstane otevřený.
- Rozepsaná položka má nejvýš jednu dočasnou fotku. Enter s názvem uloží položku i fotku.
  Prázdný název vyvolá hlášku a fotografie zůstane připravená. Nová fotografie nahradí předchozí.
  Otočení obrazovky fotku zachová. Odebrání, odchod ze seznamu, jeho smazání a obnova zálohy ji zahodí.
- JPEG kvality 80 má delší stranu nejvýš 1 600 px. Otočení se promítne do pixelů, EXIF se odstraní.
  Soubor je ve `filesDir/items/<itemId>/item-<uuid>.jpg`. Vedle něj je `item-<uuid>-thumb.jpg`
  s hranou nejvýš 256 px a velikostí do 50 000 B. DB nese relativní cesty, SHA-256 a zdroj.
- První otevření Seznamů nebo překreslení widgetu po 24 h od posledního úklidu odstraní osiřelé soubory.
  Úklid ponechá média aktivních i archivovaných položek a tombstonů mladších než 7 dní.
  V okamžiku dovršení 7 dní ochrana končí. Sloučení i nahrazení zálohy skládá adresář
  pouze z fotografií aktivních položek a může média tombstonu odstranit dřív.
  Denní úklid po sedmi dnech vymaže také text, poznámku, údaje o nabídce a odkazy na fotky smazané položky. Identita, povinná vazba na seznam a synchronizační metadata zůstávají pro sloučení.
- **Sdílení:** při systémovém sdílení seznamu lze k textu přiložit fotky z fotoaparátu a galerie.
  Mezi fotky z galerie patří i výřez z obrázku přijatého přes Sdílet nebo ze snímku obrazovky vybraného
  přes Photo Picker. Výřezy uložené přímo z prohlížeče letáků (zdroj FLYER) se vynechají. QR přenáší jen text.
- **Widget:** bez fotek (velikost a čitelnost), jen ikonka, že fotka existuje.

## 2. Sdílení (D7)

- Export začíná názvem na samostatném řádku, pak nenakoupenými a nakonec nakoupenými položkami.
  V každé skupině se pro text i QR používá pořadí přidání (pozice a UUID), například
  `- [ ] 2 ks mléko` a `- [x] 1,5 kg brambory`. Desetinný oddělovač odpovídá jazyku.
  Prázdný seznam se nesdílí. Volba příloh zkopíruje fotky do cache pro systémové sdílení.
- Parser oddělí na začátku číslo s x/× nebo s jednotkou. Na konci rozpozná x/×, kusy a balení.
  Holé číslo zůstává součástí názvu, stejně jako koncová velikost balení („Kofola 0,5 l“).
  Přednost má začátek. Množství musí být kladné, nejvýš 9 999 se třemi desetinnými místy.
- Import rozdělí víceřádkový text na řádky, převede tabulátory na mezery, vyčistí řídicí znaky
  a přeskočí prázdné řádky. První holý řádek před odrážkami je název, samotný holý řádek je
  položka. Příliš dlouhé řádky se započítají mezi přeskočené. Limit je 65 536 znaků a 500 položek.
  Bez jediné položky se náhled neotevře. Náhled uvádí počet shod pro vybraný cíl včetně opakování uvnitř importu.
  Výchozí volba je „Přeskočit shodné“. „Přidat vše“ zachová i opakované řádky. Při potvrzení
  se shody přepočítají nad aktuálními položkami a přijaté řádky si ponechají stav košíku.
- QR v1 má např. tvar `{"f":"nakupy-seznam","v":1,"n":"Výlet","i":[{"t":"Čaj","q":"2","u":"ks","c":1}]}`.
  Množství, jednotka a příznak nákupu jsou volitelné. Hranice pro vytvoření QR je 1 200 B UTF-8.
  Při překročení lze zvolit jen nenakoupené nebo sdílet text. Prázdný výběr nemá QR.
  Sken i načtení z obrázku vedou do stejného náhledu jako sdílený text.
- Sync přes vlastní úložiště je až po 1.0 ([sdileni-sync.md](sdileni-sync.md)).

### Přidání ze sdílení a snímku obrazovky (D47)

Při sdílení jednoho řádku z jiné aplikace (1–120 znaků) nabídne CartKit „Přidat jako položku“ a „Importovat jako seznam“. Více řádků nebo delší text otevře dosavadní náhled importu.

Při sdílení jednoho obrázku PNG, JPEG nebo WebP lze vybrat oblast, spustit místní OCR, upravit název a cenu a zvolit obchod a seznam. Výchozí je poslední použitý aktivní seznam, jinak „Nový seznam“. Uložení přidá ruční položku s fotkou z galerie. Ruční cena může zůstat bez data konce platnosti.

Akce „Přidat ze snímku obrazovky“ v menu seznamu a u odkazu na webový leták v detailu karty (Albert, Tesco, dm) otevře systémový Photo Picker. Editor převezme seznam nebo obchod z místa otevření. Zavření pickeru bez výběru ponechá původní obrazovku.

## 3. Widget

Viz [widgety-zkratky.md](widgety-zkratky.md): widget seznamu s odškrtáváním přímo z plochy.

## 4. AC (rámcové)

- Text exportovaný ze seznamu a znovu importovaný dá stejné položky (round-trip, test v `:shared`).
- Odškrtnutí ve widgetu se projeví v aplikaci a naopak do 1 s.
- Fotka z galerie i z fotoaparátu se uloží zmenšená, bez EXIF polohy (test nad JPEG s GPS tagem)
  a s miniaturou ≤ 50 kB. Smazání položky a úklid odstraní soubor.
