# Funkce: z letáku do seznamu

## 1. Přidání položky

- **Produkt z receptu.** V Lidlu, Rossmannu a Globusu otevře tlačítko „Akce v letáku“ seznam produktů s filtrem. Teprve tímto krokem se načtou akce. Produkt lze vybrat ze seznamu nebo klepnout do zvýrazněné oblasti na stránce. U Globusu jsou produkty jen v seznamu. Pokud stránka produktu ještě není stažená, uloží se produkt s odkazem a dostupnou oblastí bez fotky.
- **Výřez stránky.** U všech sedmi řetězců otevře výběr ikona nůžek nebo dlouhé podržení. Jedním prstem uživatel vyznačí oblast v libovolném směru, dvěma prsty posune nebo přiblíží stránku. Nový tah zruší předchozí rozpoznávání. TalkBack nabízí akci „Přidat celou stránku“. Výřez používá zdrojová data zobrazené stránky. U Penny tak zahrne i zobrazenou vrstvu s cenami, když se složenina nevešla do cache.
- **Potvrzení.** Náhled ukáže název, editovatelnou cenu, platnost, dostupnou miniaturu a cílový seznam. OCR cenu pouze navrhuje. Pokud je nejednoznačná, lze ji dopsat nebo ponechat prázdnou. Při prázdném názvu dostane položka název „Položka z letáku <řetězec>“. Po uložení nabídne snackbar otevření seznamu.
- **Výchozí seznam.** První volbou je naposledy změněný aktivní seznam typu STORE pro obchod s daným řetězcem. Jinak se použije naposledy změněný aktivní seznam. Čip umožní cíl změnit. „Nový seznam“ založí seznam pro odpovídající obchod, případně volný seznam s názvem řetězce.

## 2. Limity a zpětný odkaz

- Výřez potřebuje staženou stránku. Musí mít alespoň 32 zdrojových pixelů a 2 % v každém rozměru. Limit hlavičky stránky je 40 Mpx, dekódovaného výřezu 4 Mpx. Lokální Tesseract má na rozpoznání 10 s. Při chybě nebo vypršení času zůstává k dispozici ruční zadání.
- Hlavní JPEG má kvalitu 80 a delší stranu nejvýše 1 600 px. Miniatura má nejvýše 256 px a 50 000 B. Název lze upravit do 120 znaků. Cena je v haléřích a platí do konce uvedeného dne v Europe/Prague. Potom je v seznamu přeškrtnutá.
- Akce mají limit 40 požadavků na načtení a 512 KiB uloženého JSON na leták. Překročení počtu požadavků ponechá jen výběr oblasti pro danou verzi a obchodní den. Při dosažení limitu JSON aplikace ukáže dostupnou část akcí.
- Miniatura otevře fotku s tlačítkem „Otevřít v letáku“. U produktu s číslem stránky bez fotky je tlačítko přímo u položky. Stažená stránka se otevře se zvýrazněním z cache. Při chybějící stránce lze zvolit běžné otevření letáku. Při chybějícím letáku aplikace zobrazí hlášku. Samotný zpětný odkaz nic nestahuje.

## 3. AC (rámcové)

- Na fixture stránky s položkami vede klepnutí na souřadnici uvnitř oblasti položky k jejímu
  výběru (test mapování souřadnic v `:shared`).
- Výřez obdélníku na stránce 2000×3000 px se uloží s miniaturou ≤ 50 kB.
