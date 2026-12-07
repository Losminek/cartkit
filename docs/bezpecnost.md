# Bezpečnost a soukromí

## 1. Oprávnění a systémové vstupy

CartKit pracuje bez účtu. Fotoaparát používá pro skenování kódu a pořízení fotografie, galerii otevírá systémovým výběrem. O povolení oznámení žádá u připomenutí a volitelné kontroly akcí na pozadí. Polohu zjišťuje na žádost uživatele ve viditelné aplikaci. Uložené souřadnice obchodu jsou součástí vlastní zálohy. [Připomenutí a poloha](funkce/pripominky-u-obchodu.md)

Odkazy z widgetů a zkratek otevírají aktivitu. Explicitní požadavek s platným ID karty může změnit čas jejího posledního použití a zobrazit její kód. Widgety karet zpřístupní launcheru barvu a název obchodu. Při odškrtnutí položky z widgetu aplikace ověří vlastníka widgetu, aktuálně přiřazený seznam a příslušnost položky.

## 2. Data a záloha

Databáze, fotky a cache jsou v soukromém prostoru aplikace. Automatická systémová záloha je vypnutá. Uživatelský ZIP je čitelný bez hesla. Při obnově aplikace kontroluje cesty, velikosti, otisky a vlastníky médií. Před zápisem zobrazí náhled. [Formát zálohy](funkce/zalohy-migrace.md)

## 3. Síť a recepty

Aplikace používá HTTPS pro letáky, recepty, aktualizace a volitelná loga. Vzdálená služba vidí IP adresu, čas a požadovanou cestu. Vybraný obchod může určit adresu požadavku. Hledaný výraz pro hlídání se vyhodnocuje v telefonu.

Recept určuje povolené operace nad daty. Interpret a seznamy povolených hostů dodává aplikace. Před použitím síťové sady ověří podpis Ed25519, sekvenci, velikosti a SHA-256 jednotlivých souborů. Přibalenou počáteční sadu chrání podpis APK. [Pravidla pro recepty, limity a obnovu](funkce/letaky.md)

## 4. Loga a obsah obchodů

Logo známého obchodu může stáhnout telefon z povoleného hostu. Nastavení umožňuje stahování vypnout. Záložní vzhled tvoří barva a iniciála. Obrázky letáků se ukládají do místní cache. Výřez přidaný k položce je součástí vlastní ZIP zálohy, při systémovém sdílení seznamu se vynechá.

## 5. Aktualizace aplikace

CartKit kontroluje verzi na webu autora a při chybě může použít GitHub Releases. Před nabídkou ověřuje formát odpovědi, povolené odkazy a shodu otisku s certifikátem instalace. Stažení otevře v prohlížeči. [Pravidla aktualizací](funkce/aktualizace.md) · [Soukromé hlášení chyby](../SECURITY.md)
