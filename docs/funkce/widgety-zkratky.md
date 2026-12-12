# Funkce: widgety, zkratky, dlaždice

Widgety seznamu a karet používají AndroidX Glance.

| Prvek | Popis | Velikosti |
|---|---|---|
| Widget seznamu | vybraný seznam, odškrtávání přímo z plochy, „+“ otevře rychlé přidání | 2×2 až 4×4, scroll |
| Widget karty | V konfiguraci se vybírá jedna aktivní karta. Widget ukazuje barvu a název obchodu. Klepnutí otevře kód s plným jasem podle nastavení. | 2×1, 2×2 |
| Widget karet | V konfiguraci se vybírá 1–4 karty. Dlaždice s barvou a názvem jsou v pořadí výběru. Launcher může konfiguraci znovu otevřít (`reconfigurable`). | 4×1 |
| App shortcuts | „Nový seznam“ a „Přidat kartu“ jsou statické. Dynamické zkratky vedou na až 3 naposledy použité karty. Z detailu lze připnout konkrétní kartu. | — |
| QS dlaždice | „Karta“ po odemčení otevře poslední použitou oblíbenou, případně dosud nepoužitou oblíbenou. Bez oblíbených otevře poslední použitou kartu, jinak mřížku. Dlaždice neukazuje údaje karty. | — |

V 05 je widget seznamu ve stylu Systémový. Při vložení vyžaduje výběr aktivního
nearchivovaného seznamu. Hlavička otevře detail, „+“ zaměří vstup. Při šířce pod 110 dp mají název a tlačítko vlastní řádky.
Launcher může widget zúžit až na 64 dp. Zbývající počet zahrnuje
všechny nenakoupené položky. Widget vybere prvních 100 až po seřazení. U seznamu obchodu
použije stejné pořadí podle uliček a stejnou uloženou volbu „Podle přidání“ jako detail.
Při otevřeném detailu používají oba jeho snímek naučeného pořadí. Při nákupu pouze z plochy
si widget pamatuje zobrazené pořadí. I když první klepnutí po několika dnech uzavře minulý
nákup, zbývající položky drží pořadí až do uzavření rozpracovaného nákupu. Odškrtnutí z plochy
se započítává do učení stejně jako klepnutí v aplikaci. U fotografie se zobrazí ikona.
Bez výběru nebo po ztrátě seznamu (včetně nahrazení zálohy) nabídne widget konfiguraci.
Archivovaný seznam otevře jen ke čtení. Od API 31 vykresluje launcher XML náhled
v jazyce systému. Umístěný widget používá jazyk aplikace. Při rozdílném nastavení
se proto mohou texty v náhledu a na ploše lišit. Jde o omezení platformy.
Po restartu se widget obnoví při překreslení launcherem nebo při otevření aplikace.
V zadání 10 jsou implementovány oba widgety karet, statické, dynamické i připnuté zkratky a QS dlaždice.
Oba widgety nabídnou konfiguraci i při přeskočení výběru nebo ztrátě všech vybraných karet.
Smazaná karta zmizí z vícenásobného výběru na ploše. Návrat stejného UUID ze zálohy ji vrátí na původní místo.
V backlogu jsou styly, generované náhledy, widget „Akce“ k watchlistu a výzva k přidání QS dlaždice.
Logo, iniciála a náhled kódu ve widgetu by vyžadovaly změnu Q3.

Při shodě času rozhoduje nižší `position`, pak UUID.
Pokud QS nenajde kandidáta a uživatel má rozpracovaný formulář nebo kameru, zůstane zachovaná
záložka, draft i připravené fotky. Stejné pravidlo platí pro neplatné nebo smazané `cardId`.
Bez rozpracovaného stavu se otevře mřížka. Platná karta otevře detail a uklidí opuštěný draft.

Widgety čtou místní data. Launcher spouští explicitní intent při klepnutí. Stejnou aktivitu může
otevřít cizí aplikace. Povolené cíle a dopad otevření karty popisuje [bezpečnostní model](../bezpecnost.md).
