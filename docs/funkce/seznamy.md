# Funkce: nákupní seznamy

**Milník:** M2. **Stav:** specifikace 2026-12-04.

## 1. Co uživatel dělá

- Založí seznam podle **obchodu** (vazba na `Store`, zobrazí se i pod kartou), podle **dne**
  („Sobota 6. 12.“) nebo **volný**.
- Píše položky bodově: rychlé psaní, Enter = další položka, našeptávač z historie a volitelně
  množství a jednotka („2 ks“, „1 kg“) parsované z textu („2x mléko“).
- Odškrtnuté položky se přesunou do sekce „V košíku (N)“. Obě části se řadí podle pozice a UUID.
  Dlouhé podržení i vlastní akce přístupnosti otevřou úpravy, fotku, přesun nebo smazání.
  Akce Vrátit ve snackbaru vyžaduje shodnou revizi tombstonu a aktivní nearchivovaný seznam.
  Při chybějící fotce nebo miniatuře se položka vrátí bez médií. Obnova zálohy čekající vrácení ruší.
- Našeptávač vychází z posledních 2 000 položek historie. Nabídne nejvýš osm textů, vynechá
  nenakoupené položky tohoto seznamu a při výběru doplní poslední kategorii.
- **Fotka u položky (D17):** ke každé položce jde přidat, vyměnit nebo odebrat jednu fotku, aby
  bylo v obchodě jasné, který produkt přesně koupit. Viz §1a.
- Položky archivovaného seznamu jsou jen ke čtení. Celý seznam lze z archivu smazat po
  stejném potvrzení jako aktivní seznam. Smazání uloží tombstone a nenabízí akci „Vrátit“.
  „Použít znovu“ vytvoří seznam stejného typu, u denního nabídne datum.
  Aktivní položky zkopíruje v pořadí pozic jako nenakoupené, s novými UUID, vlastními kopiemi
  fotografií a zdrojem MANUAL. Odkaz na leták se do kopie nepřenáší.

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

- Export začíná názvem na samostatném řádku, pak položkami v pořadí detailu, například
  `- [ ] 2 ks mléko` a `- [x] 1,5 kg brambory`. Desetinný oddělovač odpovídá jazyku.
  Prázdný seznam se nesdílí. Volba příloh zkopíruje fotky do cache pro systémové sdílení.
- Parser oddělí na začátku číslo s x/× nebo s jednotkou. Na konci rozpozná x/×, kusy a balení.
  Holé číslo zůstává součástí názvu, stejně jako koncová velikost balení („Kofola 0,5 l“).
  Přednost má začátek. Množství musí být kladné, nejvýš 9 999 se třemi desetinnými místy.
- Import rozdělí víceřádkový text na řádky, převede tabulátory na mezery, vyčistí řídicí znaky
  a přeskočí prázdné řádky. První holý řádek před odrážkami je název, samotný holý řádek je
  položka. Příliš dlouhé řádky se započítají mezi přeskočené. Limit je 65 536 znaků a 500 položek.
  Bez jediné položky se náhled neotevře. Potvrzení přidá položky do zvoleného nebo nového seznamu.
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
