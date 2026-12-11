# Architektura CartKitu

## 1. Moduly

`:androidApp` obsahuje obrazovky v Jetpack Compose, Android ViewModely, widgety, oznámení a práci s kamerou a soubory. Stav obrazovek zpřístupňuje přes StateFlow. `:shared` obsahuje datové modely, repozitáře, SQLDelight a pravidla pro zpracování letáků. Kód `commonMain` používá multiplatformní API. JVM a Android sdílejí mimo jiné transport HTTP, ověřování podpisů receptů a práci se ZIP.

## 2. Místní data

Identitu obchodů, karet, seznamů a položek určuje UUID. Záznamy nesou čas změny, revizi a při smazání tombstone. Obnova používá tyto údaje při sloučení. Fotografie a miniatury se ukládají do soukromých souborů aplikace. Uživatelský ZIP přenáší snapshot a média podle [formátu zálohy](funkce/zalohy-migrace.md). Relační model je v [SQLDelight schématu](../shared/src/commonMain/sqldelight/cz/cartkit/shared/model/Shopping.sq).

## 3. Letáky a hlídání

Interpret přijímá katalog, recepty a šablony jako data. Před síťovým požadavkem omezuje cílové hosty i rozpočet. Stránky, nabídky a časy obnov se ukládají lokálně. Z výřezu stránky vytvoří aplikace položku seznamu po potvrzení náhledu. Hledané výrazy se vyhodnocují nad místními daty. [Formát a ověření receptů](funkce/letaky.md) · [Přidání z letáku](funkce/letak-do-seznamu.md) · [Hlídání akcí](funkce/watchlist.md)

## 4. Rozhraní Androidu

Loga obchodů se do telefonu dostávají s podepsanou sadou receptů. Každý obrázek PNG nebo WebP musí mít položku v manifestu a odkaz z katalogu sady. Před aktivací aplikace ověří podpis, délky a otisky souborů i formát a rozměry obrázků. Přibalená sada používá barvy a iniciály.

Dlaždice karty v automatickém režimu, výběr obchodu i hlavička letáků čtou logo z aktivní sady také offline. Vypnutí volby „Loga obchodů“ vrátí iniciály, zapnutí opět zobrazí dostupná loga. Po upgradu z 1.0.1 aplikace při prvním otevření úložiště dokončí případnou obnovu a uklidí starou cache log.

Widget či zkratka předá identifikátor objektu aktivitě. Aplikace znovu načte jeho aktuální stav. Týdenní připomenutí používají jeden alarm pro nejbližší výskyt. Nabídku blízkého obchodu počítá viditelná aktivita. [Widgety a zkratky](funkce/widgety-zkratky.md) · [Připomenutí](funkce/pripominky-u-obchodu.md)
