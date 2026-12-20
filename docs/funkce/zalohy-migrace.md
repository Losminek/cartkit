# Funkce: zálohy a migrace

**Milník:** M1 (karty), M2 (seznamy). **Stav:** návrh 2026-12-04.

Schéma databáze 10 (migrace `9.sqm`) doplňuje do seznamu obchodu volitelné `branchId`. Existující řádky i zálohy bez této hodnoty mají po migraci či obnově neurčenou prodejnu. Nový export identifikátor zachová. Tombstone vazbu zahodí.

## 1. Vlastní záloha

- ZIP verze 1 má v `manifest.json` pole `format="nakupy"`, `version=1`, `createdAt` (epoch ms),
  `appVersion`, `counts` v pořadí obchody/karty/seznamy/položky (u neprázdné sekce dále volby prodejen) a mapu `sha256` všech datových
  souborů podle jména v ZIP. Manifest samotný se do otisků nezahrnuje.
- `data.json` obsahuje pole `stores`, `cards`, `lists`, `items` se všemi sloupci řádků včetně
  původních UUID, časů, revizí a tombstonů. `files/cards/` a `files/items/` obsahují používané
  fotky a miniatury. Při importu staršího ZIPu klient ověří otisky položek `files/logos/` a přeskočí je. Export loga vynechá. Nastavení se ukládá jen lokálně.
- Obnova podporuje přenos ze starší verze CartKitu do současné. Pro obnovu použij stejnou
  nebo novější verzi aplikace. Obnova do starší verze není podporovaná.
- V 1.2 patří šablony a rozpočet k řádkům `lists`. Export zapisuje `template` pouze u šablony
  a `budgetMinor` pouze u seznamu s rozpočtem. Při čtení starší zálohy jsou výchozí hodnoty
  `false` a `null`. ZIP bez těchto klíčů zachovává dosavadní formát včetně pořadí sekcí a počtů.
  Z vydaných starších verzí čte takový ZIP verze 1.0.2. Pokud se v kterémkoli seznamu objeví jeden z těchto klíčů, 1.0.2 i starší čtečky odmítnou celou zálohu.
- Naučené pořadí uliček zůstává v telefonu. Sloučení i nahrazení zachová pořadí obchodů
  se stejným UUID a zahodí rozpracovaná odškrtnutí. Na jiném zařízení se pořadí učí znovu.
- Pro obnovu v 1.0.0 a 1.0.1 platí navíc omezení zavedená s daty 1.0.2:
  - Karta má vyplněné číslo zákazníka. Export pak zapíše klíč `customerNumber`, který 1.0.1 nezná.
  - Seznam obsahuje klíč `branchId`, který 1.0.1 nezná. Při vybrané prodejně ho `ShoppingRepository` doplní automaticky.
  - Volba prodejny v `chainBranches` nebo filtr řetězců v `watchTerms` odkazuje na řetězec mimo katalog cílové verze.
  - Ručně přidaná položka má cenu bez `offerValidTo`. Verze 1.0.1 vyžaduje datum platnosti u každé ceny.
- Při obnově starší zálohy v 1.0.2 mají chybějící pole `customerNumber` a `branchId` hodnotu `null`.
- Databázová migrace `8.sqm` přidává sloupec `card.customerNumber TEXT`. SQLDelight čísluje soubory
  podle výchozí verze schématu. Po migracích 1–7 má databáze z 1.0.1 verzi 8, po migraci 8 verzi 9.
  Existující karty dostanou `NULL` a zachovají si všechny původní hodnoty včetně revize.
- Obsah smazané položky se ze zálohy vynechá po sedmi dnech od skutečného smazání.
  U importované položky s časem smazání v budoucnosti začne lhůta při obnově. Pokud takový čas
  zůstal ve starší místní databázi, první načtení snapshotu nebo denní úklid uloží opravený čas smazání.
  Prázdný text může mít pouze smazaná položka. Její UUID a verze zůstávají pro sloučení.
  Formát v1 dál přijímá prázdný název obchodu nebo seznamu i prázdné číslo nebo hodnotu čárového kódu karty.
- M4 zachovává `version=1`. Záznam položky může obsahovat `flyerChainId`, `flyerBranchId`,
  `offerPriceMinor` v haléřích a `offerValidTo` jako ISO datum. Starší záloha se načte
  s hodnotou `null` pro každé chybějící pole.
  Cena vyžaduje datum platnosti u všech položek kromě ručně přidaných.
  ZIP zahrnuje i uloženou fotku položky se zdrojem FLYER. Cache akcí a stránek se nezálohují.
- Od M3b přenáší volitelné pole `chainBranches` také vybranou prodejnu včetně UUID, názvu,
  revize, časů a tombstonů. Starší záloha bez pole odpovídá prázdnému seznamu voleb.
  Sloučení řeší i dvě volby pro stejný řetězec. Nahrazení převezme volby ze zálohy.
  Výběr řetězců z DataStore, cache letáků a časy obnov zůstávají místní při obou režimech.
  Catima volbu prodejny nepřenáší. [Sloučení prodejen](sdileni-sync.md#2-příprava-na-sync-od-m0).
- Export a import přes SAF. Před importem se ukáže náhled (počty po sekcích) a volba „sloučit /
  nahradit“. Sloučení řeší `id` a `updatedAt` (stejná logika jako budoucí sync).
- Sloučení volí vyšší `updatedAt`, při shodě vyšší `rev`, při další shodě místní záznam.
  U dvou živých verzí téže karty dostane vítěz pozdější `lastUsedAt`. Nahrazení převezme čas ze zálohy.
  Otevření karty od D56 aktualizuje pouze čas použití a místní počítadlo. U starších karet
  a záloh nelze rozlišit, zda verzi zvýšilo otevření, nebo editace. Původní verze se zpětně neopravují.
  Používaný obchod zůstane aktivní a smazání seznamu se přenese na jeho položky.
  Nahrazení přepne také adresáře fotek. Změna místních dat od náhledu vyžaduje nový náhled.
- ZIP v1 zůstává čitelný bez hesla. Aplikace na to před exportem upozorní. Šifrování přijde
  samostatným zadáním po 05 (Q7).
- Záloha zahrnuje všechny typy seznamů, archiv, tombstony a fotky aktivních položek s miniaturami.
  M2 připouští nejvýš 5 000 seznamů a 20 000 položek. Limit 5 MiB pro data.json odpovídá
  při typických polích přibližně 11 000 položkám. Delší poznámky strop snižují.
- Pokud fotka položky nebo její miniatura přesáhne 10 MiB, má vadný JPEG nebo nesouhlasí otisk
  hlavní fotky, export vynechá celou dvojici a započítá jedno vynechání. Chybějící soubor dál
  zastaví export. Do limitu 2 000 souborů a 100 MiB se počítá výsledný ZIP včetně metadat.
  U karty se každá strana a vlastní obrázek kontrolují samostatně spolu s miniaturou. Vadný pár se vynechá
  jako jeden obrázek a odkaz se z kopie karty odstraní.
  Obnova zahrne do adresáře items jen média aktivních položek i při sloučení.
- Validace nedůvěryhodného vstupu: limity velikosti, hloubky JSON, počtu položek, ochrana proti
  zip-slip.

Lokální zápisy i importy používají společné limity polí. Poznámka karty nebo položky má
nejvýš 4096 bajtů v UTF-8, text položky 1024 bajtů. Ostatní délky jsou v jednotkách UTF-16:
název obchodu nebo seznamu, kategorie, ID letáku a relativní cesta 256, číslo a hodnota kódu
4096, datum 10, identifikátor řetězce, formát, kódování, styl, množství, jednotka a otisk 64.
Překročení limitu odmítne zápis. Tím zůstává řádek čitelný přes Android CursorWindow.

Pole `reminders` přenáší pravidla včetně tombstonů, chybějící pole znamená prázdnou sekci. Obsahuje-li záloha pravidla, `counts` má nejméně šest hodnot a pátá vždy udává počet voleb prodejen, včetně nuly. Aktivní pravidlo vyžaduje aktivní obchod. Nesmazané pravidlo chrání svůj obchod i při vypnutém připomenutí. Při sloučení s novějším nebo stejně verzovaným tombstonem takového obchodu se převezmou živá data s původním UUID. Náhled zobrazí konflikt používaného obchodu. Oprava zvýší čas a revizi do limitu každého pole. Při smazání poslední karty proto automatické smazání obchodu ponechá jednu revizi v rezervě. Součástí obchodu jsou jeho volitelné souřadnice. Stav plánovače a volba nabídky podle polohy zůstávají místní.

### Hlídané výrazy (M5)

Volitelná sekce `watchTerms` obsahuje výraz, filtr řetězců, zapnutí, UUID, časy, revizi a tombstone. Prázdná sekce se vynechá. Záloha s výrazy uvádí sedm počtů, pátý pro prodejny, šestý pro připomenutí a sedmý pro výrazy, včetně potřebných nul. Import odmítne neplatný výraz či filtr, duplicity a více než 50 nesmazaných výrazů. Pro stejné UUID volí sloučení vyšší `updatedAt`, potom `rev` a při úplné shodě místní záznam. Mezi různými UUID se stejným normalizovaným výrazem a filtrem rozhoduje `updatedAt`, potom `rev` a nakonec lexikograficky vyšší UUID. Poražený dostane novou revizi a tombstone, náhled uvede konflikt. Při překročení 50 aktivních výrazů náhled vysvětlí limit a nabídne nahrazení. Nahrazení vynuluje shody i základny a převzaté výrazy se tiše vyhodnotí nad dostupnou cache. Lokální tabulky `watch*` kromě `watchTerm` a volby DataStore se neexportují.

### Poslední záloha na telefonu

Nastavení ukazuje stáří posledního dokončeného plného exportu. Čas odpovídá pořízení snímku
dat pod zámkem a zapisuje se až po uzavření výstupního dokumentu. Počítá se také dokončený
export s vynechanou fotkou. Pokud se místní historie poškodí, další úspěšný plný export
uloží nové datum. Obnova a export pro Catimu ponechají údaj beze změny.

Od 31. kalendářního dne v časové zóně telefonu Nastavení doporučí další zálohu. Stejné
doporučení se objeví při chybějícím záznamu, pokud v aplikaci existuje živá karta nebo seznam.
SAF nabízí jméno s místním datem při potvrzení exportu, například `cartkit-zaloha-2026-12-19.zip`,
v angličtině `cartkit-backup-2026-12-19.zip` a pro Catimu `catima-2026-12-19.zip`.

## 2. Catima

- **Import i export** formátu Catima (ZIP s `catima.csv`, verze 2: sekce skupin, karet a vazeb
  karta–skupina). Přijímá se i samotný
  CSV v2. Obchod určuje sloupec `store`. Náhled vypisuje nepřenášená pole, přeskočené neznámé
  formáty a kódy zobrazované jen číslem. Zaheslovaný export je potřeba v Catimě vytvořit znovu
  bez hesla. Export pro Catimu obsahuje fotky v PNG a vynechává cache log.
- Formát se implementuje podle dokumentace, ne opisem kódu Catimy (GPL-3.0).
- Při importu EAN a UPC aplikace dopočte chybějící kontrolní číslici v hodnotě kódu. Číslo
  karty zachová přesně podle `cardid`. Náhled u neplatné hodnoty uvede ID řádku a formát.
  Po importu lze u takové karty změnit třeba poznámku i před opravou kódu.
- Export zapisuje `expiry` jako místní půlnoc v milisekundách od epochy a `lastused` v sekundách.
  Fotky do PNG převádí po jedné, s delší stranou nejvýš 1024 px a společným limitem ZIP 100 MiB.

## 3. Stocard / Klarna

- Pro přenos karet ze Stocardu nebo Klarny připadají v úvahu:
  - GDPR export dat, pokud obsahuje karty;
  - ruční přepis s pomocí skeneru: aplikace umí naskenovat kód **z obrazovky druhého telefonu**
    nebo ze screenshotu v galerii.
- Import ze screenshotu: vybrat obrázek, najít v něm čárový kód a předvyplnit kartu.

## 4. AC (rámcové)

- Round-trip export → import do čisté instalace dá shodný `DataSnapshot` (test v `:shared`).
- Import Catima fixture (syntetický ZIP v testech) vytvoří karty se správným formátem a hodnotou.
