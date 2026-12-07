# Připomenutí u obchodu

## Týdenní připomenutí

V Nastavení vyberte obchod, alespoň jeden den a místní čas. V termínu CartKit spočítá nenakoupené položky v aktivních nearchivovaných seznamech typu STORE daného obchodu. Při nulovém počtu oznámení vynechá. Jeden seznam se otevře přímo, více seznamů otevře přehled. Má-li obchod aktivní kartu, přibude „Ukázat kartu“. Obě akce zavřou příslušné oznámení. Na zamčeném telefonu rozhoduje o zobrazení obchodu a počtu systémové nastavení citlivého obsahu. Veřejná verze uvádí jen „Připomenutí nákupu“.

- Po změně pásma zůstane například sobota v 9:00 sobotou v 9:00 místního času. Čas v jarní mezeře se posune o délku mezery. Při podzimním překryvu se použije první výskyt.
- Všechna pravidla sdílejí jeden nepřesný alarm. Na API 31+ počítejte běžně s odkladem až 1 h. Úsporná omezení mohou doručení dále odložit. V kbelíku App Standby `rare` naměřil revizor na API 35 zpoždění **48 min 50 s**, v rámci jedné hodiny. V Doze je frekvence těchto alarmů omezena.
- Zmeškaný termín lze doručit nejvýš 2 h zpětně. Uložení, zapnutí ani obnova pravidla nevyvolá staré oznámení. Aplikace požádá o povolení notifikací na API 33+ až při uložení zapnutého pravidla nebo jeho zapnutí. Po zamítnutí lze povolení změnit v systémovém nastavení.
- Po restartu je databáze dostupná po prvním odemčení. Systémové oznámení o startu tehdy obnoví alarm a umožní doručit zmeškaný termín v uvedeném dvouhodinovém okně. Po aktualizaci aplikace či změně času se termín přepočítá. Force-stop zruší alarm do příštího otevření aplikace. Na HyperOS může mít odsunutí aplikace z posledních podobný účinek [ověřit na telefonu, F8a].

## Nabídka ve viditelné aplikaci

V nastavení připomenutí vyberte obchod a uložte jeho polohu na místě nebo zadejte souřadnice ručně. Po klepnutí na „Uložit polohu tady“ nebo zapnutí „Nabízet obchod podle polohy“ aplikace požádá o přesnou a přibližnou polohu společně. Pro jednorázové zjištění vyžaduje přesnou polohu, pro uložení navíc přesnost do 150 m. Po 20 s čekání skončí. Ruční zadání ani smazání uložených souřadnic nepotřebuje oprávnění.

Při otevření aplikace se zapnutou volbou může nad mřížkou karet vzniknout banner „Jste u …“. Z obchodů s aktivní kartou nebo se seznamem s nenakoupenou položkou se vybere nejbližší. Mez je 150 m plus přesnost měření, která k mezi přidá nejvýš 100 m. Měření s přesností horší než 500 m se pro banner nepoužije. Nabízejí se jen dostupné akce. Automatický dotaz má rozestup alespoň 10 min. „Zavřít“ skryje nabídku pro obchod na 1 h v paměti. Při odchodu aplikace do pozadí se požadavek na polohu zruší.

- Varianta B (geofencing s GMS) – zamítnuto D29.
- Varianta C (periodické čtení polohy) – zamítnuto D29.
- Mapa OSM pro ruční výběr místa zůstává v backlogu.

## Soukromí a přijetí

Aktuální poloha zařízení slouží k jednorázovému porovnání. Aplikace ji neodesílá, neloguje a nevede historii návštěv. Na výslovný pokyn uloží souřadnice obchodu zaokrouhlené na pět desetinných míst. Souřadnice jsou součástí uživatelem exportovaného ZIP. Odstranění polohy v nastavení vynuluje obě pole obchodu.

Při přijetí ověřit týdenní termín s prázdným a neprázdným seznamem, oba cíle oznámení, restart se zámkem a odmítnutí oprávnění. Pro polohu ověřit přesný, přibližný i chybějící fix, ruční souřadnice, smazání, blízký a vzdálený obchod a ukončení odběru při odchodu na plochu. Chování oznámení po restartu ověřte také [na telefonu](../testovani.md).
