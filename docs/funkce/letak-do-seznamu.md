# Funkce: z letáku do seznamu

## 1. Přidání položky

- **Produkt z receptu.** V Lidlu, Rossmannu a Globusu otevře tlačítko „Akce v letáku“ seznam produktů s filtrem. Tímto krokem se spustí samostatné načítání akcí. Výřez může využít také souřadnice produktů, které už obsahuje odpověď pro zobrazenou stránku. Produkt lze vybrat ze seznamu nebo klepnout do zvýrazněné oblasti na stránce. U Globusu jsou produkty jen v seznamu. Pokud stránka produktu ještě není stažená, uloží se produkt s odkazem a dostupnou oblastí bez fotky.
- **Výřez stránky.** U všech sedmi řetězců otevře výběr ikona nůžek nebo dlouhé podržení. Jedním prstem uživatel vyznačí oblast v libovolném směru, dvěma prsty posune nebo přiblíží stránku. Nový tah zruší předchozí rozpoznávání. TalkBack nabízí akci „Přidat celou stránku“. Panel připraví fotku ze zobrazené stránky. Po potvrzení oblasti může vyžádat ostřejší variantu téže stránky (jeden požadavek). Během načítání lze upravovat pole i uložit první fotku. Pokud HD není dostupné, použije se zobrazená stránka. U Penny tak zahrne i zobrazenou vrstvu s cenami, když se složenina nevešla do cache.
- **Potvrzení.** Náhled ukáže název, editovatelnou cenu, platnost, dostupnou miniaturu a cílový seznam. OCR cenu pouze navrhuje. Pokud je nejednoznačná, lze ji dopsat nebo ponechat prázdnou. Při prázdném názvu dostane položka název „Položka z letáku <řetězec>“. Po uložení nabídne snackbar otevření seznamu.
- **Výchozí seznam.** Mezi aktivními seznamy řetězce má přednost seznam zvolené prodejny. U staršího seznamu bez prodejny lze příslušnost poznat podle položek přidaných z letáků dané pobočky. Při shodě rozhodne poslední změna. Pokud řetězec nemá aktivní seznam, panel předvolí „Nový seznam pro <obchod>“. Uživatel může vybrat i aktivní seznam jiného obchodu nebo seznam bez obchodu. Řádek pod náhledem otevře výběr s vlastními seznamy obchodu nahoře. Výslovná volba platí do zavření letáku. „Nový seznam pro <obchod>“ vytvoří seznam až při uložení položky.

### Název a cena ručního výřezu

1. Název převezme výřez z produktu na téže straně, pokud obsahuje aspoň polovinu jeho oblasti nebo jeho bod. Z více produktů vyhraje nejvyšší podíl pokryté oblasti produktu. Při shodě rozhodne podíl průniku ke sjednocení ploch (IoU). Pokud je i ten shodný, nabídka název z katalogu nepřevezme. Přednost má cena přečtená z výřezu. Záložní katalogovou cenu označuje panel „cena z e-shopu“.
2. U Penny se použijí slova a cenové rámečky z textové vrstvy vybrané oblasti.
3. Jinak lokální OCR navrhne název z řádku s confidence alespoň 60 a třemi písmeny. Text téže stránky slouží jako slovník pro opravu slov s nejméně čtyřmi písmeny. Při nečitelném názvu zůstane pole prázdné s nápovědou pro ruční zadání. Bílý tisk na tmavém pozadí se před čtením invertuje. U nerozhodného histogramu OCR vyzkouší opačnou polaritu, pokud zbývá více času, než trval první průchod. Dvě výslovně vyvýšené číslice s měnou Kč označují haléře. U slitých běžných číslic musí haléře potvrdit geometrie.
4. Pokud OCR po přečtení výřezu nenavrhne cenu, vyhledá nejvyšší samostatný číselný fragment. Jeho okolí včetně místa pro haléře vpravo nahoře přečte zvětšené, pokud zbývá více času, než zabralo dosavadní rozpoznání. Převezme jedinou úplnou cenu s confidence alespoň 60, pokud překrývá střed fragmentu a číslice fragmentu odpovídají korunám. Rozdělení slitých číslic na koruny a haléře vyžaduje potvrzení geometrií už v prvním průchodu. Pokud původní řádek zasahující do okna obsahuje procento, lomítko, rovnítko, jednotku nebo údaj o datu, OCR opravu zahodí. Částka s tečkou ve tvaru dne a měsíce potřebuje u fragmentu také označení Kč. Ostatní řádky zůstávají podkladem pro název i posouzení ceny. Oba kroky sdílejí limit 10 s včetně čekání ve frontě. Při vypršení limitu během dalšího čtení se použije dosud nejlepší dokončený celoplošný výsledek.

## 2. Limity a zpětný odkaz

- Výřez potřebuje staženou stránku. Musí mít alespoň 32 zdrojových pixelů a 2 % v každém rozměru. Limit hlavičky stránky je 40 Mpx, dekódovaného výřezu 4 Mpx. Lokální Tesseract má na rozpoznání 10 s. Při chybě nebo vypršení času zůstává k dispozici ruční zadání.
- Hlavní JPEG má kvalitu 80 a delší stranu nejvýše 1 600 px. Miniatura má nejvýše 256 px a 50 000 B. Název lze upravit do 120 znaků. Cena je v haléřích a platí do konce uvedeného dne v Europe/Prague. Potom je v seznamu přeškrtnutá.
- Akce mají limit 40 požadavků na načtení a 512 KiB uloženého JSON na leták. Překročení počtu požadavků ponechá jen výběr oblasti pro danou verzi a obchodní den. Při dosažení limitu JSON aplikace ukáže dostupnou část akcí.
- Miniatura otevře fotku s tlačítkem „Otevřít v letáku“. U produktu s číslem stránky bez fotky je tlačítko přímo u položky. Stažená stránka se otevře se zvýrazněním z cache. Při chybějící stránce lze zvolit běžné otevření letáku. Při chybějícím letáku aplikace zobrazí hlášku. Samotný zpětný odkaz nic nestahuje.

## 3. AC (rámcové)

- Na fixture stránky s položkami vede klepnutí na souřadnici uvnitř oblasti položky k jejímu
  výběru (test mapování souřadnic v `:shared`).
- Výřez obdélníku na stránce 2000×3000 px se uloží s miniaturou ≤ 50 kB.
