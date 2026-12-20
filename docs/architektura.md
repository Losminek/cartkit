# Architektura CartKitu

## 1. Moduly

`:androidApp` obsahuje obrazovky v Jetpack Compose, Android ViewModely, widgety, oznámení a práci s kamerou a soubory. Stav obrazovek zpřístupňuje přes StateFlow. `:shared` obsahuje datové modely, repozitáře, SQLDelight a pravidla pro zpracování letáků. Kód `commonMain` používá multiplatformní API. JVM a Android sdílejí mimo jiné transport HTTP, ověřování podpisů receptů a práci se ZIP.

## 2. Místní data

Identitu obchodů, karet, seznamů a položek určuje UUID. Záznamy nesou čas změny, revizi a při smazání tombstone. Obnova používá tyto údaje při sloučení. Fotografie a miniatury se ukládají do soukromých souborů aplikace. Uživatelský ZIP přenáší snapshot a média podle [formátu zálohy](funkce/zalohy-migrace.md). Relační model je v [SQLDelight schématu](../shared/src/commonMain/sqldelight/cz/cartkit/shared/model/Shopping.sq).

Propojení s katalogem přiřadí řetězec ke stávajícímu obchodu. UUID obchodu dál spojuje jeho karty, seznamy a připomínky. Výchozí barvu vlastního obchodu nahradí barva řetězce, uživatelem nastavenou barvu aplikace zachová. [Karty obchodů](funkce/karty.md)

Šablona nákupu je archivovaný seznam s příznakem `template`. Má vlastní UUID a kopie fotografií položek. Rozpočet seznamu je volitelná částka v haléřích. Obojí se přenáší v záloze. Při doplnění existujícího seznamu se zachová jeho rozpočet.

Místní tabulky `aisleCheck`, `aisleRank` a `aisleScope` uchovávají rozpracovaná odškrtnutí a naučené pořadí obchodu či prodejny. Po dvou použitelných nákupech může aplikace zobrazit položky podle tohoto pořadí. Widget si v soukromých předvolbách ukládá počet započtených nákupů a snímek naučeného pořadí. Původní pozice zůstávají podkladem pro sdílení a zálohu.

Tabulka `cardUsage` uchovává počet otevření pro každou kartu na tomto zařízení. Peněženka je sčítá podle obchodu. Tabulka je mimo datový model zálohy a synchronizace. Otevření karty aktualizuje čas posledního použití a místní počítadlo. Čas poslední úpravy obsahu a revize karty zůstávají stejné.

## 3. Letáky a hlídání

Interpret přijímá katalog, recepty a šablony jako data. Před síťovým požadavkem omezuje cílové hosty i rozpočet. Stránky, nabídky a časy obnov se ukládají lokálně. Z výřezu stránky vytvoří aplikace položku seznamu po potvrzení náhledu. Hledané výrazy se vyhodnocují nad místními daty. [Formát a ověření receptů](funkce/letaky.md) · [Přidání z letáku](funkce/letak-do-seznamu.md) · [Hlídání akcí](funkce/watchlist.md)

Při úspěšné obnově seznamu v popředí se stáhnou dostupné obálky z povolených hostů letáků. Adresa obálky patří k místnímu záznamu letáku, obrázek do cache. Síťová sada s polem `emit.cover` musí vyžadovat alespoň `versionCode 10100`. Přibalenou sadu dodává přímo příslušné APK.

Řádek „Hlídané akce“ v detailu karty i seznamu obchodu čte uložené shody pro vybranou prodejnu. Platnou nabídku započítá jednou, i když vyhovuje více výrazům. Řádek se zobrazí od první shody a otevře Hlídání s filtrem obchodu.

## 4. Rozhraní Androidu

Loga obchodů se do telefonu dostávají s podepsanou sadou receptů. Každý obrázek PNG nebo WebP musí mít položku v manifestu a odkaz z katalogu sady. Před aktivací aplikace ověří podpis, délky a otisky souborů i formát a rozměry obrázků. Přibalená sada používá barvy a iniciály.

Dlaždice karty v automatickém režimu, výběr obchodu i hlavička letáků čtou logo z aktivní sady také offline. Vypnutí volby „Loga obchodů“ vrátí iniciály, zapnutí opět zobrazí dostupná loga. Po upgradu z 1.0.1 aplikace při prvním otevření úložiště dokončí případnou obnovu a uklidí starou cache log.

Widget či zkratka předá identifikátor objektu aktivitě. Aplikace znovu načte jeho aktuální stav. Týdenní připomenutí používají jeden alarm pro nejbližší výskyt. Nabídku blízkého obchodu počítá viditelná aktivita. [Widgety a zkratky](funkce/widgety-zkratky.md) · [Připomenutí](funkce/pripominky-u-obchodu.md)
