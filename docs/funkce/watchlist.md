# Hlídání akcí

**M5, D37, implementováno v 09.** Hlídání se otevírá ze záložky Letáky. Uživatel zadá až 50 výrazů a u každého může omezit řetězce. Výsledky jsou seskupené podle výrazu. Z výsledku lze otevřít stranu nebo přidat položku do seznamu obchodu.

## Zdroje shod

| Zdroj | Řetězce | Co uživatel uvidí |
|---|---|---|
| Název položky (`ITEM`) | Lidl, Globus, Rossmann | Název, dostupnou cenu a podle zdroje stránku, obdélník či bod. |
| Text stránky (`PAGE_TEXT`) | Lidl a Kaufland (klíčová slova), Billa a Rossmann (Publitas), Penny (D40) | Jen „strana N“, bez úryvku, oblasti a ceny. Do seznamu se přidá hledaný výraz. |

Shoda položky má pro daný výraz na stejné stránce přednost. U Penny se čtou pouze vrstvy označené v popisu stran. Hledá se lokálně v aktuálních i budoucích letácích z oficiálních zdrojů. Výběr v Letácích omezuje i hlídání. Bez vlastního výběru platí řetězce s kartou. Globus a Kaufland potřebují zvolenou prodejnu.

## Párování a tichá základna

Výraz má po ořezu 1–60 znaků a 1–5 tokenů, alespoň jeden o délce dvou znaků. Normalizace převádí na malá písmena, odstraní podporovanou diakritiku a rozdělí text na slova podle interpunkce a mezer. Každý token musí být ve stejné položce nebo na stejné stránce, v libovolném pořadí. Písmenný token od tří znaků se hledá jako začátek slova. Od čtyř znaků se z konce kmene odstraní poslední samohláska. Krátké a číselné tokeny vyžadují přesnou shodu. „Máslo“ tak najde i „máslový croissant“. Přesnost posoudí uživatel.

Po přidání, úpravě, opětovném zapnutí nebo obnově změněné verze výrazu proběhne tichá základna nad dostupnou cache. Verzi určuje dvojice `rev` a `updatedAt`. Existující shody se zapíšou jako oznámené. Pozdější shodu rozlišuje výraz, řetězec, prodejna, leták a klíč položky nebo stránky. Nová publikace cache dočasně skryje dotčené shody. Přepočet převezme historii přečtení a oznámení u shod, které trvají.

Smazání výrazu se neptá a nabídne Vrátit (D60). Vrácený výraz má stejné řetězce i zapnutí. Shody se najdou znovu jen ve stažených datech, bez požadavku na síť. Stejně jako po úpravě výrazu mají při této návštěvě značku „Nové“, oznámení nepřijde. Když mezitím vznikl stejný výraz nebo je jich 50, aplikace nic nezmění a napíše proč.

## Provoz podle D33 a D37

Po úspěšné obnově a při otevření Hlídání se doplní chybějící produkty a texty. Automatický `listCurrent` smí na stejnou prodejnu znovu po 24 h od úspěchu. Nezávislá indexace čeká 15 minut od kontaktu. Bezprostředně pokračovat může stejná dávka pro stejnou publikaci. Všechny přenosy respektují odstup po chybě 1/4/24 h a `Retry-After` nejvýše 24 h.

Pro indexaci jedné obnovy je strop 60 požadavků, evidovaných společně za řetězec a pražský kalendářní den. Při zbytku pod 30 se další leták nezačne. Přerušený leták pokračuje z uložených odpovědí příští den. Potřebuje-li po startu s plným rozpočtem ještě 61. požadavek, dostane stav `TOO_LARGE` a objeví se v diagnostice. Požadavek na každou textovou vrstvu Penny se počítá. Globus sdílí jeden katalog na prodejnu a den. Ručně otevřené „Akce v letáku“ mají vlastní strop 40.

Pozadí je výchozím nastavením vypnuté. Po prvním výrazu lze zapnout jedinou periodickou práci `watchlist`. Perioda je 12 h s flexem 4 h, první okno připadá na 8–12 h od zapnutí. Vyžaduje dostatečnou baterii a neměřenou síť (`UNMETERED`, typicky Wi-Fi). Volba „I na měřené síti“ povolí i mobilní data. První indexace tří řetězců při B1 přijala přibližně 8,1 MB. Objem závisí na počtu a velikosti letáků. Worker zpracuje řetězce postupně, čeká alespoň 500 ms mezi požadavky a po 8 minutách končí. Od skutečného kontaktu workeru s řetězcem smí dalších 24 h číst jen jeho cache. Obrázky, loga a kontrola sady receptů se na pozadí nestahují.

Bez pozadí ukazuje nové shody odznak. Se zapnutým pozadím a povolenými oznámeními přijde jedna souhrnná notifikace „Nové akce v hlídání: N“. Počet vyjadřuje všechny dosud nepřečtené shody. Veřejná verze počet vynechává. Od 21:00 do 7:00 je doručení tiché. Klepnutí otevře Hlídání. Značka „Nové“ patří k návštěvě, při níž uživatel shodu poprvé otevřel.

## Přijetí a omezení

- Přidat „máslo“, ověřit tichou základnu, doplnit další leták a otevřít novou shodu. Opakovaná kontrola téže shody další oznámení nevytvoří.
- Ověřit stránku, případné zvýraznění a původ položky `WATCHLIST` v seznamu. Prošlá či nahrazená nabídka nesmí zapsat starou cenu.
- Doze může plánované okno odložit. Doručení závisí také na nastavení Autostartu a správy baterie na telefonu. [Fyzický checklist](../testovani.md)
- **Backlog po 1.0** zahrnuje OCR index celých stránek, případný FTS a podmínku nabíjení pro tuto výpočetně náročnou práci.

## Hlídané akce u obchodu

V detailu karty a nákupního seznamu obchodu se zobrazí „Hlídané akce“ s počtem platných nabídek pro vybranou prodejnu. Nabídka nalezená přes několik výrazů se počítá jednou a je nová, dokud obsahuje alespoň jednu nepřečtenou shodu. Při nulovém počtu řádek zmizí. Řádek čte lokální stav. Během výměny cache může ukazovat poslední dokončený počet pro tutéž prodejnu.

Klepnutím se otevře Hlídání s filtrem obchodu a obvyklou kontrolou podle D37. Přečtou se jen shody vybraného řetězce. Existující souhrnné oznámení se tiše aktualizuje na zbývající počet. Filtr lze zrušit přímo v Hlídání bez další kontroly letáků. Zpět vrací na původní detail, i po otočení telefonu.
