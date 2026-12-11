# Bezpečnost a soukromí

## 1. Oprávnění a systémové vstupy

CartKit pracuje bez účtu. Fotoaparát používá pro skenování kódu a pořízení fotografie, galerii otevírá systémovým výběrem. O povolení oznámení žádá u připomenutí a volitelné kontroly akcí na pozadí. Polohu zjišťuje na žádost uživatele ve viditelné aplikaci. Uložené souřadnice obchodu jsou součástí vlastní zálohy. [Připomenutí a poloha](funkce/pripominky-u-obchodu.md)

Odkazy z widgetů a zkratek otevírají aktivitu. Explicitní požadavek s platným ID karty může změnit čas jejího posledního použití a zobrazit její kód. Widgety karet zpřístupní launcheru barvu a název obchodu. Při odškrtnutí položky z widgetu aplikace ověří vlastníka widgetu, aktuálně přiřazený seznam a příslušnost položky.

## 2. Data a záloha

Databáze, fotky a cache jsou v soukromém prostoru aplikace. Automatická systémová záloha je vypnutá. Uživatelský ZIP je čitelný bez hesla. Při obnově aplikace kontroluje cesty, velikosti, otisky a vlastníky médií. Před zápisem zobrazí náhled. [Formát zálohy](funkce/zalohy-migrace.md)

Volitelné číslo zákazníka patří ke kartě a přenáší se vlastní ZIP zálohou. Tlačítkem Kopírovat jej předáte do systémové schránky.

Přes nabídku Sdílet může CartKit přijmout text nebo jeden obrázek. Akce „Přidat ze snímku obrazovky“ otevře systémový výběr fotek. Výběr oblasti a rozpoznání textu probíhají v telefonu. Po potvrzení se výřez uloží jako fotka položky. Zahrne se do vlastní zálohy a při dalším sdílení seznamu jej můžete přiložit jako fotku z galerie. [Sdílení obrázků a textu](funkce/seznamy.md)

## 3. Síť a recepty

Aplikace používá HTTPS pro letáky, podepsané sady receptů a log a aktualizace aplikace. Vzdálená služba vidí IP adresu, čas a požadovanou cestu. Vybraný obchod může určit adresu požadavku. Hledaný výraz pro hlídání se vyhodnocuje v telefonu.

Recept určuje povolené operace nad daty. Interpret a seznamy povolených hostů dodává aplikace. Před použitím síťové sady ověří podpis Ed25519, sekvenci, velikosti a SHA-256 jednotlivých souborů. Přibalenou počáteční sadu chrání podpis APK. [Pravidla pro recepty, limity a obnovu](funkce/letaky.md)

## 4. Loga a obsah obchodů

Loga se stahují jako součást podepsané sady z GitHub Releases společně s recepty. CartKit sadu kontroluje při otevření Letáků nebo detailu karty podporovaného řetězce. Sadu CartKit kontroluje také při zobrazení záložky Karty (výchozí záložka, typicky po spuštění aplikace), pokud máte zapnutou volbu „Loga obchodů“ a alespoň jednu kartu známého řetězce. Stejná pravidla platí při přidání první takové karty. Plánovač dovolí další pokus nejdřív 24 h od posledního kontaktu, po chybě před kontaktem za 5 min. Weby obchodů se kvůli logům nekontaktují. Volba „Loga obchodů“ řídí jejich zobrazení. Po zapnutí log v Nastavení se podmínky vyhodnotí při dalším zobrazení Karet. Po vypnutí log už běžící kontrola doběhne. Přibalená sada v APK loga neobsahuje, místo nich se zobrazí barva a iniciála. Stažená loga zůstávají v aktivní sadě mimo vlastní ZIP zálohu.

Obrázky letáků se ukládají do místní cache. Výřez vytvořený přímo v prohlížeči letáků je součástí vlastní ZIP zálohy a při systémovém sdílení seznamu se vynechá.

## 5. Aktualizace aplikace

CartKit kontroluje verzi na webu autora a při chybě může použít GitHub Releases. Před nabídkou ověřuje formát odpovědi, povolené odkazy a shodu otisku s certifikátem instalace. Stažení otevře v prohlížeči. [Pravidla aktualizací](funkce/aktualizace.md) · [Soukromé hlášení chyby](../SECURITY.md)
